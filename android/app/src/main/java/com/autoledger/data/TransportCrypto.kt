package com.autoledger.data

import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.json.JSONObject
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * AES-256-GCM 应用层传输加密引擎（与服务端 server/app/crypto_transport.py 字节级一致）：
 * - 手机端将所有 API 业务请求（含路径、参数、Authorization 令牌、账单明文、登录密码）
 *   连同时间戳与一次性随机 nonce 打包，用 AES-256-GCM 加密后发往 /api/e2e/rpc；
 * - 云端校验防重放并实时解密处理，再将响应同样用随机 IV 的 AES-256-GCM 加密返回；
 * - 即使在无备案公网 IP 的 HTTP 链路上，抓取到的也全是带完整认证标签的密文，无法窥探、无法篡改、无法重放。
 */
object TransportCrypto {

    private const val PROTOCOL_VERSION = 1
    private const val KEY_DOMAIN = "autoledger-transport-v1:"
    private val RPC_AAD = "autoledger-rpc-v1".toByteArray(Charsets.US_ASCII)
    private val secureRandom = SecureRandom()

    fun deriveKey(secret: String): ByteArray {
        val clean = secret.trim()
        require(clean.isNotEmpty()) { "TRANSPORT_SECRET 不能为空" }
        val input = "$KEY_DOMAIN$clean".toByteArray(Charsets.UTF_8)
        return MessageDigest.getInstance("SHA-256").digest(input)
    }

    fun randomNonceHex(numBytes: Int = 16): String {
        val buf = ByteArray(numBytes)
        secureRandom.nextBytes(buf)
        return buf.joinToString("") { "%02x".format(it) }
    }

    fun encryptEnvelope(secret: String, payload: JSONObject): String {
        val key = deriveKey(secret)
        val iv = ByteArray(12).also { secureRandom.nextBytes(it) }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, iv))
        cipher.updateAAD(RPC_AAD)
        val plainBytes = payload.toString().toByteArray(Charsets.UTF_8)
        val ctBytes = cipher.doFinal(plainBytes)

        val encoder = Base64.getEncoder()
        return JSONObject().apply {
            put("v", PROTOCOL_VERSION)
            put("iv", encoder.encodeToString(iv))
            put("ct", encoder.encodeToString(ctBytes))
        }.toString()
    }

    fun decryptEnvelope(secret: String, rawJson: String): JSONObject {
        val env = JSONObject(rawJson)
        val v = env.optInt("v", 0)
        require(v == PROTOCOL_VERSION) { "不支持的加密信封版本：$v" }
        val decoder = Base64.getDecoder()
        val iv = decoder.decode(env.getString("iv").trim())
        val ct = decoder.decode(env.getString("ct").trim())
        require(iv.size == 12 && ct.size >= 16) { "加密信封长度异常" }

        val key = deriveKey(secret)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, iv))
        cipher.updateAAD(RPC_AAD)
        val plainBytes = cipher.doFinal(ct)
        return JSONObject(String(plainBytes, Charsets.UTF_8))
    }
}

class TransportCryptoInterceptor(private val prefs: Prefs) : Interceptor {

    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()

    override fun intercept(chain: Interceptor.Chain): Response {
        val orig = chain.request()
        if (!prefs.transportEncryptionEnabled) {
            return chain.proceed(orig)
        }
        val secret = prefs.transportSecret.trim()
        if (secret.isBlank()) {
            return chain.proceed(orig)
        }

        val path = orig.url.encodedPath
        // 仅对 AutoLedger 后端 /api/* 业务接口走加密信封；放行 /health、/api/e2e/rpc、OTA 二进制下载及外部 DeepSeek API
        val isAutoLedgerApi = path.startsWith("/api/") &&
            path != "/api/e2e/rpc" &&
            !path.startsWith("/api/app-update/download") &&
            !path.endsWith("/chat/completions")
        if (!isAutoLedgerApi) {
            return chain.proceed(orig)
        }

        val rawBodyBytes = orig.body?.let { body ->
            val buf = Buffer()
            body.writeTo(buf)
            buf.readByteArray()
        } ?: ByteArray(0)

        val innerReq = JSONObject().apply {
            put("method", orig.method)
            put("path", path)
            put("query", orig.url.encodedQuery ?: "")
            put("auth", orig.header("Authorization") ?: "")
            put("content_type", orig.body?.contentType()?.toString() ?: "")
            put("body_b64", if (rawBodyBytes.isNotEmpty()) Base64.getEncoder().encodeToString(rawBodyBytes) else "")
            put("ts", System.currentTimeMillis())
            put("nonce", TransportCrypto.randomNonceHex(16))
        }

        val envelopeJson = TransportCrypto.encryptEnvelope(secret, innerReq)
        val rpcUrl = orig.url.newBuilder()
            .encodedPath("/api/e2e/rpc")
            .query(null)
            .build()

        // 外部 HTTP 请求不含任何明文 Authorization、路径参数或业务内容！
        val rpcReq = Request.Builder()
            .url(rpcUrl)
            .post(envelopeJson.toRequestBody(jsonMediaType))
            .build()

        val rpcResp = chain.proceed(rpcReq)
        val outerRaw = rpcResp.body?.string().orEmpty()
        if (!rpcResp.isSuccessful) {
            return rpcResp.newBuilder()
                .body(outerRaw.toResponseBody(rpcResp.body?.contentType()))
                .build()
        }

        val decrypted = try {
            TransportCrypto.decryptEnvelope(secret, outerRaw)
        } catch (e: Exception) {
            return Response.Builder()
                .request(orig)
                .protocol(Protocol.HTTP_1_1)
                .code(502)
                .message("Decrypt Error")
                .body(
                    JSONObject()
                        .put("detail", "云端响应解密失败：请检查 TRANSPORT_SECRET 是否与云服务器一致")
                        .toString()
                        .toResponseBody(jsonMediaType)
                )
                .build()
        }

        val innerStatus = decrypted.optInt("status", 200)
        val innerContentType = decrypted.optString("content_type", "application/json; charset=utf-8")
        val bodyB64 = decrypted.optString("body_b64", "")
        val innerBytes = if (bodyB64.isNotBlank()) Base64.getDecoder().decode(bodyB64) else ByteArray(0)

        return Response.Builder()
            .request(orig)
            .protocol(Protocol.HTTP_1_1)
            .code(innerStatus)
            .message(if (innerStatus in 200..299) "OK" else "HTTP $innerStatus")
            .header("X-AutoLedger-Encrypted", "AES-256-GCM")
            .body(innerBytes.toResponseBody(innerContentType.toMediaTypeOrNull() ?: jsonMediaType))
            .build()
    }
}
