package com.autoledger

import com.autoledger.notification.HyperFocusHelper
import com.autoledger.notification.LedgerNotificationHelper
import com.autoledger.parser.BankSmsParser
import com.autoledger.parser.PaymentScreenParser
import com.autoledger.parser.SubscriptionOcrParser
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ParserUnitTest {

    @Test
    fun testIcbcSmsExpense() {
        val sms = "您尾号1234卡11月23日12:30快捷支付支出(支付宝-麦当劳)18.50元，余额1234.56元。【工商银行】"
        val res = BankSmsParser.parse("95588", sms)
        assertNotNull(res)
        assertEquals("sms_icbc", res!!.channel)
        assertEquals(1850L, res.amountCents)
        assertEquals("expense", res.direction)
        assertEquals("1234", res.cardLast4)
        assertEquals("麦当劳", res.merchant)
    }

    @Test
    fun testIcbcDirectPosCardExpense() {
        val sms = "您尾号1234卡11月23日08:15POS消费支出(中石化加油站)200.00元，活期余额5432.10元。【工商银行】"
        val res = BankSmsParser.parse("95588", sms)
        assertNotNull(res)
        assertEquals("sms_icbc", res!!.channel)
        assertEquals(20000L, res.amountCents)
        assertEquals("expense", res.direction)
        assertEquals("中石化加油站", res.merchant)
    }

    @Test
    fun testCmbSmsAlipayShortcut() {
        val sms = "您账户8888于11月23日12:30在【支付宝-瑞幸咖啡】快捷支付扣款人民币9.90元，余额1234.56元。[招商银行]"
        val res = BankSmsParser.parse("95555", sms)
        assertNotNull(res)
        assertEquals("sms_cmb", res!!.channel)
        assertEquals(990L, res.amountCents)
        assertEquals("8888", res.cardLast4)
        assertEquals("瑞幸咖啡", res.merchant)
    }

    @Test
    fun testCmbCreditCardAndRefund() {
        val sms1 = "您尾号6666的招行信用卡11月23日19:00消费人民币188.00元（美团点评）。[招商银行]"
        val r1 = BankSmsParser.parse("95555", sms1)
        assertNotNull(r1)
        assertEquals(18800L, r1!!.amountCents)
        assertEquals("美团点评", r1.merchant)
        assertEquals("6666", r1.cardLast4)

        val sms2 = "您账户8888于11月23日20:00收到消费退款人民币38.50元，余额1273.06元。[招商银行]"
        val r2 = BankSmsParser.parse("95555", sms2)
        assertNotNull(r2)
        assertEquals("income", r2!!.direction)
        assertEquals(3850L, r2.amountCents)
    }

    @Test
    fun testIgnoreOtpAndPromoSms() {
        val otp = "验证码839201，您正在进行快捷支付验证，请勿向他人泄露。【工商银行】"
        assertNull(BankSmsParser.parse("95588", otp))

        val bill = "您尾号8888招行信用卡11月账单已出，本期账单人民币3200.00元，最低还款320.00元。[招商银行]"
        assertNull(BankSmsParser.parse("95555", bill))
    }

    @Test
    fun testWechatPaymentSuccessScreen() {
        val lines = listOf(
            "支付成功",
            "星巴克咖啡(科技园店)",
            "¥35.00",
            "付款方式",
            "招商银行储蓄卡(8888)",
            "完成"
        )
        val res = PaymentScreenParser.parseScreen(PaymentScreenParser.PKG_WECHAT, lines)
        assertNotNull(res)
        assertEquals("wechat", res!!.channel)
        assertEquals(3500L, res.amountCents)
        assertEquals("星巴克咖啡(科技园店)", res.merchant)
        assertEquals("8888", res.cardLast4)
    }

    @Test
    fun testAlipayPaymentSuccessSplitCurrencyOcr() {
        val lines = listOf(
            "付款成功",
            "¥",
            "126.80",
            "收款方",
            "山姆会员商店",
            "已优惠 ¥5.00",
            "付款方式",
            "花呗",
            "完成"
        )
        val res = PaymentScreenParser.parseScreen(PaymentScreenParser.PKG_ALIPAY, lines)
        assertNotNull(res)
        assertEquals("alipay", res!!.channel)
        assertEquals(12680L, res.amountCents)
        assertEquals("山姆会员商店", res.merchant)
    }

    @Test
    fun testIgnoreWechatChatAndBillList() {
        val chatLines = listOf("张三", "我刚才支付成功了 ¥50.00", "按住说话", "发送消息")
        assertNull(PaymentScreenParser.parseScreen(PaymentScreenParser.PKG_WECHAT, chatLines))

        val passwordLines = listOf("请输入支付密码", "麦当劳", "¥38.50")
        assertNull(PaymentScreenParser.parseScreen(PaymentScreenParser.PKG_WECHAT, passwordLines))
    }

    @Test
    fun testHyperFocusIslandJsonPayload() {
        val rawJson = HyperFocusHelper.buildFocusParamJson(
            channel = "alipay",
            direction = "expense",
            amountText = "38.50",
            category = "餐饮",
            merchant = "麦当劳",
            purpose = "午餐",
            title = "支付宝支出 ¥38.50 · 餐饮",
            body = "商户：麦当劳 | 目的：午餐",
            protocolVersion = 3
        )
        val root = JSONObject(rawJson)
        val paramV2 = root.getJSONObject("param_v2")
        assertEquals(3, paramV2.getInt("protocol"))
        assertTrue(paramV2.getBoolean("islandFirstFloat"))
        assertEquals("支付宝支出 ¥38.50 · 餐饮", paramV2.getJSONObject("baseInfo").getString("title"))

        val buttons = paramV2.getJSONArray("textButton")
        assertEquals(3, buttons.length())
        assertEquals("确认无误", buttons.getJSONObject(0).getString("actionTitle"))
        assertEquals("修改目的", buttons.getJSONObject(1).getString("actionTitle"))
        assertEquals("误记撤销", buttons.getJSONObject(2).getString("actionTitle"))

        val island = paramV2.getJSONObject("param_island")
        val big = island.getJSONObject("bigIslandArea")
        assertEquals("麦当劳", big.getJSONObject("imageTextInfoLeft").getJSONObject("textInfo").getString("title"))
        assertEquals("-¥38.50", big.getJSONObject("imageTextInfoRight").getJSONObject("textInfo").getString("title"))
        assertEquals("miui.focus.pic_app", island.getJSONObject("smallIslandArea").getJSONObject("picInfo").getString("pic"))
        assertEquals(3, paramV2.getInt("timeout"))
        assertEquals("close", paramV2.getString("reopen"))
    }

    @Test
    fun testPickupLiveIslandPayloadAndChipText() {
        val rawJson = HyperFocusHelper.buildPickupFocusParamJson(
            primaryCode = "8-2-1024",
            primaryStation = "示例菜鸟驿站",
            unpickedCount = 2,
            title = "2件待取 · 8-2-1024",
            body = "8-2-1024 · 示例菜鸟驿站\nT9988 · 示例服务站",
            enableFloat = true,
            protocolVersion = 3
        )
        assertTrue(rawJson.toByteArray(Charsets.UTF_8).size < 3072)
        val paramV2 = JSONObject(rawJson).getJSONObject("param_v2")
        assertEquals(3, paramV2.getInt("protocol"))
        assertEquals(720, paramV2.getInt("timeout"))
        assertEquals("close", paramV2.getString("reopen"))
        assertEquals("miui.focus.pic_app", paramV2.getJSONObject("picInfo").getString("pic"))
        val island = paramV2.getJSONObject("param_island")
        assertEquals(43200, island.getInt("islandTimeout"))
        assertEquals(false, island.getBoolean("islandOrder"))
        val big = island.getJSONObject("bigIslandArea")
        assertEquals("示例菜鸟驿站", big.getJSONObject("imageTextInfoLeft").getJSONObject("textInfo").getString("title"))
        assertEquals("8-2-1024", big.getJSONObject("textInfo").getString("title"))
        assertEquals("+1件", big.getJSONObject("textInfo").getString("content"))

        // 锁屏第二行 4 字极简标签验证
        assertEquals("多多驿站", LedgerNotificationHelper.lockScreenFourCharLabel("示例大学南院多多驿站", "圆通", 1))
        assertEquals("南院店", LedgerNotificationHelper.lockScreenFourCharLabel("示例大学南院店", "顺丰", 1))
        assertEquals("京东驿站", LedgerNotificationHelper.lockScreenFourCharLabel("京东快递服务站", "京东", 1))
        assertEquals("菜鸟驿站", LedgerNotificationHelper.lockScreenFourCharLabel("东门菜鸟驿站", "菜鸟", 1))
        assertEquals("2件待取", LedgerNotificationHelper.lockScreenFourCharLabel("示例驿站", "顺丰", 2))
        assertEquals("待取快递", LedgerNotificationHelper.lockScreenFourCharLabel("", "", 1))

        // 解锁后小胶囊仅保留取件码（<=9 静态，>9 往返平滑帧）
        assertEquals(listOf("T9988"), LedgerNotificationHelper.buildCodeOnlyPingPongFrames("T9988", 9))
        assertEquals(listOf("8-2-1024"), LedgerNotificationHelper.buildCodeOnlyPingPongFrames("8-2-1024", 9))
        assertEquals(
            listOf("B12-3-567", "12-3-5678"),
            LedgerNotificationHelper.buildCodeOnlyPingPongFrames("B12-3-5678", 9)
        )
        assertEquals(
            listOf("B12-34-56", "12-34-567", "2-34-5678", "12-34-567"),
            LedgerNotificationHelper.buildCodeOnlyPingPongFrames("B12-34-5678", 9)
        )
    }

    @Test
    fun testAutoDetectWechatAndAlipayFamilyCard() {
        val wxFamilyLines = listOf("支付成功", "盒马鲜生", "¥66.00", "付款方式", "亲属卡", "完成")
        val r1 = PaymentScreenParser.parseScreen(PaymentScreenParser.PKG_WECHAT, wxFamilyLines)
        assertNotNull(r1)
        assertEquals("custody", r1!!.owner)

        val aliNotice = PaymentScreenParser.parseNotification(
            PaymentScreenParser.PKG_ALIPAY,
            "亲情卡扣款提醒",
            "对方使用亲情卡在瑞幸咖啡消费 ¥18.00"
        )
        assertNotNull(aliNotice)
        assertEquals("custody", aliNotice!!.owner)
        assertEquals(1800L, aliNotice.amountCents)
    }

    @Test
    fun testAlipaySuccessPageWithHeavyBottomAdsAndAllBillsButton() {
        // 真实新版支付宝付款成功页：底部带“全部账单”、立减广告和多个 ¥ 优惠券，绝不能再误杀！
        val lines = listOf(
            "完成",
            "付款成功",
            "¥23.50",
            "收款方",
            "美团外卖",
            "付款方式",
            "招商银行储蓄卡(8888)",
            "已优惠 ¥2.00",
            "查看全部账单",
            "领 ¥5.00 消费红包",
            "花呗立减 ¥3.00",
            "余额宝昨日收益体验金 ¥1.88",
            "消费满减 ¥10.00"
        )
        val res = PaymentScreenParser.parseScreen(PaymentScreenParser.PKG_ALIPAY, lines)
        assertNotNull(res)
        assertEquals("alipay", res!!.channel)
        assertEquals(2350L, res.amountCents)
        assertEquals("美团外卖", res.merchant)
        assertEquals("8888", res.cardLast4)
    }

    @Test
    fun testAlipayIntegerNotificationAndOcrTrigger() {
        val n1 = PaymentScreenParser.parseNotification(
            PaymentScreenParser.PKG_ALIPAY,
            "支付宝动账通知",
            "你有一笔15元的支出，余额1200.50元"
        )
        assertNotNull(n1)
        assertEquals(1500L, n1!!.amountCents)
        assertEquals("expense", n1.direction)

        assertTrue(
            PaymentScreenParser.looksLikePaymentPageMissingAmount(
                PaymentScreenParser.PKG_ALIPAY,
                listOf("完成"),
                "com.alipay.android.msp.ui.views.MspContainerActivity"
            )
        )
    }

    @Test
    fun testSubscriptionOcrParserAutoRenewAndExpiryVsPurchaseDate() {
        val lines = listOf(
            "哔哩哔哩大会员管理",
            "开通时间：2025-11-01",
            "连续包月自动续费已开启",
            "下次扣款日期：2026年12月05日",
            "续费金额 ¥15.00/月",
            "原价 ¥25.00 限时立减 ¥10.00"
        )
        val parsed = SubscriptionOcrParser.parse(lines, refYear = 2026)
        assertEquals("B站大会员", parsed.name)
        assertEquals("2026-12-05", parsed.expireDate)
        assertEquals(1500L, parsed.amountCents)
        assertEquals("monthly", parsed.billingCycle)
        assertTrue(parsed.autoRenew)
        assertEquals("娱乐", parsed.category)
    }

    @Test
    fun testSubscriptionOcrParserExplicitlyClosedAutoRenew() {
        val lines = listOf(
            "爱奇艺黄金VIP会员",
            "有效期至 2027.03.18",
            "年卡 148元/年",
            "已关闭自动续费"
        )
        val parsed = SubscriptionOcrParser.parse(lines, refYear = 2026)
        assertEquals("爱奇艺VIP", parsed.name)
        assertEquals("2027-03-18", parsed.expireDate)
        assertEquals(14800L, parsed.amountCents)
        assertEquals("yearly", parsed.billingCycle)
        assertFalse(parsed.autoRenew)
    }

    @Test
    fun testRealScreenshotsJdPlusBaiduNetdiskBikeCardAndBilibiliNextYearPrice() {
        // 1. 京东 PLUS：两位年份 27.09.04到期，忽略已省 65.25 元与 18 元外卖券，自动使用预估年费
        val jd = SubscriptionOcrParser.parse(
            listOf("PLUS会员", "年卡", "本期已省65.25元", "27.09.04到期", "0元领星巴克可叠加18元外卖券"),
            refYear = 2026
        )
        assertEquals("京东PLUS会员", jd.name)
        assertEquals("2027-09-04", jd.expireDate)
        assertEquals("yearly", jd.billingCycle)
        assertFalse(jd.priceFound)
        assertTrue(jd.priceEstimated)
        assertEquals(9900L, jd.amountCents)

        // 2. 百度网盘 SVIP：识别自身且不被底部“网易云音乐会员月卡8元”“百度地图100元打车券”广告带偏
        val bd = SubscriptionOcrParser.parse(
            listOf("我的会员", "1**1 SVIP至2026-12-28", "SVIP 5", "10T大空间", "百度地图 100元打车券包", "网易云音乐会员月卡8元"),
            refYear = 2026
        )
        assertEquals("百度网盘SVIP", bd.name)
        assertEquals("2026-12-28", bd.expireDate)
        assertTrue(bd.priceEstimated)

        // 3. 单车骑行卡：忽略“已过期 2026-10-28”，自动叠加“待生效 30天” -> 2026-12-28
        val bike = SubscriptionOcrParser.parse(
            listOf("我的骑行卡", "单车天津市时长卡·5天", "有效期 2026-11-28", "单车全国时长卡·30天", "前置卡用完后自动生效", "待生效", "单车天津市时长卡·0天", "有效期 2026-10-28", "已过期"),
            refYear = 2026
        )
        assertEquals("共享单车骑行卡", bike.name)
        assertEquals("2026-12-28", bike.expireDate)
        assertEquals("manual", bike.renewModeHint)

        // 4. B站大会员：优先取次年自动续费价 168 元而非首年折扣 148 元与联合会员 268 元
        val bili = SubscriptionOcrParser.parse(
            listOf("大会员2027.09.06到期", "连续包年", "¥148", "每年按168元自动续费，可随时取消自动续费", "联合会员 大会员+QQ音乐 ¥268"),
            refYear = 2026
        )
        assertEquals("B站大会员", bili.name)
        assertEquals("2027-09-06", bili.expireDate)
        assertEquals(16800L, bili.amountCents)
        assertTrue(bili.priceFound)
        assertFalse(bili.priceEstimated)
    }

    @Test
    fun testBlockWechatAndAlipayHomeChatListFalsePositives() {
        // 防误报回归 #112：每次打开微信主界面，聊天列表里的“微信支付 | 上午11:22 | 已支付¥16.00”绝不能触发！
        val wechatChatList = listOf(
            "浮窗",
            "退出星标",
            "天津大学生家教群8",
            "上午11:57",
            "王珍 6.30: 天津112403W 高三，数学",
            "南十五宿舍群",
            "上午11:53",
            "宿管刘姨: [动画表情] 稍等",
            "微信支付",
            "上午11:22",
            "已支付¥16.00",
            "服务号",
            "上午11:16"
        )
        assertNull(PaymentScreenParser.parseScreen(PaymentScreenParser.PKG_WECHAT, wechatChatList, "com.tencent.mm.ui.LauncherUI"))
        // 即使没有 className（如走 OCR）也必须 100% 拦截！
        assertNull(PaymentScreenParser.parseScreen(PaymentScreenParser.PKG_WECHAT, wechatChatList, null))
        assertFalse(PaymentScreenParser.looksLikePaymentPageMissingAmount(PaymentScreenParser.PKG_WECHAT, wechatChatList, "com.tencent.mm.ui.LauncherUI"))

        // 防误报回归 #111：支付宝消息列表页“消息(8) | 全部会话 | 2周前的消息”绝不能触发！
        val alipayMsgList = listOf(
            "消息(8)",
            "一键清除",
            "搜索好友等",
            "通讯录",
            "理财盘友圈",
            "2周前的消息",
            "支付成功 ¥180.00",
            "全部会话"
        )
        assertNull(PaymentScreenParser.parseScreen(PaymentScreenParser.PKG_ALIPAY, alipayMsgList, null))
    }

    @Test
    fun testWechatRealPaymentKindaTransferAndNotificationGuards() {
        // 1. 微信真实支付结果页（即使带“分享到朋友圈”促销文案，也不能再被误杀！）
        val realWechatPay = listOf(
            "支付成功",
            "罗森便利店",
            "￥10.90",
            "付款方式",
            "招商银行储蓄卡(8888)",
            "分享到朋友圈领立减金",
            "完成"
        )
        val res1 = PaymentScreenParser.parseScreen(
            PaymentScreenParser.PKG_WECHAT,
            realWechatPay,
            "com.tencent.mm.framework.app.UIPageFragmentActivity"
        )
        assertNotNull(res1)
        assertEquals(1090L, res1!!.amountCents)
        assertEquals("罗森便利店", res1.merchant)

        // 2. 微信 8.0+ Kinda 支付结果页若节点缺失金额，必须能触发静默 OCR 兜底！
        assertTrue(
            PaymentScreenParser.looksLikePaymentPageMissingAmount(
                PaymentScreenParser.PKG_WECHAT,
                listOf("完成"),
                "com.tencent.mm.framework.app.UIPageFragmentActivity"
            )
        )
        assertTrue(
            PaymentScreenParser.looksLikePaymentPageMissingAmount(
                PaymentScreenParser.PKG_WECHAT,
                listOf("完成"),
                "com.tencent.mm.plugin.wallet_core.ui.WalletOrderInfoNewUI"
            )
        )

        // 3. 微信向好友转账结果页（“待张三收款” + “完成”）
        val transferLines = listOf("待张三收款", "￥100.00", "转账说明", "完成")
        val res2 = PaymentScreenParser.parseScreen(
            PaymentScreenParser.PKG_WECHAT,
            transferLines,
            "com.tencent.mm.plugin.remittance.ui.RemittanceResultNewUI"
        )
        assertNotNull(res2)
        assertEquals(10000L, res2!!.amountCents)
        assertEquals("转账给张三", res2.merchant)

        // 4. 微信系统通知：官方“微信支付”命中，好友群聊说“已支付¥16.00”绝不误报！
        val officialNotif = PaymentScreenParser.parseNotification(
            PaymentScreenParser.PKG_WECHAT,
            "微信支付",
            "[2条] 微信支付: 已支付¥16.00"
        )
        assertNotNull(officialNotif)
        assertEquals(1600L, officialNotif!!.amountCents)

        val friendChatNotif = PaymentScreenParser.parseNotification(
            PaymentScreenParser.PKG_WECHAT,
            "天津大学生家教群",
            "王珍: 我刚才已支付¥16.00"
        )
        assertNull(friendChatNotif)
    }
}
