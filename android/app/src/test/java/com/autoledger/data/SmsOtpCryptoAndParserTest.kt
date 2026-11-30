package com.autoledger.data

import com.autoledger.parser.SmsOtpParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import javax.crypto.AEADBadTagException

class SmsOtpCryptoAndParserTest {

    @Test
    fun chacha20Poly1305EncryptAndDecryptRoundtrip() {
        val secret = "demo-shared-transport-secret-2026"
        val payload = OtpPlainPayload(
            code = "482916",
            appName = "招商银行",
            sender = "95555",
            body = "【招商银行】您本次登录验证码为482916，5分钟内有效。",
            receivedAt = 1795596000000L
        )
        val blob1 = SmsOtpCrypto.encryptOtp(secret, "", payload, sourceDevice = "PhoneA")
        val blob2 = SmsOtpCrypto.encryptOtp(secret, "", payload, sourceDevice = "PhoneA")

        // 每条短信随机 16B salt + 12B nonce，同明文密文完全不同且不含明文验证码
        assertNotEquals(blob1.saltB64, blob2.saltB64)
        assertNotEquals(blob1.nonceB64, blob2.nonceB64)
        assertNotEquals(blob1.ctB64, blob2.ctB64)
        assertTrue(!blob1.ctB64.contains("482916"))

        val dec = SmsOtpCrypto.decryptOtp(secret, "", blob1)
        assertEquals("482916", dec.code)
        assertEquals("招商银行", dec.appName)
        assertEquals("95555", dec.sender)
        assertEquals(payload.body, dec.body)
    }

    @Test(expected = AEADBadTagException::class)
    fun wrongExtraPassphraseFailsPoly1305Tag() {
        val payload = OtpPlainPayload("952710", "微信", "1069", "【微信】验证码952710", 1795596000000L)
        val blob = SmsOtpCrypto.encryptOtp("shared-secret", "pin-6688", payload)
        SmsOtpCrypto.decryptOtp("shared-secret", "wrong-pin", blob)
    }

    @Test
    fun parsesCommonChineseAndEnglishOtpSmsAndRejectsBankBills() {
        val c1 = SmsOtpParser.parse("95555", "【招商银行】尊敬的客户，您正在登录掌上生活，验证码为：482916，5分钟内有效，请勿泄露。")
        assertNotNull(c1)
        assertEquals("482916", c1!!.code)
        assertEquals("招商银行", c1.appName)

        val c2 = SmsOtpParser.parse("10690", "【支付宝】校验码903188，您正在进行登录操作，请勿将校验码泄露给他人。")
        assertNotNull(c2)
        assertEquals("903188", c2!!.code)
        assertEquals("支付宝", c2.appName)

        val c3 = SmsOtpParser.parse("Google", "G-715204 is your Google verification code.")
        assertNotNull(c3)
        assertEquals("715204", c3!!.code)

        val c4 = SmsOtpParser.parse("1069", "【美团】650921是您的登录验证码，10分钟内有效。")
        assertNotNull(c4)
        assertEquals("650921", c4!!.code)
        assertEquals("美团", c4.appName)

        // 普通银行扣款短信（不含验证码关键词）必须拒绝，不能误当成验证码！
        val bankBill = SmsOtpParser.parse("95588", "您尾号1234卡11月25日12:30快捷支付支出(瑞幸咖啡)19.90元，余额1200.50元。【工商银行】")
        assertNull(bankBill)
    }
}
