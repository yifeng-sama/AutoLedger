package com.autoledger.parser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class BankAndRefundParserTest {

    @Test
    fun parsesMainstreamBankSmsChannels() {
        val ccb = BankSmsParser.parse(
            "95533",
            "您尾号4321的储蓄卡账户12月04日09时15分消费支出人民币38.50元（美团外卖），活期余额1234.56元。【建设银行】"
        )
        assertNotNull(ccb)
        assertEquals("sms_ccb", ccb!!.channel)
        assertEquals("expense", ccb.direction)
        assertEquals(3850L, ccb.amountCents)
        assertEquals("4321", ccb.cardLast4)
        assertEquals("美团外卖", ccb.merchant)

        val abc = BankSmsParser.parse(
            "95599",
            "【中国农业银行】您尾号5678账户12月04日完成财付通交易人民币-26.80，余额500.00。"
        )
        assertNotNull(abc)
        assertEquals("sms_abc", abc!!.channel)
        assertEquals("expense", abc.direction)
        assertEquals(2680L, abc.amountCents)
        assertEquals("5678", abc.cardLast4)

        val boc = BankSmsParser.parse(
            "95566",
            "【中国银行】您的借记卡(尾号8899)于12月04日支取人民币50.00元，交易后余额888.00元。"
        )
        assertNotNull(boc)
        assertEquals("sms_boc", boc!!.channel)
        assertEquals("expense", boc.direction)
        assertEquals(5000L, boc.amountCents)
        assertEquals("8899", boc.cardLast4)

        val comm = BankSmsParser.parse(
            "95559",
            "您尾号6611的交通银行信用卡消费人民币128.00元（京东商城），当前可用余额9000元。"
        )
        assertNotNull(comm)
        assertEquals("sms_comm", comm!!.channel)
        assertEquals(12800L, comm.amountCents)
        assertEquals("京东商城", comm.merchant)

        val refundSms = BankSmsParser.parse(
            "95555",
            "您尾号1234的招商银行信用卡退款人民币89.00元（淘宝网），当前余额1000.00元。"
        )
        assertNotNull(refundSms)
        assertEquals("income", refundSms!!.direction)
        assertEquals(8900L, refundSms.amountCents)
        assertEquals("淘宝网退款", refundSms.merchant)

        // 信用卡还款必须继续过滤，避免重复记成支出
        val repay = BankSmsParser.parse(
            "95533",
            "【建设银行】您尾号4321的信用卡于12月04日还款人民币1200.00元。"
        )
        assertNull(repay)
    }

    @Test
    fun parsesWechatAndAlipayRefundNotifications() {
        val wxRefund = PaymentScreenParser.parseNotification(
            PaymentScreenParser.PKG_WECHAT,
            "微信支付",
            "退款到账通知：来自淘宝的退款¥69.90已原路退回零钱"
        )
        assertNotNull(wxRefund)
        assertEquals("wechat", wxRefund!!.channel)
        assertEquals("income", wxRefund.direction)
        assertEquals(6990L, wxRefund.amountCents)
        assertEquals("淘宝退款", wxRefund.merchant)

        val aliRefund = PaymentScreenParser.parseNotification(
            PaymentScreenParser.PKG_ALIPAY,
            "支付宝通知",
            "你有一笔美团售后退款已退回余额，金额32.50元"
        )
        assertNotNull(aliRefund)
        assertEquals("alipay", aliRefund!!.channel)
        assertEquals("income", aliRefund.direction)
        assertEquals(3250L, aliRefund.amountCents)
        assertEquals("美团退款", aliRefund.merchant)
    }
}
