package com.autoledger.data

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.security.KeyStore
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * 使用 Android Keystore 硬件级 AES-256-GCM 密钥加密本地高敏配置字段（token / transportSecret / passphrase / llmApiKey），
 * 并兼容旧版明文自动识别与无缝原地迁移。
 */
object SecurePrefsCrypto {
    private const val ANDROID_KEYSTORE = "AndroidKeyStore"
    private const val KEY_ALIAS = "autoledger_prefs_aes256_v1"
    private const val AES_GCM_TRANSFORMATION = "AES/GCM/NoPadding"
    private const val PREFIX = "ENC1:"
    private const val IV_LEN = 12
    private const val TAG_BITS = 128

    private val rng = SecureRandom()

    @Volatile
    private var cachedKey: SecretKey? = null

    fun encrypt(plain: String): String {
        val clean = plain
        if (clean.isEmpty()) return ""
        val key = getOrCreateSecretKey() ?: return clean
        return runCatching { encryptWithKey(key, clean) }.getOrDefault(clean)
    }

    /**
     * 返回 Pair(解密后的明文, 是否需要从旧明文原地迁移为密文)。
     */
    fun decrypt(stored: String?): Pair<String, Boolean> {
        val raw = stored ?: ""
        if (raw.isEmpty()) return "" to false
        if (!raw.startsWith(PREFIX)) {
            return raw to true
        }
        val key = getOrCreateSecretKey() ?: return "" to false
        return decryptWithKey(key, raw)
    }

    internal fun encryptWithKey(secretKey: SecretKey, plain: String): String {
        if (plain.isEmpty()) return ""
        val iv = ByteArray(IV_LEN).also { rng.nextBytes(it) }
        val cipher = Cipher.getInstance(AES_GCM_TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, secretKey, GCMParameterSpec(TAG_BITS, iv))
        val encrypted = cipher.doFinal(plain.toByteArray(Charsets.UTF_8))
        val packed = ByteArray(IV_LEN + encrypted.size)
        System.arraycopy(iv, 0, packed, 0, IV_LEN)
        System.arraycopy(encrypted, 0, packed, IV_LEN, encrypted.size)
        return PREFIX + Base64.getEncoder().encodeToString(packed)
    }

    internal fun decryptWithKey(secretKey: SecretKey, stored: String): Pair<String, Boolean> {
        if (stored.isEmpty()) return "" to false
        if (!stored.startsWith(PREFIX)) {
            return stored to true
        }
        return try {
            val payload = Base64.getDecoder().decode(stored.removePrefix(PREFIX))
            if (payload.size <= IV_LEN + 16) return "" to false
            val iv = payload.copyOfRange(0, IV_LEN)
            val ct = payload.copyOfRange(IV_LEN, payload.size)
            val cipher = Cipher.getInstance(AES_GCM_TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, secretKey, GCMParameterSpec(TAG_BITS, iv))
            val plain = String(cipher.doFinal(ct), Charsets.UTF_8)
            plain to false
        } catch (_: Exception) {
            "" to false
        }
    }

    private fun getOrCreateSecretKey(): SecretKey? {
        cachedKey?.let { return it }
        return synchronized(this) {
            cachedKey?.let { return@synchronized it }
            runCatching {
                val ks = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
                (ks.getKey(KEY_ALIAS, null) as? SecretKey)?.also {
                    cachedKey = it
                    return@synchronized it
                }
                val kg = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
                val spec = KeyGenParameterSpec.Builder(
                    KEY_ALIAS,
                    KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
                )
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setKeySize(256)
                    .setRandomizedEncryptionRequired(true)
                    .build()
                kg.init(spec)
                kg.generateKey().also { cachedKey = it }
            }.getOrNull()
        }
    }
}
