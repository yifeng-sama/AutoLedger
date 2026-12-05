package com.autoledger.service

import android.app.Notification
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import com.autoledger.data.CaptureDebugLog
import com.autoledger.data.Prefs
import com.autoledger.parser.BankSmsParser
import com.autoledger.parser.PaymentScreenParser

class PaymentNotificationListenerService : NotificationListenerService() {

    override fun onListenerConnected() {
        super.onListenerConnected()
        isConnected = true
        CaptureDebugLog.add("通知监听", "通知栏监听服务已连接")
        OtpArrivalWatcher.ensureRunning(this)
        SmsInboxObserver.ensureRegistered(this)
    }

    override fun onListenerDisconnected() {
        super.onListenerDisconnected()
        isConnected = false
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        if (sbn == null) return
        val notif = sbn.notification ?: return
        // 跳过 Android 系统折叠汇总通知，防止同一条微信支付通知重复触发多次！
        if ((notif.flags and Notification.FLAG_GROUP_SUMMARY) != 0) return

        val prefs = Prefs(this)
        val pkg = sbn.packageName ?: return

        val extras = notif.extras ?: return
        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty()
        // 若微信有多条折叠消息（EXTRA_TEXT_LINES），仅取最新一条，绝不重复抓取历史消息！
        val textLines = extras.getCharSequenceArray(Notification.EXTRA_TEXT_LINES)
        val latestLine = textLines?.lastOrNull()?.toString().orEmpty()
        val bigText = extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString().orEmpty()
        val text = latestLine.ifBlank {
            bigText.ifBlank { extras.getCharSequence(Notification.EXTRA_TEXT)?.toString().orEmpty() }
        }
        if (title.isBlank() && text.isBlank()) return

        // 1. 加密短信验证码与快递取件码三路兜底之一（注意 Android 15 可能隐藏通知正文，此时由短信广播与短信箱监听接管）
        if (isSmsAppPackage(pkg)) {
            val ts = sbn.postTime.takeIf { it > 0 } ?: System.currentTimeMillis()
            if (prefs.watchPickupSms) {
                PickupCodePipeline.tryCaptureSms(
                    context = this,
                    sender = title,
                    body = text,
                    receivedAt = ts,
                    sourceHint = "短信通知"
                )
            }
            OtpRelayPipeline.tryEncryptAndPushSms(
                context = this,
                sender = title,
                body = text,
                receivedAt = ts,
                sourceHint = "短信通知"
            )
        }

        if (!prefs.watchNotificationFallback) return

        val allowed = when {
            pkg == PaymentScreenParser.PKG_WECHAT -> prefs.watchWechat
            pkg == PaymentScreenParser.PKG_ALIPAY -> prefs.watchAlipay
            BankSmsParser.detectBankByPackage(pkg) != null -> prefs.watchBankSms
            else -> false
        }
        if (!allowed) return

        val parsed = PaymentScreenParser.parseNotification(pkg, title, text)
        if (parsed != null) {
            CaptureDebugLog.add("通知监听", "捕获到(${parsed.channel})：¥${String.format("%.2f", parsed.amountCents / 100.0)} ${parsed.merchant}")
            CapturePipeline.handleCapturedPayment(
                context = this,
                parsed = parsed,
                occurredAt = sbn.postTime.takeIf { it > 0 } ?: System.currentTimeMillis()
            )
        } else if (pkg == PaymentScreenParser.PKG_ALIPAY || title.contains("微信支付")) {
            CaptureDebugLog.add("通知监听", "收到通知未匹配消费：[$title] ${text.take(45)}")
        }
    }

    companion object {
        @Volatile
        var isConnected: Boolean = false

        private val SMS_PACKAGES = setOf(
            "com.samsung.android.messaging",
            "com.android.mms",
            "com.google.android.apps.messaging",
            "com.miui.mms",
            "com.hihonor.mms",
            "com.huawei.mms",
            "com.coloros.mms",
            "com.vivo.mms"
        )

        private fun isSmsAppPackage(pkg: String): Boolean =
            pkg in SMS_PACKAGES || pkg.endsWith(".mms") || pkg.endsWith(".messaging")
    }
}
