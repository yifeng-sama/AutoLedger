package com.autoledger.notification

import android.content.BroadcastReceiver
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import androidx.core.app.RemoteInput
import com.autoledger.data.BackendClient
import com.autoledger.data.LedgerDbHelper
import com.autoledger.data.Prefs
import com.autoledger.data.SmsOtpCrypto
import com.autoledger.service.OtpArrivalWatcher
import com.autoledger.service.PickupCodePipeline
import com.autoledger.service.SyncWorker
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

class NotificationActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val appContext = context.applicationContext
        val action = intent.action ?: return

        // 待取快递超级岛 / 状态栏胶囊点击「标记已取」：直接销核并切换至下一件或自动消除常驻通知
        if (action == LedgerNotificationHelper.ACTION_PICKUP_MARK_PICKED) {
            val serverId = intent.getLongExtra(LedgerNotificationHelper.EXTRA_PICKUP_SERVER_ID, -1L)
            val localId = intent.getLongExtra(LedgerNotificationHelper.EXTRA_PICKUP_LOCAL_ID, -1L)
            val code = intent.getStringExtra(LedgerNotificationHelper.EXTRA_PICKUP_CODE).orEmpty()
            val pendingResult = goAsync()
            CoroutineScope(Dispatchers.IO).launch {
                try {
                    val db = LedgerDbHelper.getInstance(appContext)
                    val client = BackendClient(Prefs(appContext))
                    if (localId > 0L) {
                        db.updateLocalPickupStatus(localId, isPicked = true, markPendingSync = true)
                    } else if (serverId > 0L) {
                        db.listLocalPickupCodes().firstOrNull { it.id == serverId }?.localId?.let { lid ->
                            db.updateLocalPickupStatus(lid, isPicked = true, markPendingSync = true)
                        }
                    }
                    if (serverId > 0L) {
                        val (updated, _) = client.setPickupCodeStatus(serverId, true)
                        if (updated != null && localId > 0L) {
                            db.updateLocalPickupStatus(localId, isPicked = true, markPendingSync = false)
                        } else if (updated == null) {
                            SyncWorker.enqueueNow(appContext)
                        }
                    } else {
                        if (!PickupCodePipeline.syncPendingPickupCodes(appContext)) {
                            SyncWorker.enqueueNow(appContext)
                        }
                    }
                    val (fresh, _) = client.fetchPickupCodes(includePicked = true, limit = 80)
                    val nextList = if (fresh != null) {
                        db.replaceSyncedPickupCacheAndMerge(fresh)
                    } else {
                        db.listLocalPickupCodes()
                    }
                    LedgerNotificationHelper.syncPickupLiveNotification(appContext, nextList, alertOnNew = false)
                    Handler(Looper.getMainLooper()).post {
                        Toast.makeText(appContext, "已标记取件码 $code 为已取", Toast.LENGTH_SHORT).show()
                    }
                } finally {
                    pendingResult.finish()
                }
            }
            return
        }

        // 加密验证码通知点击「拉取解码并复制」：纯后台静默拉取 + 本机解密 + 写入剪贴板 + 原地更新通知显码（零弹窗、不收键盘！）
        if (action == LedgerNotificationHelper.ACTION_OTP_PULL) {
            val otpId = intent.getStringExtra(LedgerNotificationHelper.EXTRA_OTP_ID).orEmpty()
            val notifId = intent.getIntExtra(
                LedgerNotificationHelper.EXTRA_NOTIFICATION_ID,
                if (otpId.isNotBlank()) LedgerNotificationHelper.otpNotificationId(otpId) else 70_001
            )
            val prefs = Prefs(appContext)
            if (otpId.isNotBlank()) {
                prefs.lastHandledOtpId = otpId
            }

            val pendingResult = goAsync()
            CoroutineScope(Dispatchers.IO).launch {
                try {
                    val baseSec = prefs.otpBaseSecret()
                    if (baseSec.isBlank()) {
                        val errMsg = "未配置传输密钥（TRANSPORT_SECRET / API_TOKEN）"
                        LedgerNotificationHelper.showOtpPullErrorNotification(appContext, notifId, errMsg)
                        Handler(Looper.getMainLooper()).post {
                            Toast.makeText(appContext, errMsg, Toast.LENGTH_LONG).show()
                        }
                        return@launch
                    }

                    val client = BackendClient(prefs)
                    val (blob, err) = client.pullEncryptedOtp(
                        otpId = otpId.ifBlank { null },
                        burnAfterRead = prefs.otpBurnAfterRead
                    )
                    if (blob == null) {
                        val errMsg = err ?: "该验证码已过期或已阅后即焚"
                        LedgerNotificationHelper.showOtpPullErrorNotification(appContext, notifId, errMsg)
                        Handler(Looper.getMainLooper()).post {
                            Toast.makeText(appContext, errMsg, Toast.LENGTH_SHORT).show()
                        }
                        return@launch
                    }

                    val plain = try {
                        SmsOtpCrypto.decryptOtp(baseSec, prefs.otpExtraPassphrase, blob)
                    } catch (_: Exception) {
                        val errMsg = "本机解密失败：请检查传输密钥与额外口令是否一致"
                        LedgerNotificationHelper.showOtpPullErrorNotification(appContext, notifId, errMsg)
                        Handler(Looper.getMainLooper()).post {
                            Toast.makeText(appContext, errMsg, Toast.LENGTH_LONG).show()
                        }
                        return@launch
                    }

                    val (fresh, _) = client.fetchOtpStatus()
                    if (fresh != null) {
                        OtpArrivalWatcher.updateExternalStatus(fresh)
                    }

                    val hasCode = plain.code.isNotBlank()
                    val copyValue = if (hasCode) plain.code else plain.body
                    val srcLabel = if (plain.appName.isNotBlank()) "（${plain.appName}）" else ""

                    LedgerNotificationHelper.showOtpDecodedResultNotification(
                        context = appContext,
                        notifId = notifId,
                        code = plain.code,
                        appName = plain.appName,
                        bodyPreview = plain.body
                    )

                    Handler(Looper.getMainLooper()).post {
                        runCatching {
                            val cm = appContext.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                            cm.setPrimaryClip(ClipData.newPlainText(if (hasCode) "otp_code" else "otp_body", copyValue))
                        }
                        val toastText = if (hasCode) {
                            "已复制验证码：${plain.code}$srcLabel"
                        } else {
                            "已解码并复制短信全文$srcLabel"
                        }
                        Toast.makeText(appContext, toastText, Toast.LENGTH_LONG).show()
                    }
                } finally {
                    pendingResult.finish()
                }
            }
            return
        }

        // 通知栏明码卡片点击「再复制一次」：纯后台重写剪贴板，不打断前台
        if (action == LedgerNotificationHelper.ACTION_OTP_COPY) {
            val code = intent.getStringExtra(LedgerNotificationHelper.EXTRA_OTP_CODE).orEmpty()
            if (code.isNotBlank()) {
                Handler(Looper.getMainLooper()).post {
                    runCatching {
                        val cm = appContext.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                        cm.setPrimaryClip(ClipData.newPlainText("otp_code", code))
                    }
                    Toast.makeText(appContext, "已复制验证码：$code", Toast.LENGTH_SHORT).show()
                }
            }
            return
        }

        // 加密验证码到达通知选择「不拉取·关闭」：直接关闭通知，不拉取也不解密
        if (action == LedgerNotificationHelper.ACTION_OTP_DISMISS) {
            val otpId = intent.getStringExtra(LedgerNotificationHelper.EXTRA_OTP_ID).orEmpty()
            val notifId = intent.getIntExtra(LedgerNotificationHelper.EXTRA_NOTIFICATION_ID, -1)
            if (notifId > 0) {
                LedgerNotificationHelper.cancelNotificationById(appContext, notifId)
            } else if (otpId.isNotBlank()) {
                LedgerNotificationHelper.cancelOtpNotification(appContext, otpId)
            }
            if (otpId.isNotBlank()) {
                Prefs(appContext).lastHandledOtpId = otpId
            }
            return
        }

        // 会员到期提醒交互按钮（计划续费入账单 / 暂不续费不入账 / 改手动停续）
        if (action == LedgerNotificationHelper.ACTION_SUB_PLAN_RENEW ||
            action == LedgerNotificationHelper.ACTION_SUB_SKIP_RENEW ||
            action == LedgerNotificationHelper.ACTION_SUB_TO_MANUAL_SKIP
        ) {
            val subId = intent.getLongExtra(LedgerNotificationHelper.EXTRA_SUB_ID, -1L)
            val subName = intent.getStringExtra(LedgerNotificationHelper.EXTRA_SUB_NAME).orEmpty()
            val notifId = intent.getIntExtra(LedgerNotificationHelper.EXTRA_NOTIFICATION_ID, -1)
            if (notifId > 0) LedgerNotificationHelper.cancelNotificationById(appContext, notifId)
            if (subId <= 0L) return

            val pendingResult = goAsync()
            CoroutineScope(Dispatchers.IO).launch {
                try {
                    val client = BackendClient(Prefs(appContext))
                    val ok = when (action) {
                        LedgerNotificationHelper.ACTION_SUB_PLAN_RENEW ->
                            client.updateSubscription(subId = subId, planRenew = true)
                        LedgerNotificationHelper.ACTION_SUB_SKIP_RENEW ->
                            client.updateSubscription(subId = subId, planRenew = false)
                        else ->
                            client.updateSubscription(subId = subId, renewMode = "manual", planRenew = false)
                    }
                    val tip = when {
                        !ok -> "同步会员选择失败（请连接家里 Docker 后在会员页调整）"
                        action == LedgerNotificationHelper.ACTION_SUB_PLAN_RENEW -> "已将「$subName」加入本月预扣账单"
                        action == LedgerNotificationHelper.ACTION_SUB_SKIP_RENEW -> "「$subName」本期暂不续费，已移出预扣账单"
                        else -> "已将「$subName」改为手动续费且移出预扣账单"
                    }
                    Handler(Looper.getMainLooper()).post {
                        Toast.makeText(appContext, tip, Toast.LENGTH_SHORT).show()
                    }
                } finally {
                    pendingResult.finish()
                }
            }
            return
        }

        // 晚间待确认账单轻提醒点击「一键全部入账」：后台直接批量合并云端待确认队列
        if (action == LedgerNotificationHelper.ACTION_CONFIRM_ALL_PENDING) {
            LedgerNotificationHelper.cancelNotificationById(appContext, LedgerNotificationHelper.PENDING_REMIND_NOTIF_ID)
            val pendingResult = goAsync()
            CoroutineScope(Dispatchers.IO).launch {
                try {
                    val prefs = Prefs(appContext)
                    val db = LedgerDbHelper.getInstance(appContext)
                    val (ok, cnt) = BackendClient(prefs).confirmBatchTransactions()
                    var localCnt = 0
                    db.listAllUnsyncedPendingConfirm().forEach { loc ->
                        db.confirmTransaction(loc.clientEventId)
                        SyncWorker.syncImmediateOrEnqueue(appContext, loc.clientEventId)
                        localCnt++
                    }
                    val total = cnt + localCnt
                    val tip = if (ok || localCnt > 0) "已将 $total 笔待确认账单合并入账本" else "一键入账失败，请打开 App 重试"
                    Handler(Looper.getMainLooper()).post {
                        Toast.makeText(appContext, tip, Toast.LENGTH_SHORT).show()
                    }
                } finally {
                    pendingResult.finish()
                }
            }
            return
        }

        val clientEventId = intent.getStringExtra(LedgerNotificationHelper.EXTRA_CLIENT_EVENT_ID) ?: return
        val notifId = intent.getIntExtra(
            LedgerNotificationHelper.EXTRA_NOTIFICATION_ID,
            LedgerNotificationHelper.notificationIdFor(clientEventId)
        )
        val db = LedgerDbHelper.getInstance(appContext)

        when (action) {
            LedgerNotificationHelper.ACTION_CONFIRM_TX,
            LedgerNotificationHelper.ACTION_REPLY_PURPOSE,
            LedgerNotificationHelper.ACTION_UNDO_TX -> {
                val replyText = if (action == LedgerNotificationHelper.ACTION_REPLY_PURPOSE) {
                    RemoteInput.getResultsFromIntent(intent)
                        ?.getCharSequence(LedgerNotificationHelper.KEY_TEXT_REPLY)
                        ?.toString()
                        ?.trim()
                } else null

                LedgerNotificationHelper.cancelNotificationById(appContext, notifId)
                if (action == LedgerNotificationHelper.ACTION_REPLY_PURPOSE) {
                    Handler(Looper.getMainLooper()).postDelayed(
                        { LedgerNotificationHelper.cancelNotificationById(appContext, notifId) },
                        300L
                    )
                }

                val pendingResult = goAsync()
                CoroutineScope(Dispatchers.IO).launch {
                    try {
                        val updated = when (action) {
                            LedgerNotificationHelper.ACTION_CONFIRM_TX -> db.confirmTransaction(clientEventId)
                            LedgerNotificationHelper.ACTION_REPLY_PURPOSE -> {
                                if (!replyText.isNullOrBlank()) {
                                    db.updatePurposeByUser(clientEventId, replyText)
                                } else {
                                    db.confirmTransaction(clientEventId)
                                }
                            }
                            else -> db.markDeleted(clientEventId)
                        }
                        if (updated != null) {
                            val ok = SyncWorker.syncSingleTransaction(
                                appContext,
                                db,
                                BackendClient(Prefs(appContext)),
                                updated
                            )
                            if (!ok) SyncWorker.enqueueNow(appContext)
                        }
                        val tip = when (action) {
                            LedgerNotificationHelper.ACTION_UNDO_TX -> "已忽略并撤销该笔待确认账单"
                            else -> "已确认并合并入账本"
                        }
                        Handler(Looper.getMainLooper()).post {
                            Toast.makeText(appContext, tip, Toast.LENGTH_SHORT).show()
                        }
                    } finally {
                        pendingResult.finish()
                    }
                }
            }
        }
    }
}
