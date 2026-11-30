package com.autoledger.data

import org.json.JSONObject
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

data class OtpPlainPayload(
    val code: String,
    val appName: String,
    val sender: String,
    val body: String,
    val receivedAt: Long
)

data class EncryptedOtpBlob(
    val id: String = "",
    val sourceDevice: String = "",
    val cipher: String = SmsOtpCrypto.CIPHER_ID,
    val saltB64: String,
    val nonceB64: String,
    val ctB64: String,
    val createdAt: Long = 0L,
    val expiresAt: Long = 0L,
    val remainingSeconds: Int = 0,
    val burned: Boolean = false
)

data class OtpArrivalItem(
    val id: String,
    val sourceDevice: String,
    val cipher: String,
    val createdAt: Long,
    val expiresAt: Long,
    val remainingSeconds: Int
)

data class OtpStatusData(
    val hasNew: Boolean = false,
    val count: Int = 0,
    val latestId: String = "",
    val latestSourceDevice: String = "",
    val latestCreatedAt: Long = 0L,
    val latestExpiresAt: Long = 0L,
    val latestRemainingSeconds: Int = 0,
    val items: List<OtpArrivalItem> = emptyList()
)

/**
 * 短信验证码本地端到端加密引擎（刻意区别于账单通道的 AES-256-GCM）：
 * - 密钥派生：使用 PBKDF2-HMAC-SHA512（100,000 次迭代 + 每条短信独立 16 字节随机盐 + 独立域隔离前缀），
 *   默认自动复用现有密钥（免重复抄写），亦可叠加「额外本地口令」（绝不上传服务器，彻底零知识）。
 * - 对称认证加密：采用 RFC 8439 ChaCha20-Poly1305（256-bit 流密码 + 128-bit Poly1305 认证标签，每条短信独立 12 字节随机 Nonce），
 *   与账单通道的 AES-256-GCM 属于完全不同的密码学算法家族。
 */
object SmsOtpCrypto {

    const val CIPHER_ID = "chacha20-poly1305-pbkdf2-sha512"
    private const val KEY_DOMAIN = "autoledger-sms-otp-chacha20-v1:"
    private const val PBKDF2_ITERATIONS = 100_000
    private val OTP_AAD = "autoledger-otp-v1".toByteArray(Charsets.US_ASCII)
    private val secureRandom = SecureRandom()

    private fun deriveChaChaKey(baseSecret: String, extraPassphrase: String, salt: ByteArray): ByteArray {
        val cleanBase = baseSecret.trim()
        require(cleanBase.isNotEmpty()) { "未找到加密基础密钥，请先在设置中配置 TRANSPORT_SECRET 或 API_TOKEN" }
        val cleanExtra = extraPassphrase.trim()
        val combined = if (cleanExtra.isNotEmpty()) {
            "$KEY_DOMAIN$cleanBase::$cleanExtra"
        } else {
            "$KEY_DOMAIN$cleanBase"
        }
        val spec = PBEKeySpec(combined.toCharArray(), salt, PBKDF2_ITERATIONS, 256)
        return try {
            SecretKeyFactory.getInstance("PBKDF2WithHmacSHA512").generateSecret(spec).encoded
        } finally {
            spec.clearPassword()
        }
    }

    fun encryptOtp(
        baseSecret: String,
        extraPassphrase: String,
        payload: OtpPlainPayload,
        sourceDevice: String = ""
    ): EncryptedOtpBlob {
        val salt = ByteArray(16).also { secureRandom.nextBytes(it) }
        val nonce = ByteArray(12).also { secureRandom.nextBytes(it) }
        val keyBytes = deriveChaChaKey(baseSecret, extraPassphrase, salt)

        val plainJson = JSONObject().apply {
            put("code", payload.code)
            put("app_name", payload.appName)
            put("sender", payload.sender)
            put("body", payload.body)
            put("received_at", payload.receivedAt)
        }.toString().toByteArray(Charsets.UTF_8)

        val cipher = Cipher.getInstance("ChaCha20-Poly1305")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(keyBytes, "ChaCha20"), IvParameterSpec(nonce))
        cipher.updateAAD(OTP_AAD)
        val ct = cipher.doFinal(plainJson)

        val enc = Base64.getEncoder()
        return EncryptedOtpBlob(
            sourceDevice = sourceDevice,
            cipher = CIPHER_ID,
            saltB64 = enc.encodeToString(salt),
            nonceB64 = enc.encodeToString(nonce),
            ctB64 = enc.encodeToString(ct)
        )
    }

    fun decryptOtp(
        baseSecret: String,
        extraPassphrase: String,
        blob: EncryptedOtpBlob
    ): OtpPlainPayload {
        val dec = Base64.getDecoder()
        val salt = dec.decode(blob.saltB64.trim())
        val nonce = dec.decode(blob.nonceB64.trim())
        val ct = dec.decode(blob.ctB64.trim())
        require(salt.size == 16 && nonce.size == 12 && ct.size >= 16) { "验证码密文结构非法" }

        val keyBytes = deriveChaChaKey(baseSecret, extraPassphrase, salt)
        val cipher = Cipher.getInstance("ChaCha20-Poly1305")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(keyBytes, "ChaCha20"), IvParameterSpec(nonce))
        cipher.updateAAD(OTP_AAD)
        val plainBytes = cipher.doFinal(ct)

        val o = JSONObject(String(plainBytes, Charsets.UTF_8))
        return OtpPlainPayload(
            code = o.optString("code", ""),
            appName = o.optString("app_name", ""),
            sender = o.optString("sender", ""),
            body = o.optString("body", ""),
            receivedAt = o.optLong("received_at", blob.createdAt)
        )
    }
}
