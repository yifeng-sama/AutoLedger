package com.autoledger.parser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class PickupCodeParserTest {

    @Test
    fun parsesCainiaoSingleAndMultiCodes() {
        val single = PickupCodeParser.parse(
            "106900001234",
            "【菜鸟驿站】您的中通包裹已到阳光小区南门菜鸟驿站，凭取件码12-3-4567到店领取，营业时间09:00-21:00。"
        )
        assertNotNull(single)
        assertEquals("12-3-4567", single!!.code)
        assertEquals("菜鸟驿站", single.carrier)
        assertEquals("阳光小区南门菜鸟驿站", single.station)

        val multi = PickupCodeParser.parseAll(
            "106900001234",
            "【菜鸟驿站】您有2个包裹到达青青家园菜鸟驿站，取件码为 8-1-2045、8-1-2046，请及时领取。"
        )
        assertEquals(2, multi.size)
        assertEquals("8-1-2045", multi[0].code)
        assertEquals("8-1-2046", multi[1].code)
    }

    @Test
    fun parsesFengchaoTuxiMamaAndJdLockers() {
        val fc = PickupCodeParser.parse(
            "106900008888",
            "【丰巢】请凭取件码839201到星河湾东门丰巢快递柜取您的顺丰包裹，超过18小时将收费。"
        )
        assertNotNull(fc)
        assertEquals("839201", fc!!.code)
        assertEquals("丰巢", fc.carrier)

        val tuxi = PickupCodeParser.parse(
            "106900009999",
            "【兔喜生活】取件码 B12-08，您的圆通包裹已到达滨江花园兔喜生活，请尽快取件。"
        )
        assertNotNull(tuxi)
        assertEquals("B12-08", tuxi!!.code)
        assertEquals("兔喜生活", tuxi.carrier)

        val jd = PickupCodeParser.parse(
            "106900007777",
            "【京东快递】您的快递已存放在写字楼一层京东快递柜，开箱码：654321。"
        )
        assertNotNull(jd)
        assertEquals("654321", jd!!.code)
        assertEquals("京东快递", jd.carrier)
    }

    @Test
    fun parsesPingPickupWithoutExplicitCodeWord() {
        val res = PickupCodeParser.parse(
            "106900006666",
            "【妈妈驿站】您的包裹已到站，请凭 4-18-02 到店取件。"
        )
        assertNotNull(res)
        assertEquals("4-18-02", res!!.code)
        assertEquals("妈妈驿站", res.carrier)
    }

    @Test
    fun rejectsLoginOtpAndBankSms() {
        assertNull(
            PickupCodeParser.parse(
                "106900001111",
                "【某出行平台】您的登录验证码是 482910，5分钟内有效，切勿泄露给他人。"
            )
        )
        assertNull(
            PickupCodeParser.parse(
                "95588",
                "【工商银行】您尾号0000卡11月30日12:30快捷支付支出38.50元，余额1200.00元。"
            )
        )
        assertNull(
            PickupCodeParser.parse(
                "106900002222",
                "【快递通知】您的包裹正在派送中，快递员电话13800138000，请注意接听。"
            )
        )
    }
}
