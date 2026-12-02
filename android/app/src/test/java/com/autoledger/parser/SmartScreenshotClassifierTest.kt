package com.autoledger.parser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SmartScreenshotClassifierTest {

    @Test
    fun classifiesPickupCodeSmsScreenshot() {
        val lines = listOf(
            "106900001234",
            "【菜鸟驿站】您的包裹已到达东门菜鸟驿站，凭取件码12-3-4567、12-3-4568到店领取"
        )
        val res = SmartScreenshotClassifier.classify(lines)
        assertEquals(SmartScreenshotScene.PICKUP_SMS, res.scene)
        assertEquals(2, res.pickupCodes.size)
        assertEquals("12-3-4567", res.pickupCodes[0].code)
        assertEquals("12-3-4568", res.pickupCodes[1].code)
    }

    @Test
    fun classifiesBankSmsAndIgnoresAccountBalance() {
        val lines = listOf(
            "95555",
            "【招商银行】您尾号1234储蓄卡12月02日12:18在【支付宝-瑞幸咖啡】快捷支付扣款人民币19.90元，可用余额3520.10元。"
        )
        val res = SmartScreenshotClassifier.classify(lines)
        assertEquals(SmartScreenshotScene.SINGLE_TX, res.scene)
        assertNotNull(res.transaction)
        assertEquals(1990L, res.transaction!!.amountCents)
        assertEquals("expense", res.transaction!!.direction)
        assertTrue(res.transaction!!.merchant.contains("瑞幸"))
    }

    @Test
    fun classifiesGenericBankSmsScreenshot() {
        val lines = listOf(
            "95533",
            "【中国建设银行】您尾号6688的储蓄卡账户12月02日09:10消费支出人民币45.50元（美团外卖），活期余额1280.00元。"
        )
        val res = SmartScreenshotClassifier.classify(lines)
        assertEquals(SmartScreenshotScene.SINGLE_TX, res.scene)
        assertNotNull(res.transaction)
        assertEquals(4550L, res.transaction!!.amountCents)
        assertTrue(res.transaction!!.paymentMethod.contains("6688"))
    }

    @Test
    fun classifiesMultiBillLedgerScreenshot() {
        val lines = listOf(
            "微信账单",
            "2026年12月 全部交易类型",
            "支出 ¥128.50 收入 ¥0.00",
            "星巴克咖啡 -32.00",
            "12月2日 09:15",
            "美团外卖 -28.50",
            "12月1日 18:30",
            "地铁出行 -6.00",
            "12月1日 08:20"
        )
        val res = SmartScreenshotClassifier.classify(lines)
        assertEquals(SmartScreenshotScene.LEDGER_BILLS, res.scene)
        assertTrue(res.billHintCount >= 3)
    }

    @Test
    fun classifiesSubscriptionScreenshot() {
        val lines = listOf(
            "88VIP会员中心",
            "88VIP生活卡",
            "2027-03-06到期"
        )
        val res = SmartScreenshotClassifier.classify(lines)
        assertEquals(SmartScreenshotScene.SUBSCRIPTION, res.scene)
        assertNotNull(res.subscription)
        assertEquals("淘宝88VIP", res.subscription!!.name)
        assertEquals("2027-03-06", res.subscription!!.expireDate)
        assertEquals(8800L, res.subscription!!.amountCents)
    }
}
