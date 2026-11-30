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
    fun parsesYixiaogeJdStationAndDuoduoPatterns() {
        // 1. 驿小哥「请凭 A21-1-1584 到店 XX 店提取」（使用通用脱敏地名）
        val yxg = PickupCodeParser.parseAll(
            "106900003001",
            "【驿小哥】您好，您微信小店的顺丰 快递1001已到，请凭A21-1-1584到店阳光大学南院店提取。"
        )
        assertEquals(1, yxg.size)
        assertEquals("A21-1-1584", yxg[0].code)
        assertEquals("驿小哥", yxg[0].carrier)
        assertEquals("阳光大学南院店", yxg[0].station)

        // 2. 京东快递服务站「请凭取件码 T2347 到取走您的京东快递包裹」
        val jdStation = PickupCodeParser.parseAll(
            "106900003002",
            "【京东快递服务站】请凭取件码T2347到取走您的京东快递包裹"
        )
        assertEquals(1, jdStation.size)
        assertEquals("T2347", jdStation[0].code)
        assertEquals("京东快递服务站", jdStation[0].carrier)
        assertEquals("京东快递服务站", jdStation[0].station)

        // 3. 圆通 / 申通「凭 308-4-5422 到多多驿站取尾号 XXXX 包裹」
        val yto = PickupCodeParser.parseAll(
            "106900003003",
            "【圆通快递】凭308-4-5422到多多驿站取尾号0001包裹"
        )
        assertEquals(1, yto.size)
        assertEquals("308-4-5422", yto[0].code)
        assertEquals("圆通", yto[0].carrier)
        assertEquals("多多驿站", yto[0].station)

        val sto = PickupCodeParser.parseAll(
            "106900003004",
            "【申通快递】凭306-5-6507到多多驿站取尾号0002包裹"
        )
        assertEquals(1, sto.size)
        assertEquals("306-5-6507", sto[0].code)
        assertEquals("申通", sto[0].carrier)
        assertEquals("多多驿站", sto[0].station)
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
