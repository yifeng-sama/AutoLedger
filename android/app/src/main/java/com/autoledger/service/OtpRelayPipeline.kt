package com.autoledger.service

import android.content.Context
import com.autoledger.data.BackendClient
import com.autoledger.data.CaptureDebugLog
import com.autoledger.data.OtpPlainPayload
import com.autoledger.data.Prefs
import com.autoledger.data.SmsOtpCrypto
import com.autoledger.parser.SmsOtpParser
import java.util.concurrent.Executors

/**
 * 发件机加密验证码中继管线：
 * - 统一承接短信广播（BankSmsReceiver）与短信通知栏（PaymentNotificationListenerService）双路输入；
 * - 20 秒内同码防重；
 * - 在后台线程先用 PBKDF2-HMAC-SHA512 + ChaCha20-Poly1305 本地加密后再上传云端，调试日志绝不打印验证码明文！
 */
object OtpRelayPipeline {

    private val executor = Executors.newSingleThreadExecutor()
    private val recentLock = Any()
    private val recentMap = LinkedHashMap<String, Long>()

    fun tryEncryptAndPushSms(
        context: Context,
        sender: String,
        body: String,
        receivedAt: Long = System.currentTimeMillis(),
        sourceHint: String = "短信",
        forceIgnoreSenderToggle: Boolean = false,
        bypassDedup: Boolean = false,
        onComplete: (() -> Unit)? = null
    ): Boolean {
        val appCtx = context.applicationContext
        val prefs = Prefs(appCtx)
        if (!prefs.otpSenderEnabled && !forceIgnoreSenderToggle) {
            if (SmsOtpParser.parse(sender, body, allowAllSms = false) != null) {
                CaptureDebugLog.add("加密短信", "[$sourceHint] 检测到验证码但「发件机模式」未开启，已跳过")
            }
            onComplete?.invoke()
            return false
        }
        val parsed = SmsOtpParser.parse(sender, body, allowAllSms = prefs.otpForwardAllSms)
        if (parsed == null) {
            val low = body.lowercase()
            if (low.contains("sensitive notification") || body.contains("敏感通知") || body.contains("隐藏")) {
                CaptureDebugLog.add("加密短信", "[$sourceHint] 系统隐藏了敏感通知正文（Android 15特性），正由短信广播/短信箱监听接管")
            } else {
                CaptureDebugLog.add("加密短信", "[$sourceHint] 来自 ${SmsInboxObserver.maskSender(sender)} 的短信未命中验证码规则（可在设置开启转发全部短信）")
            }
            onComplete?.invoke()
            return false
        }

        val baseSecret = prefs.otpBaseSecret()
        if (baseSecret.isBlank()) {
            CaptureDebugLog.add("加密短信", "捕获短信但未配置密钥(TRANSPORT_SECRET)，已跳过上传")
            onComplete?.invoke()
            return false
        }

        // 25 秒三通道防重（防止 SMS 广播、短信箱监听与通知栏同时触发重复上传）
        val now = System.currentTimeMillis()
        val dedupKey = "${parsed.code}|${parsed.appName}|${parsed.body.take(28)}"
        if (!bypassDedup) {
            synchronized(recentLock) {
                recentMap.entries.removeIf { now - it.value > 25_000L }
                if (recentMap.containsKey(dedupKey)) {
                    onComplete?.invoke()
                    return false
                }
                recentMap[dedupKey] = now
            }
        }

        executor.execute {
            try {
                val payload = OtpPlainPayload(
                    code = parsed.code,
                    appName = parsed.appName,
                    sender = parsed.sender,
                    body = parsed.body,
                    receivedAt = receivedAt
                )
                val blob = SmsOtpCrypto.encryptOtp(
                    baseSecret = baseSecret,
                    extraPassphrase = prefs.otpExtraPassphrase,
                    payload = payload,
                    sourceDevice = prefs.deviceName
                )
                val (ok, detail) = BackendClient(prefs).pushEncryptedOtp(blob, ttlSeconds = 300)
                if (ok) {
                    val desc = if (parsed.code.isNotBlank()) "1 条验证码（${parsed.code.length}位）" else "1 条全文短信"
                    CaptureDebugLog.add("加密短信", "[$sourceHint] 已用 ChaCha20-Poly1305 本地加密上传 $desc（来源=${parsed.appName}）")
                } else {
                    CaptureDebugLog.add("加密短信", "[$sourceHint] 上传失败：$detail")
                }
            } catch (e: Exception) {
                CaptureDebugLog.add("加密短信", "加密上传异常：${e.message}")
            } finally {
                onComplete?.invoke()
            }
        }
        return true
    }
}
