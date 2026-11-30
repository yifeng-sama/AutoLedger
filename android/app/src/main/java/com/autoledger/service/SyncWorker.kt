package com.autoledger.service

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.autoledger.data.BackendClient
import com.autoledger.data.LedgerDbHelper
import com.autoledger.data.LocalTransaction
import com.autoledger.data.Prefs
import com.autoledger.data.SyncState
import com.autoledger.notification.LedgerNotificationHelper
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

        val includeAllAwaiting = inputData.getBoolean(KEY_FORCE_ALL_AWAITING, false)
        val db = LedgerDbHelper.getInstance(applicationContext)
        val pending = db.listNeedingSync(100, includeAllAwaiting = includeAllAwaiting)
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

        // 每次周期唤醒都检查会员 5 天内到期提醒（即使当天没有新消费也能准时提醒！）
        try {
            val (subs, _) = client.fetchSubscriptions()
            if (subs != null) {
                val todayStr = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.CHINA)
                    .format(java.util.Date())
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

        return if (anyFailed) Result.retry() else Result.success()
    }

    companion object {
        private const val UNIQUE_IMMEDIATE = "auto_ledger_sync_now"
        private const val UNIQUE_DELAYED_FALLBACK = "auto_ledger_delayed_autoconfirm"
        private const val UNIQUE_PERIODIC = "auto_ledger_sync_periodic"
        private const val KEY_FORCE_ALL_AWAITING = "force_all_awaiting"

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
                        val updated = latest.copy(
                            serverId = res.serverId ?: latest.serverId,
                            category = if (latest.purposeSource != "user" && !res.serverCategory.isNullOrBlank()) res.serverCategory else latest.category,
                            purpose = if (latest.purposeSource != "user" && !res.serverPurpose.isNullOrBlank()) res.serverPurpose else latest.purpose,
                            paymentMethod = res.serverPaymentMethod?.takeIf { it.isNotBlank() } ?: latest.paymentMethod,
                            merchant = res.serverMerchant?.takeIf { it.isNotBlank() } ?: latest.merchant,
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
                    val ok = client.patchPurpose(tx)
                    if (ok) {
                        db.update(tx.copy(syncState = SyncState.SYNCED, updatedAt = System.currentTimeMillis()))
                    }
                    ok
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
         * 用户在通知栏点了「确认无误」或「修改目的」后：立刻开协程秒级直传 Docker，
         * 若当前在外断网，则自动交给 WorkManager 等回家连 Wi-Fi 后补传。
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

        fun enqueueNow(context: Context, forceAllAwaiting: Boolean = false) {
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .build()
            val data = Data.Builder()
                .putBoolean(KEY_FORCE_ALL_AWAITING, forceAllAwaiting)
                .build()
            val req = OneTimeWorkRequestBuilder<SyncWorker>()
                .setConstraints(constraints)
                .setInputData(data)
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
                .build()
            WorkManager.getInstance(context.applicationContext)
                .enqueueUniqueWork(UNIQUE_IMMEDIATE, ExistingWorkPolicy.REPLACE, req)
        }

        /**
         * 3 分钟防漏记兜底：如果用户忙没空点通知，3 分钟后自动静默上传服务器。
         */
        fun enqueueDelayedAutoConfirm(context: Context) {
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .build()
            val req = OneTimeWorkRequestBuilder<SyncWorker>()
                .setInitialDelay(185, TimeUnit.SECONDS)
                .setConstraints(constraints)
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
                .build()
            WorkManager.getInstance(context.applicationContext)
                .enqueueUniqueWork(UNIQUE_DELAYED_FALLBACK, ExistingWorkPolicy.REPLACE, req)
        }

        fun schedulePeriodic(context: Context) {
            val req = PeriodicWorkRequestBuilder<SyncWorker>(15, TimeUnit.MINUTES)
                .build()
            WorkManager.getInstance(context.applicationContext)
                .enqueueUniquePeriodicWork(UNIQUE_PERIODIC, ExistingPeriodicWorkPolicy.KEEP, req)
        }
    }
}
