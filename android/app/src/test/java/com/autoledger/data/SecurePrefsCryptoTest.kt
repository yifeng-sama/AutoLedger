package com.autoledger.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import javax.crypto.KeyGenerator

class SecurePrefsCryptoTest {

    private fun generateTestKey() = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()

    @Test
    fun encryptDecryptRoundTripAndLegacyMigrationFlag() {
        val key = generateTestKey()
        val secret = "pq-secret-汉字-!@#123"

        val enc1 = SecurePrefsCrypto.encryptWithKey(key, secret)
        val enc2 = SecurePrefsCrypto.encryptWithKey(key, secret)
        assertTrue(enc1.startsWith("ENC1:"))
        assertNotEquals(enc1, enc2)

        val (dec, needsMigrate) = SecurePrefsCrypto.decryptWithKey(key, enc1)
        assertEquals(secret, dec)
        assertFalse(needsMigrate)

        // 旧明文读取应直接返回原文并标记 needsMigration = true
        val (legacyVal, legacyMigrate) = SecurePrefsCrypto.decryptWithKey(key, "legacy_plain_token")
        assertEquals("legacy_plain_token", legacyVal)
        assertTrue(legacyMigrate)

        // 空值与篡改密文处理
        val (emptyVal, emptyMigrate) = SecurePrefsCrypto.decryptWithKey(key, "")
        assertEquals("", emptyVal)
        assertFalse(emptyMigrate)

        val tampered = enc1.dropLast(4) + "AAAA"
        val (badVal, badMigrate) = SecurePrefsCrypto.decryptWithKey(key, tampered)
        assertEquals("", badVal)
        assertFalse(badMigrate)
    }
}
