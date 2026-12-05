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
import org.bouncycastle.crypto.params.X25519PrivateKeyParameters
import org.bouncycastle.crypto.params.X25519PublicKeyParameters
import org.bouncycastle.pqc.crypto.mlkem.MLKEMGenerator
import org.bouncycastle.pqc.crypto.mlkem.MLKEMParameters
import org.bouncycastle.pqc.crypto.mlkem.MLKEMPublicKeyParameters
import org.json.JSONObject
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

data class PqHybridEncapsulation(
    val clientX25519Pub: ByteArray,
    val mlkemCt: ByteArray,
    val ssX25519: ByteArray,
    val ssMlkem: ByteArray
)

data class PqSessionState(
    val sid: String,
    val sessionKey: ByteArray,
    val expSec: Long
)

/**
 * 全链路应用层传输加密引擎（兼容 v1 静态 PSK 与 v2 后量子混合前向保密协议）：
 * - Protocol v1：SHA-256(TRANSPORT_SECRET) + AES-256-GCM（向下兼容旧服务端/接收端）；
 * - Protocol v2（默认优先）：X25519 + NIST FIPS 203 ML-KEM-768 + PSK 混合密钥协商 + HKDF-SHA256 派生短期会话密钥 + AES-256-GCM。
 */
object TransportCrypto {

    private const val PROTOCOL_VERSION_V1 = 1
    const val PROTOCOL_VERSION_V2 = 2
    const val HEADER_ENCRYPTED_CIPHER = "X-AutoLedger-Encrypted"
    const val CIPHER_LABEL_V1 = "AES-256-GCM"
    const val CIPHER_LABEL_V2 = "PQ-v2 (X25519+ML-KEM-768+AES-256-GCM)"

    private const val KEY_DOMAIN = "autoledger-transport-v1:"
    private val RPC_AAD_V1 = "autoledger-rpc-v1".toByteArray(Charsets.US_ASCII)
    private const val PQ_HKDF_INFO_PREFIX = "autoledger-pq-v2:"
    const val PQ_INIT_MAC_PREFIX = "autoledger-pq-init-v2:"
    const val PQ_HS_C2S_PREFIX = "autoledger-pq-hs-c2s:"
    const val PQ_HS_S2C_PREFIX = "autoledger-pq-hs-s2c:"

    private val secureRandom = SecureRandom()

    fun deriveKey(secret: String): ByteArray {
        val clean = secret.trim()
        require(clean.isNotEmpty()) { "TRANSPORT_SECRET 不能为空" }
        val input = "$KEY_DOMAIN$clean".toByteArray(Charsets.UTF_8)
        return MessageDigest.getInstance("SHA-256").digest(input)
    }

    fun randomBytes(numBytes: Int): ByteArray =
        ByteArray(numBytes).also { secureRandom.nextBytes(it) }

    fun randomNonceHex(numBytes: Int = 16): String =
        randomBytes(numBytes).joinToString("") { "%02x".format(it) }

    fun hmacSha256(key: ByteArray, data: ByteArray): ByteArray {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(key, "HmacSHA256"))
        return mac.doFinal(data)
    }

    fun hmacSha256Hex(key: ByteArray, msg: String): String =
        hmacSha256(key, msg.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }

    /** 标准 RFC 5869 HKDF-SHA256（Extract + Expand），与 Python cryptography.HKDF 逐字节一致。 */
    fun hkdfSha256(ikm: ByteArray, salt: ByteArray, info: ByteArray, length: Int = 32): ByteArray {
        val actualSalt = if (salt.isEmpty()) ByteArray(32) else salt
        val prk = hmacSha256(actualSalt, ikm)
        val okm = ByteArray(length)
        var t = ByteArray(0)
        var offset = 0
        var counter = 1
        while (offset < length) {
            val mac = Mac.getInstance("HmacSHA256")
            mac.init(SecretKeySpec(prk, "HmacSHA256"))
            mac.update(t)
            mac.update(info)
            mac.update(counter.toByte())
            t = mac.doFinal()
            val toCopy = minOf(t.size, length - offset)
            System.arraycopy(t, 0, okm, offset, toCopy)
            offset += toCopy
            counter++
        }
        prk.fill(0)
        return okm
    }

    fun derivePqSessionKey(
        ssX25519: ByteArray,
        ssMlkem: ByteArray,
        secret: String,
        clientSalt: ByteArray,
        keyId: String
    ): ByteArray {
        require(ssX25519.size == 32 && ssMlkem.size == 32) { "共享秘密长度非法" }
        require(clientSalt.size >= 16) { "client_salt 长度非法" }
        val psk = deriveKey(secret)
        val ikm = ByteArray(96)
        System.arraycopy(ssX25519, 0, ikm, 0, 32)
        System.arraycopy(ssMlkem, 0, ikm, 32, 32)
        System.arraycopy(psk, 0, ikm, 64, 32)
        val info = "$PQ_HKDF_INFO_PREFIX$keyId".toByteArray(Charsets.UTF_8)
        return try {
            hkdfSha256(ikm, clientSalt, info, 32)
        } finally {
            ikm.fill(0)
            psk.fill(0)
        }
    }

    /** 执行客户端一次性 X25519 + ML-KEM-768 混合密钥封装，并在完成后立即清零临时私钥字节。 */
    fun encapsulatePqHybrid(serverX25519Pub: ByteArray, serverMlkemEk: ByteArray): PqHybridEncapsulation {
        require(serverX25519Pub.size == 32) { "服务端 X25519 公钥长度非法" }
        require(serverMlkemEk.size == 1184) { "服务端 ML-KEM-768 公钥长度非法" }

        val cliXPriv = X25519PrivateKeyParameters(secureRandom)
        val cliXPub = cliXPriv.generatePublicKey().encoded
        val srvXPub = X25519PublicKeyParameters(serverX25519Pub, 0)
        val ssX = ByteArray(32)
        cliXPriv.generateSecret(srvXPub, ssX, 0)

        val srvEkParam = MLKEMPublicKeyParameters(MLKEMParameters.ml_kem_768, serverMlkemEk)
        val kemGen = MLKEMGenerator(secureRandom)
        val secEnc = kemGen.generateEncapsulated(srvEkParam)
        val ctPq = secEnc.encapsulation.copyOf()
        val ssPq = secEnc.secret.copyOf()
        runCatching { secEnc.destroy() }

        return PqHybridEncapsulation(
            clientX25519Pub = cliXPub,
            mlkemCt = ctPq,
            ssX25519 = ssX,
            ssMlkem = ssPq
        )
    }

    fun encryptEnvelope(secret: String, payload: JSONObject): String {
        val key = deriveKey(secret)
        val iv = randomBytes(12)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, iv))
        cipher.updateAAD(RPC_AAD_V1)
        val plainBytes = payload.toString().toByteArray(Charsets.UTF_8)
        val ctBytes = cipher.doFinal(plainBytes)

        val encoder = Base64.getEncoder()
        return JSONObject().apply {
            put("v", PROTOCOL_VERSION_V1)
            put("iv", encoder.encodeToString(iv))
            put("ct", encoder.encodeToString(ctBytes))
        }.toString()
    }

    fun decryptEnvelope(secret: String, rawJson: String): JSONObject {
        val env = JSONObject(rawJson)
        val v = env.optInt("v", 0)
        require(v == PROTOCOL_VERSION_V1) { "不支持的加密信封版本：$v" }
        val decoder = Base64.getDecoder()
        val iv = decoder.decode(env.getString("iv").trim())
        val ct = decoder.decode(env.getString("ct").trim())
        require(iv.size == 12 && ct.size >= 16) { "加密信封长度异常" }

        val key = deriveKey(secret)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, iv))
        cipher.updateAAD(RPC_AAD_V1)
        val plainBytes = cipher.doFinal(ct)
        return JSONObject(String(plainBytes, Charsets.UTF_8))
    }

    fun encryptEnvelopeV2(sessionKey: ByteArray, sid: String, payload: JSONObject): String {
        require(sessionKey.size == 32 && sid.isNotBlank()) { "v2 会话密钥或 sid 非法" }
        val iv = randomBytes(12)
        val aad = "autoledger-rpc-v2:$sid".toByteArray(Charsets.US_ASCII)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(sessionKey, "AES"), GCMParameterSpec(128, iv))
        cipher.updateAAD(aad)
        val plainBytes = payload.toString().toByteArray(Charsets.UTF_8)
        val ctBytes = cipher.doFinal(plainBytes)

        val encoder = Base64.getEncoder()
        return JSONObject().apply {
            put("v", PROTOCOL_VERSION_V2)
            put("sid", sid)
            put("iv", encoder.encodeToString(iv))
            put("ct", encoder.encodeToString(ctBytes))
        }.toString()
    }

    fun decryptEnvelopeV2(sessionKey: ByteArray, rawJson: String): JSONObject {
        val env = JSONObject(rawJson)
        val v = env.optInt("v", 0)
        require(v == PROTOCOL_VERSION_V2) { "不支持的 v2 信封版本：$v" }
        val sid = env.optString("sid", "").trim()
        require(sid.isNotBlank()) { "v2 信封缺少 sid" }
        val decoder = Base64.getDecoder()
        val iv = decoder.decode(env.getString("iv").trim())
        val ct = decoder.decode(env.getString("ct").trim())
        require(iv.size == 12 && ct.size >= 16) { "v2 信封长度异常" }

        val aad = "autoledger-rpc-v2:$sid".toByteArray(Charsets.US_ASCII)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(sessionKey, "AES"), GCMParameterSpec(128, iv))
        cipher.updateAAD(aad)
        val plainBytes = cipher.doFinal(ct)
        return JSONObject(String(plainBytes, Charsets.UTF_8))
    }

    fun constantTimeEqualsHex(a: String, b: String): Boolean {
        val ba = a.trim().lowercase().toByteArray(Charsets.US_ASCII)
        val bb = b.trim().lowercase().toByteArray(Charsets.US_ASCII)
        return MessageDigest.isEqual(ba, bb)
    }
}

private object PqSessionManagerClient {
    private val sessions = ConcurrentHashMap<String, PqSessionState>()
    private val v1FallbackUntilMs = ConcurrentHashMap<String, Long>()
    private val handshakeLocks = ConcurrentHashMap<String, Any>()

    fun cacheKey(baseUrl: String, secret: String): String {
        val h = MessageDigest.getInstance("SHA-256")
            .digest(secret.toByteArray(Charsets.UTF_8))
            .take(8)
            .joinToString("") { "%02x".format(it) }
        return "$baseUrl|$h"
    }

    fun lockFor(key: String): Any = handshakeLocks.computeIfAbsent(key) { Any() }

    fun getValidSession(key: String): PqSessionState? {
        val s = sessions[key] ?: return null
        val nowSec = System.currentTimeMillis() / 1000L
        // 到期前 5 分钟提前刷新
        if (nowSec + 300L >= s.expSec) {
            sessions.remove(key, s)
            return null
        }
        return s
    }

    fun invalidate(key: String) {
        sessions.remove(key)?.let { it.sessionKey.fill(0) }
    }

    fun shouldFallbackV1(key: String): Boolean {
        val until = v1FallbackUntilMs[key] ?: return false
        if (System.currentTimeMillis() > until) {
            v1FallbackUntilMs.remove(key)
            return false
        }
        return true
    }

    fun markFallbackV1(key: String, durationMs: Long = 120_000L) {
        v1FallbackUntilMs[key] = System.currentTimeMillis() + durationMs
    }

    fun putSession(key: String, session: PqSessionState) {
        v1FallbackUntilMs.remove(key)
        sessions[key] = session
    }
}

class TransportCryptoInterceptor(private val prefs: Prefs) : Interceptor {

    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()

    private fun obtainOrHandshakePqSession(
        chain: Interceptor.Chain,
        orig: Request,
        secret: String
    ): PqSessionState? {
        val baseUrl = "${orig.url.scheme}://${orig.url.host}:${orig.url.port}"
        val cacheKey = PqSessionManagerClient.cacheKey(baseUrl, secret)
        if (PqSessionManagerClient.shouldFallbackV1(cacheKey)) return null
        PqSessionManagerClient.getValidSession(cacheKey)?.let { return it }

        synchronized(PqSessionManagerClient.lockFor(cacheKey)) {
            if (PqSessionManagerClient.shouldFallbackV1(cacheKey)) return null
            PqSessionManagerClient.getValidSession(cacheKey)?.let { return it }

            val initUrl = orig.url.newBuilder().encodedPath("/api/e2e/pq-init").query(null).build()
            val initResp = runCatching {
                chain.proceed(Request.Builder().url(initUrl).get().build())
            }.getOrNull() ?: return null

            val initCode = initResp.code
            val initBody = initResp.use { it.body?.string().orEmpty() }
            if (initCode == 404 || initCode == 405 || initCode == 501) {
                PqSessionManagerClient.markFallbackV1(cacheKey, 600_000L)
                return null
            }
            if (initCode != 200) return null

            return try {
                val initJson = JSONObject(initBody)
                if (initJson.optInt("v", 0) != TransportCrypto.PROTOCOL_VERSION_V2) return null
                val keyId = initJson.getString("key_id")
                val exp = initJson.getLong("exp")
                val srvXPubB64 = initJson.getString("x25519_pub")
                val srvEkB64 = initJson.getString("mlkem_ek")
                val srvMac = initJson.getString("mac")

                val psk = TransportCrypto.deriveKey(secret)
                val expectedInitMac = TransportCrypto.hmacSha256Hex(
                    psk,
                    "${TransportCrypto.PQ_INIT_MAC_PREFIX}$keyId:$exp:$srvXPubB64:$srvEkB64"
                )
                psk.fill(0)
                if (!TransportCrypto.constantTimeEqualsHex(expectedInitMac, srvMac)) {
                    return null
                }

                val decoder = Base64.getDecoder()
                val encoder = Base64.getEncoder()
                val encap = TransportCrypto.encapsulatePqHybrid(
                    serverX25519Pub = decoder.decode(srvXPubB64),
                    serverMlkemEk = decoder.decode(srvEkB64)
                )
                val clientSalt = TransportCrypto.randomBytes(32)
                val clientSaltB64 = encoder.encodeToString(clientSalt)
                val cliXPubB64 = encoder.encodeToString(encap.clientX25519Pub)
                val mlkemCtB64 = encoder.encodeToString(encap.mlkemCt)

                val sessionKey = TransportCrypto.derivePqSessionKey(
                    ssX25519 = encap.ssX25519,
                    ssMlkem = encap.ssMlkem,
                    secret = secret,
                    clientSalt = clientSalt,
                    keyId = keyId
                )
                encap.ssX25519.fill(0)
                encap.ssMlkem.fill(0)

                val clientMac = TransportCrypto.hmacSha256Hex(
                    sessionKey,
                    "${TransportCrypto.PQ_HS_C2S_PREFIX}$keyId:$cliXPubB64:$clientSaltB64"
                )
                val hsPayload = JSONObject().apply {
                    put("key_id", keyId)
                    put("client_x25519_pub", cliXPubB64)
                    put("mlkem_ct", mlkemCtB64)
                    put("client_salt", clientSaltB64)
                    put("client_mac", clientMac)
                }.toString()

                val hsUrl = orig.url.newBuilder().encodedPath("/api/e2e/pq-handshake").query(null).build()
                val hsResp = chain.proceed(
                    Request.Builder().url(hsUrl).post(hsPayload.toRequestBody(jsonMediaType)).build()
                )
                val hsCode = hsResp.code
                val hsBody = hsResp.use { it.body?.string().orEmpty() }
                if (hsCode != 200) {
                    sessionKey.fill(0)
                    return null
                }
                val hsJson = JSONObject(hsBody)
                val sid = hsJson.getString("sid")
                val sessExp = hsJson.getLong("exp")
                val serverMac = hsJson.getString("server_mac")
                val expectedS2C = TransportCrypto.hmacSha256Hex(
                    sessionKey,
                    "${TransportCrypto.PQ_HS_S2C_PREFIX}$sid:$sessExp"
                )
                if (!TransportCrypto.constantTimeEqualsHex(expectedS2C, serverMac)) {
                    sessionKey.fill(0)
                    return null
                }
                PqSessionState(sid = sid, sessionKey = sessionKey, expSec = sessExp).also {
                    PqSessionManagerClient.putSession(cacheKey, it)
                }
            } catch (_: Exception) {
                null
            }
        }
    }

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
        // 仅对 AutoLedger 后端 /api/* 业务接口走加密信封；放行 /health、握手与网关端点、OTA 二进制下载及外部 DeepSeek API
        val isAutoLedgerApi = path.startsWith("/api/") &&
            path !in setOf("/api/e2e/rpc", "/api/e2e/pq-init", "/api/e2e/pq-handshake") &&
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

        fun buildInnerRequest(): JSONObject = JSONObject().apply {
            put("method", orig.method)
            put("path", path)
            put("query", orig.url.encodedQuery ?: "")
            put("auth", orig.header("Authorization") ?: "")
            put("content_type", orig.body?.contentType()?.toString() ?: "")
            put("body_b64", if (rawBodyBytes.isNotEmpty()) Base64.getEncoder().encodeToString(rawBodyBytes) else "")
            put("ts", System.currentTimeMillis())
            put("nonce", TransportCrypto.randomNonceHex(16))
        }

        val rpcUrl = orig.url.newBuilder()
            .encodedPath("/api/e2e/rpc")
            .query(null)
            .build()

        val baseUrl = "${orig.url.scheme}://${orig.url.host}:${orig.url.port}"
        val cacheKey = PqSessionManagerClient.cacheKey(baseUrl, secret)
        var pqSession = obtainOrHandshakePqSession(chain, orig, secret)

        var usedPq = pqSession != null
        var envelopeJson = if (pqSession != null) {
            TransportCrypto.encryptEnvelopeV2(pqSession.sessionKey, pqSession.sid, buildInnerRequest())
        } else {
            TransportCrypto.encryptEnvelope(secret, buildInnerRequest())
        }

        var rpcResp = chain.proceed(
            Request.Builder().url(rpcUrl).post(envelopeJson.toRequestBody(jsonMediaType)).build()
        )
        var outerRaw = rpcResp.body?.string().orEmpty()

        // 若云端服务重启或会话到期返回 HTTP 440，静默销毁缓存、重握手并无感重试一次
        if (usedPq && rpcResp.code == 440) {
            rpcResp.close()
            PqSessionManagerClient.invalidate(cacheKey)
            pqSession = obtainOrHandshakePqSession(chain, orig, secret)
            if (pqSession != null) {
                envelopeJson = TransportCrypto.encryptEnvelopeV2(pqSession.sessionKey, pqSession.sid, buildInnerRequest())
                rpcResp = chain.proceed(
                    Request.Builder().url(rpcUrl).post(envelopeJson.toRequestBody(jsonMediaType)).build()
                )
                outerRaw = rpcResp.body?.string().orEmpty()
            } else {
                usedPq = false
                envelopeJson = TransportCrypto.encryptEnvelope(secret, buildInnerRequest())
                rpcResp = chain.proceed(
                    Request.Builder().url(rpcUrl).post(envelopeJson.toRequestBody(jsonMediaType)).build()
                )
                outerRaw = rpcResp.body?.string().orEmpty()
            }
        }

        if (!rpcResp.isSuccessful) {
            return rpcResp.newBuilder()
                .body(outerRaw.toResponseBody(rpcResp.body?.contentType()))
                .build()
        }

        val decrypted = try {
            if (usedPq && pqSession != null && JSONObject(outerRaw).optInt("v", 1) == TransportCrypto.PROTOCOL_VERSION_V2) {
                TransportCrypto.decryptEnvelopeV2(pqSession.sessionKey, outerRaw)
            } else {
                TransportCrypto.decryptEnvelope(secret, outerRaw)
            }
        } catch (_: Exception) {
            if (usedPq) PqSessionManagerClient.invalidate(cacheKey)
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
        val cipherLabel = if (usedPq) TransportCrypto.CIPHER_LABEL_V2 else TransportCrypto.CIPHER_LABEL_V1

        return Response.Builder()
            .request(orig)
            .protocol(Protocol.HTTP_1_1)
            .code(innerStatus)
            .message(if (innerStatus in 200..299) "OK" else "HTTP $innerStatus")
            .header(TransportCrypto.HEADER_ENCRYPTED_CIPHER, cipherLabel)
            .body(innerBytes.toResponseBody(innerContentType.toMediaTypeOrNull() ?: jsonMediaType))
            .build()
    }
}
