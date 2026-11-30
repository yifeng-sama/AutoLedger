package com.autoledger.data

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import javax.crypto.AEADBadTagException

class TransportCryptoTest {

    @Test
    fun roundtripEncryptAndDecryptUtf8Bill() {
        val secret = "demo-cloud-secret-2026"
        val orig = JSONObject().apply {
            put("user", "alice")
            put("merchant", "蜜雪冰城")
            put("amount_cents", 500)
            put("purpose", "奶茶")
        }
        val env1 = TransportCrypto.encryptEnvelope(secret, orig)
        val env2 = TransportCrypto.encryptEnvelope(secret, orig)
        // 随机 IV 确保同样明文每次密文完全不同
        assertNotEquals(env1, env2)
        assertTrue(!env1.contains("蜜雪冰城"))

        val dec = TransportCrypto.decryptEnvelope(secret, env1)
        assertEquals("alice", dec.getString("user"))
        assertEquals("蜜雪冰城", dec.getString("merchant"))
        assertEquals(500, dec.getInt("amount_cents"))
    }

    @Test(expected = AEADBadTagException::class)
    fun wrongSecretFailsGcmTag() {
        val env = TransportCrypto.encryptEnvelope("secret-A", JSONObject().put("k", "v"))
        TransportCrypto.decryptEnvelope("secret-B", env)
    }

    @Test
    fun decryptsPythonGeneratedAesGcmVectorByteForByte() {
        // 由服务端 server/app/crypto_transport.py 生成的标准密文测试向量
        val pyVector = """{"v": 1, "iv": "q55EqgfitWThy+ID", "ct": "xdBEz7Zf3YdFLhDjc3dyUPI8gyGY9OsQVuDeFHzHe9dDg5ZI7eY2umvgSUyLCeChEriX5oOyUtiKZA8QGkku146IjBC77xRIvRJYiho2"}"""
        val dec = TransportCrypto.decryptEnvelope("demo-cloud-secret-2026", pyVector)
        assertEquals("alice", dec.getString("user"))
        assertEquals("瑞幸咖啡", dec.getString("merchant"))
        assertEquals(1990, dec.getInt("amount_cents"))
    }
}
