package com.autoledger.service

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.database.ContentObserver
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.Telephony
import androidx.core.content.ContextCompat
import com.autoledger.data.CaptureDebugLog
import com.autoledger.data.Prefs
import com.autoledger.parser.BankSmsParser
import com.autoledger.parser.SmsOtpParser
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * 短信收件箱数据库实时监听（ContentObserver on content://sms）：
 * - 专门解决 Android 14/15 敏感通知内容被系统隐藏、5G消息/RCS不触发 SMS_RECEIVED 广播、
 *   以及系统后台限流静态广播的问题；
 * - 与 BankSmsReceiver / 通知栏监听共享 25 秒防重表，三路并发捕获零漏单且绝不重复上传。
 */
object SmsInboxObserver {

    private val SMS_URI: Uri = Uri.parse("content://sms")
    private val INBOX_URI: Uri = Telephony.Sms.Inbox.CONTENT_URI
    private val ioExecutor = Executors.newSingleThreadExecutor()
    private val registered = AtomicBoolean(false)
    private val lastSeenId = AtomicLong(-1L)

    @Volatile
    private var observer: ContentObserver? = null

    fun hasReadSmsPermission(context: Context): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.READ_SMS) == PackageManager.PERMISSION_GRANTED

    fun hasReceiveSmsPermission(context: Context): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.RECEIVE_SMS) == PackageManager.PERMISSION_GRANTED

    fun isRunning(): Boolean = registered.get()

    fun maskSender(sender: String): String {
        val s = sender.trim()
        if (s.length <= 4) return s.ifBlank { "未知" }
        return "${s.take(3)}***${s.takeLast(2)}"
    }

    fun ensureRegistered(context: Context): Boolean {
        val appCtx = context.applicationContext
        if (!hasReadSmsPermission(appCtx)) {
            return false
        }
        if (registered.get()) return true

        synchronized(this) {
            if (registered.get()) return true
            // 首次注册先记录当前收件箱最大 _id，绝不回溯上传历史旧短信
            val maxId = queryLatestInboxId(appCtx)
            lastSeenId.set(maxId)

            val obs = object : ContentObserver(Handler(Looper.getMainLooper())) {
                override fun onChange(selfChange: Boolean) {
                    super.onChange(selfChange)
                    onInboxChanged(appCtx)
                }

                override fun onChange(selfChange: Boolean, uri: Uri?) {
                    super.onChange(selfChange, uri)
                    onInboxChanged(appCtx)
                }
            }
            return try {
                appCtx.contentResolver.registerContentObserver(SMS_URI, true, obs)
                observer = obs
                registered.set(true)
                CaptureDebugLog.add("短信箱监听", "已启动 content://sms 收件箱监听（基线ID=$maxId）")
                true
            } catch (e: Exception) {
                CaptureDebugLog.add("短信箱监听", "注册失败：${e.message}")
                false
            }
        }
    }

    private fun queryLatestInboxId(context: Context): Long {
        return try {
            context.contentResolver.query(
                INBOX_URI,
                arrayOf(Telephony.Sms._ID),
                null,
                null,
                "${Telephony.Sms._ID} DESC LIMIT 1"
            )?.use { c ->
                if (c.moveToFirst()) c.getLong(0) else 0L
            } ?: 0L
        } catch (_: Exception) {
            0L
        }
    }

    private fun onInboxChanged(context: Context) {
        if (!hasReadSmsPermission(context)) return
        val prefs = Prefs(context)
        if (!prefs.otpSenderEnabled && !prefs.watchBankSms && !prefs.watchPickupSms) return

        ioExecutor.execute {
            try {
                val baseline = lastSeenId.get()
                val cutoffMs = System.currentTimeMillis() - 90_000L
                val selection = "${Telephony.Sms._ID} > ? AND ${Telephony.Sms.DATE} >= ?"
                val args = arrayOf(baseline.toString(), cutoffMs.toString())

                context.contentResolver.query(
                    INBOX_URI,
                    arrayOf(Telephony.Sms._ID, Telephony.Sms.ADDRESS, Telephony.Sms.BODY, Telephony.Sms.DATE),
                    selection,
                    args,
                    "${Telephony.Sms._ID} ASC"
                )?.use { c ->
                    while (c.moveToNext()) {
                        val id = c.getLong(0)
                        val addr = c.getString(1).orEmpty()
                        val body = c.getString(2).orEmpty()
                        val date = c.getLong(3).takeIf { it > 0L } ?: System.currentTimeMillis()
                        if (id > lastSeenId.get()) {
                            lastSeenId.set(id)
                        }
                        if (body.isBlank()) continue

                        CaptureDebugLog.add("短信箱监听", "捕获新入箱短信（发件人=${maskSender(addr)}，长度=${body.length}）")

                        if (prefs.watchBankSms) {
                            val parsedPay = BankSmsParser.parse(addr, body)
                            if (parsedPay != null) {
                                CapturePipeline.handleCapturedPayment(
                                    context = context,
                                    parsed = parsedPay,
                                    occurredAt = date
                                )
                            }
                        }

                        if (prefs.watchPickupSms) {
                            PickupCodePipeline.tryCaptureSms(
                                context = context,
                                sender = addr,
                                body = body,
                                receivedAt = date,
                                sourceHint = "短信箱监听"
                            )
                        }

                        if (prefs.otpSenderEnabled) {
                            OtpRelayPipeline.tryEncryptAndPushSms(
                                context = context,
                                sender = addr,
                                body = body,
                                receivedAt = date,
                                sourceHint = "短信箱监听"
                            )
                        } else if (SmsOtpParser.parse(addr, body, allowAllSms = false) != null) {
                            CaptureDebugLog.add("加密短信", "检测到验证码短信，但本机未开启「本机作为发件机」开关，已跳过")
                        }
                    }
                }
            } catch (e: Exception) {
                CaptureDebugLog.add("短信箱监听", "读取新短信异常：${e.message}")
            }
        }
    }

    /**
     * 供设置卡片一键实测：读取收件箱最新 1 条真实短信，检测权限、解析结果并按当前发件机设置加密上传。
     */
    fun scanLatestInboxSmsAndPush(context: Context): Pair<Boolean, String> {
        val appCtx = context.applicationContext
        if (!hasReadSmsPermission(appCtx)) {
            return false to "未授予「读取短信 (READ_SMS)」权限，请在权限弹窗或「应用信息 → 权限 → 短信」中允许"
        }
        ensureRegistered(appCtx)
        return try {
            appCtx.contentResolver.query(
                INBOX_URI,
                arrayOf(Telephony.Sms._ID, Telephony.Sms.ADDRESS, Telephony.Sms.BODY, Telephony.Sms.DATE),
                null,
                null,
                "${Telephony.Sms._ID} DESC LIMIT 1"
            )?.use { c ->
                if (!c.moveToFirst()) {
                    return false to "收件箱暂无短信可读"
                }
                val addr = c.getString(1).orEmpty()
                val body = c.getString(2).orEmpty()
                val date = c.getLong(3).takeIf { it > 0L } ?: System.currentTimeMillis()
                val prefs = Prefs(appCtx)
                val parsed = SmsOtpParser.parse(addr, body, allowAllSms = prefs.otpForwardAllSms)
                    ?: return false to "已读到最新短信（发件人 ${maskSender(addr)}，长度 ${body.length}），但未命中验证码关键词；若需转发非验证码短信，请开启「转发全部短信」开关"

                val baseSec = prefs.otpBaseSecret()
                if (baseSec.isBlank()) {
                    return false to "已成功读取并提取出 ${parsed.code.length} 位验证码（来源 ${parsed.appName}），但尚未填写 TRANSPORT_SECRET 无法加密上传"
                }
                val pushed = OtpRelayPipeline.tryEncryptAndPushSms(
                    context = appCtx,
                    sender = addr,
                    body = body,
                    receivedAt = date,
                    sourceHint = "手动实测",
                    forceIgnoreSenderToggle = true,
                    bypassDedup = true
                )
                if (pushed) {
                    val kindDesc = if (parsed.code.isNotBlank()) "提取到 ${parsed.code.length} 位验证码" else "整条短信"
                    true to "✅ 短信读取与监听均正常！已从最新短信（${parsed.appName}）$kindDesc 并触发 ChaCha20 加密上传"
                } else {
                    false to "已读到短信但触发上传失败，请检查日志"
                }
            } ?: (false to "系统未返回短信游标（可能受系统隐私保护/受限制设置限制）")
        } catch (e: Exception) {
            false to "读取收件箱异常：${e.message}"
        }
    }
}
