package com.autoledger.notification

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import androidx.core.app.RemoteInput
import com.autoledger.data.BackendClient
import com.autoledger.data.LedgerDbHelper
import com.autoledger.data.Prefs
import com.autoledger.service.SyncWorker
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

class NotificationActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val appContext = context.applicationContext
        val action = intent.action ?: return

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

        val clientEventId = intent.getStringExtra(LedgerNotificationHelper.EXTRA_CLIENT_EVENT_ID) ?: return
        val notifId = intent.getIntExtra(
            LedgerNotificationHelper.EXTRA_NOTIFICATION_ID,
            LedgerNotificationHelper.notificationIdFor(clientEventId)
        )
        val db = LedgerDbHelper.getInstance(appContext)

        when (action) {
            LedgerNotificationHelper.ACTION_CONFIRM_TX -> {
                db.confirmTransaction(clientEventId)
                LedgerNotificationHelper.cancelNotificationById(appContext, notifId)
                SyncWorker.syncImmediateOrEnqueue(appContext, clientEventId)
            }
            LedgerNotificationHelper.ACTION_REPLY_PURPOSE -> {
                val results = RemoteInput.getResultsFromIntent(intent)
                val replyText = results?.getCharSequence(LedgerNotificationHelper.KEY_TEXT_REPLY)?.toString()?.trim()
                if (!replyText.isNullOrBlank()) {
                    db.updatePurposeByUser(clientEventId, replyText)
                } else {
                    db.confirmTransaction(clientEventId)
                }
                LedgerNotificationHelper.cancelNotificationById(appContext, notifId)
                Handler(Looper.getMainLooper()).postDelayed(
                    { LedgerNotificationHelper.cancelNotificationById(appContext, notifId) },
                    300L
                )
                SyncWorker.syncImmediateOrEnqueue(appContext, clientEventId)
            }
            LedgerNotificationHelper.ACTION_UNDO_TX -> {
                db.markDeleted(clientEventId)
                LedgerNotificationHelper.cancelNotificationById(appContext, notifId)
                SyncWorker.enqueueNow(appContext)
            }
        }
    }
}
