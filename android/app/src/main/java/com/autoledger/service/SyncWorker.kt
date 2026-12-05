package com.autoledger.service

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.autoledger.data.BackendClient
import com.autoledger.data.ConfirmStatus
import com.autoledger.data.LedgerDbHelper
import com.autoledger.data.LocalTransaction
import com.autoledger.data.Prefs
import com.autoledger.data.ScheduleCache
import com.autoledger.data.SyncState
import com.autoledger.notification.LedgerNotificationHelper
import com.autoledger.widget.CourseLedgerWidgetProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.util.concurrent.TimeUnit

class SyncWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val prefs = Prefs(applicationContext)
        if (prefs.rootKeepAlive) {
            RootKeepAliveHelper.ensureAccessibilityEnabledIfRooted(applicationContext)
        }

        val db = LedgerDbHelper.getInstance(applicationContext)
        val pending = db.listNeedingSync(100)
        val client = BackendClient(prefs)
        var anyFailed = false

        for (tx in pending) {
            val ok = syncSingleTransaction(applicationContext, db, client, tx)
            if (!ok) anyFailed = true
        }

        // 同步离线捕获或离线切换过状态的快递取件码，并刷新超级岛 / 状态栏胶囊
        try {
            if (!PickupCodePipeline.syncPendingPickupCodes(applicationContext)) {
                anyFailed = true
            }
            val (remotePickups, _) = client.fetchPickupCodes(includePicked = true, limit = 80)
            val liveList = if (remotePickups != null) {
                db.replaceSyncedPickupCacheAndMerge(remotePickups)
            } else {
                db.listLocalPickupCodes()
            }
            LedgerNotificationHelper.syncPickupLiveNotification(applicationContext, liveList, alertOnNew = false)
        } catch (_: Exception) {
        }

        // 每次周期唤醒都检查全链路到期预警：会员续费 + 信用账单还款 + 朋友借款到期 + 话费低余额（每项每日最多提醒 1 次）
        val todayStr = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.CHINA)
            .format(java.util.Date())
        try {
            val (subs, _) = client.fetchSubscriptions()
            if (subs != null) {
                for (sub in subs) {
                    if (sub.enabled && sub.isDueSoon && prefs.getLastSubRemindDate(sub.id) != todayStr) {
                        LedgerNotificationHelper.showSubscriptionReminderNotification(
                            context = applicationContext,
                            subId = sub.id,
                            name = sub.name,
                            expireDate = sub.expireDate,
                            daysLeft = sub.daysLeft,
                            amountCents = sub.amountCents,
                            autoRenew = sub.autoRenew,
                            renewMode = sub.renewMode,
                            planRenew = sub.planRenew,
                            priceEstimated = sub.priceEstimated
                        )
                        prefs.markSubRemindedToday(sub.id, todayStr)
                    }
                }
            }
        } catch (_: Exception) {
        }

        try {
            val (creditBills, _) = client.fetchCreditBills()
            if (creditBills != null) {
                for (bill in creditBills) {
                    val key = "credit_${bill.id}"
                    if (bill.enabled && bill.nextBillAmountCents > 0L && (bill.isDueSoon || bill.isOverdue) &&
                        prefs.getLastReminderDate(key) != todayStr
                    ) {
                        LedgerNotificationHelper.showCreditBillReminderNotification(applicationContext, bill)
                        prefs.markRemindedToday(key, todayStr)
                    }
                }
            }
        } catch (_: Exception) {
        }

        try {
            val (loans, _) = client.fetchFriendLoans()
            if (loans != null) {
                for (loan in loans) {
                    val key = "loan_${loan.id}"
                    if (loan.enabled && !loan.isPaid && (loan.isDueSoon || loan.isOverdue) &&
                        prefs.getLastReminderDate(key) != todayStr
                    ) {
                        LedgerNotificationHelper.showFriendLoanReminderNotification(applicationContext, loan)
                        prefs.markRemindedToday(key, todayStr)
                    }
                }
            }
        } catch (_: Exception) {
        }

        try {
            val (plans, _) = client.fetchPhonePlans()
            if (plans != null) {
                for (plan in plans) {
                    val key = "phone_${plan.id}"
                    if (plan.enabled && (plan.isLowBalance || plan.isDueSoon || plan.isOverdue) &&
                        prefs.getLastReminderDate(key) != todayStr
                    ) {
                        LedgerNotificationHelper.showPhonePlanReminderNotification(applicationContext, plan)
                        prefs.markRemindedToday(key, todayStr)
                    }
                }
            }
        } catch (_: Exception) {
        }

        // 同步最新课表与考试备忘到本地离线缓存、发送考试到期提醒并刷新 2×2 桌面小组件
        try {
            val (bundle, _) = client.fetchScheduleBundle()
            if (bundle != null) {
                ScheduleCache(applicationContext).saveBundle(prefs.currentUserId, bundle)
                for (memo in bundle.memos) {
                    val key = "study_memo_${memo.id}"
                    if (!memo.isDone && memo.isDueSoon && memo.daysLeft >= 0 &&
                        prefs.getLastReminderDate(key) != todayStr
                    ) {
                        LedgerNotificationHelper.showExamReminderNotification(applicationContext, memo)
                        prefs.markRemindedToday(key, todayStr)
                    }
                }
            }
            CourseLedgerWidgetProvider.updateAllWidgets(applicationContext)
        } catch (_: Exception) {
        }

        // 晚间（21:00 ~ 23:59）若云端仍有未确认账单，每日最多发 1 次轻提醒防积压
        try {
            val cal = java.util.Calendar.getInstance()
            val hour = cal.get(java.util.Calendar.HOUR_OF_DAY)
            if (hour in 21..23) {
                val todayStr = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.CHINA).format(cal.time)
                if (prefs.lastPendingRemindDate != todayStr) {
                    val (pendingCnt, pendingCents, err) = client.fetchPendingConfirmSummary()
                    if (err == null && pendingCnt > 0) {
                        LedgerNotificationHelper.showEveningPendingConfirmReminder(
                            context = applicationContext,
                            count = pendingCnt,
                            totalCents = pendingCents
                        )
                        prefs.lastPendingRemindDate = todayStr
                    }
                }
            }
        } catch (_: Exception) {
        }

        return if (anyFailed) Result.retry() else Result.success()
    }

    companion object {
        private const val UNIQUE_IMMEDIATE = "auto_ledger_sync_now"
        private const val UNIQUE_PERIODIC = "auto_ledger_sync_periodic"

        private val quickScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

        internal fun syncSingleTransaction(
            context: Context,
            db: LedgerDbHelper,
            client: BackendClient,
            tx: LocalTransaction
        ): Boolean {
            return when (tx.syncState) {
                SyncState.PENDING, SyncState.AWAITING_CONFIRM -> {
                    val res = client.ingest(tx)
                    if (res.ok) {
                        val latest = db.findByClientEventId(tx.clientEventId) ?: tx
                        // 并发防护：上传进行期间若用户已点「误记撤销」，立刻补删云端
                        if (latest.isDeleted) {
                            val delOk = client.deleteByClientId(latest.clientEventId)
                            db.update(
                                latest.copy(
                                    serverId = res.serverId ?: latest.serverId,
                                    syncState = if (delOk) SyncState.SYNCED else SyncState.PENDING_DELETE,
                                    updatedAt = System.currentTimeMillis()
                                )
                            )
                            return delOk
                        }
                        // 并发防护：上传 pending 期间用户已快速点「确认无误」或「修改目的」，立刻跟进确认入账
                        if (latest.confirmStatus == ConfirmStatus.CONFIRMED && tx.confirmStatus == ConfirmStatus.PENDING) {
                            val withServerId = latest.copy(
                                serverId = res.serverId ?: latest.serverId,
                                syncState = SyncState.PENDING_UPDATE
                            )
                            db.update(withServerId)
                            return syncSingleTransaction(context, db, client, withServerId)
                        }
                        // 并发防护：上传期间本机已发生新修改（如 AI 推断或本地银行短信合并），跟进同步
                        if (latest.updatedAt > tx.updatedAt) {
                            val withServerId = latest.copy(
                                serverId = res.serverId ?: latest.serverId,
                                syncState = SyncState.PENDING_UPDATE
                            )
                            db.update(withServerId)
                            return syncSingleTransaction(context, db, client, withServerId)
                        }
                        val updated = latest.copy(
                            serverId = res.serverId ?: latest.serverId,
                            category = if (latest.purposeSource != "user" && !res.serverCategory.isNullOrBlank()) res.serverCategory else latest.category,
                            purpose = if (latest.purposeSource != "user" && !res.serverPurpose.isNullOrBlank()) res.serverPurpose else latest.purpose,
                            paymentMethod = res.serverPaymentMethod?.takeIf { it.isNotBlank() } ?: latest.paymentMethod,
                            merchant = res.serverMerchant?.takeIf { it.isNotBlank() } ?: latest.merchant,
                            confirmStatus = res.serverConfirmStatus ?: latest.confirmStatus,
                            syncState = if (res.merged) SyncState.MERGED else SyncState.SYNCED,
                            updatedAt = System.currentTimeMillis()
                        )
                        db.update(updated)
                        if (res.merged && latest.channel.startsWith("sms_")) {
                            LedgerNotificationHelper.cancelNotification(context, latest.clientEventId)
                        }
                        res.subscriptionUpdated?.let { calInfo ->
                            LedgerNotificationHelper.showSubscriptionCalibratedNotification(
                                context = context,
                                name = calInfo.name,
                                newAmountCents = calInfo.newAmountCents,
                                newExpireDate = calInfo.newExpireDate,
                                wasEstimated = calInfo.wasEstimated
                            )
                        }
                        true
                    } else {
                        false
                    }
                }
                SyncState.PENDING_UPDATE -> {
                    if (tx.confirmStatus == ConfirmStatus.CONFIRMED) {
                        val res = client.confirmByClient(tx)
                        if (res.ok) {
                            val latest = db.findByClientEventId(tx.clientEventId) ?: tx
                            if (!latest.isDeleted) {
                                db.update(
                                    latest.copy(
                                        serverId = res.serverId ?: latest.serverId,
                                        confirmStatus = ConfirmStatus.CONFIRMED,
                                        syncState = SyncState.SYNCED,
                                        updatedAt = System.currentTimeMillis()
                                    )
                                )
                            }
                            res.subscriptionUpdated?.let { calInfo ->
                                LedgerNotificationHelper.showSubscriptionCalibratedNotification(
                                    context = context,
                                    name = calInfo.name,
                                    newAmountCents = calInfo.newAmountCents,
                                    newExpireDate = calInfo.newExpireDate,
                                    wasEstimated = calInfo.wasEstimated
                                )
                            }
                            true
                        } else {
                            false
                        }
                    } else {
                        val ok = client.patchPurpose(tx)
                        if (ok) {
                            val latest = db.findByClientEventId(tx.clientEventId) ?: tx
                            if (!latest.isDeleted && latest.confirmStatus == ConfirmStatus.PENDING && latest.updatedAt <= tx.updatedAt) {
                                db.update(latest.copy(syncState = SyncState.SYNCED, updatedAt = System.currentTimeMillis()))
                            }
                        }
                        ok
                    }
                }
                SyncState.PENDING_DELETE -> {
                    val ok = client.deleteByClientId(tx.clientEventId)
                    if (ok) {
                        db.update(tx.copy(syncState = SyncState.SYNCED, updatedAt = System.currentTimeMillis()))
                    }
                    ok
                }
                else -> true
            }
        }

        /**
         * 捕获新账单或用户确认/修改/撤销后：立刻开协程秒级直传云端，
         * 若当前断网，则自动交给 WorkManager 联网后补传。
         */
        fun syncImmediateOrEnqueue(context: Context, clientEventId: String) {
            val appContext = context.applicationContext
            quickScope.launch {
                val db = LedgerDbHelper.getInstance(appContext)
                val tx = db.findByClientEventId(clientEventId) ?: return@launch
                val ok = syncSingleTransaction(appContext, db, BackendClient(Prefs(appContext)), tx)
                if (!ok) {
                    enqueueNow(appContext)
                }
            }
        }

        fun enqueueNow(context: Context) {
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .build()
            val req = OneTimeWorkRequestBuilder<SyncWorker>()
                .setConstraints(constraints)
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
                .build()
            WorkManager.getInstance(context.applicationContext)
                .enqueueUniqueWork(UNIQUE_IMMEDIATE, ExistingWorkPolicy.REPLACE, req)
        }

        fun schedulePeriodic(context: Context) {
            val req = PeriodicWorkRequestBuilder<SyncWorker>(15, TimeUnit.MINUTES)
                .build()
            WorkManager.getInstance(context.applicationContext)
                .enqueueUniquePeriodicWork(UNIQUE_PERIODIC, ExistingPeriodicWorkPolicy.KEEP, req)
        }
    }
}
