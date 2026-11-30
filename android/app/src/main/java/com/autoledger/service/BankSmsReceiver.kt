package com.autoledger.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.provider.Telephony
import com.autoledger.data.CaptureDebugLog
import com.autoledger.data.Prefs
import com.autoledger.parser.BankSmsParser
import java.util.concurrent.atomic.AtomicInteger

class BankSmsReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Telephony.Sms.Intents.SMS_RECEIVED_ACTION) return
        val prefs = Prefs(context)
        if (!prefs.watchBankSms && !prefs.otpSenderEnabled && !prefs.watchPickupSms) return

        val messages = Telephony.Sms.Intents.getMessagesFromIntent(intent) ?: return
        if (messages.isEmpty()) return

        // 将多段长短信按发件人拼合成完整正文
        val grouped = linkedMapOf<String, StringBuilder>()
        var timestamp = System.currentTimeMillis()
        for (msg in messages) {
            val sender = msg.originatingAddress.orEmpty()
            val body = msg.messageBody.orEmpty()
            if (msg.timestampMillis > 0) timestamp = msg.timestampMillis
            grouped.getOrPut(sender) { StringBuilder() }.append(body)
        }

        val pendingResult = if (prefs.otpSenderEnabled || prefs.watchPickupSms) goAsync() else null
        val pendingAsyncCount = AtomicInteger(0)

        fun onAsyncDone() {
            if (pendingAsyncCount.decrementAndGet() <= 0) {
                try {
                    pendingResult?.finish()
                } catch (_: Exception) {
                }
            }
        }

        for ((sender, sb) in grouped) {
            val fullBody = sb.toString()
            CaptureDebugLog.add("短信广播", "收到来自 ${SmsInboxObserver.maskSender(sender)} 的短信（长度=${fullBody.length}）")
            if (prefs.watchBankSms) {
                val parsed = BankSmsParser.parse(sender, fullBody)
                if (parsed != null) {
                    CapturePipeline.handleCapturedPayment(
                        context = context,
                        parsed = parsed,
                        occurredAt = timestamp
                    )
                }
            }
            if (prefs.watchPickupSms) {
                pendingAsyncCount.incrementAndGet()
                PickupCodePipeline.tryCaptureSms(
                    context = context,
                    sender = sender,
                    body = fullBody,
                    receivedAt = timestamp,
                    sourceHint = "短信广播",
                    onComplete = ::onAsyncDone
                )
            }
            if (prefs.otpSenderEnabled) {
                pendingAsyncCount.incrementAndGet()
                OtpRelayPipeline.tryEncryptAndPushSms(
                    context = context,
                    sender = sender,
                    body = fullBody,
                    receivedAt = timestamp,
                    sourceHint = "短信广播",
                    onComplete = ::onAsyncDone
                )
            }
        }

        if (pendingResult != null && pendingAsyncCount.get() <= 0) {
            try {
                pendingResult.finish()
            } catch (_: Exception) {
            }
        }
    }
}
