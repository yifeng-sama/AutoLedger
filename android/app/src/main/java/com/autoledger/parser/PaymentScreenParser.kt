package com.autoledger.parser

import kotlin.math.roundToLong

object PaymentScreenParser {

    const val PKG_WECHAT = "com.tencent.mm"
    const val PKG_ALIPAY = "com.eg.android.AlipayGphone"

    // 微信/支付宝「支付成功结果页」强锚点（注意：不再裸用“已支付”，避免命中微信首页聊天列表“微信支付：已支付¥16.00”！）
    private val STRONG_SUCCESS_ANCHORS = listOf(
        "支付成功",
        "付款成功",
        "交易成功",
        "向商家付款成功",
        "已向商家付款",
        "扫码付款成功",
        "收款成功",
        "付款完成",
        "支付完成"
    )

    // 微信转账结果页锚点（如 “待张三收款” + “完成”）
    private val WECHAT_TRANSFER_ANCHOR = Regex("^待.{1,16}收款$")

    // 弱锚点：仅在明确非列表页且带有“完成/付款方式/收款方”等结果页元素时才生效
    private val WEAK_SUCCESS_ANCHORS = listOf("已支付", "付款给")

    // 绝对非支付结果页的 Activity（彻底杜绝打开微信聊天列表/公众号聊天记录/支付宝消息列表时误报！）
    private val BLOCKED_WECHAT_ACTIVITIES = listOf(
        "launcherui",
        "chattingui",
        "snstimelineui",
        "ftsmainui",
        "ftsbaseui",
        "contactinfoui",
        "walletbalancemanagerui",
        "walletbalancefetchui",
        "mallindexui",
        "mallindexuiV2".lowercase(),
        "settingui",
        "biztimeline"
    )

    private val BLOCKED_ALIPAY_ACTIVITIES = listOf(
        "alipaylogin",
        "msgbox",
        "socialchat",
        "chatactivity",
        "contactlist",
        "timeline"
    )

    // 聊天列表 / 消息列表 / 公众号历史消息的强特征词：只要命中，绝不可能是支付结果页！
    private val CHAT_OR_HOME_LIST_MARKERS = listOf(
        "浮窗",
        "退出星标",
        "订阅号消息",
        "服务号",
        "折叠的群聊",
        "一键清除",
        "搜索好友等",
        "全部会话",
        "[动画表情]",
        "[图片]",
        "[语音]",
        "[视频]",
        "[文件]",
        "切换到按住说话",
        "更多功能按钮",
        "2周前的消息",
        "1周前的消息",
        "理财盘友圈",
        "来自热门推荐"
    )

    // 微信/支付宝主页底部导航栏（同时命中 >= 2 个说明处于主界面，绝非支付成功页）
    private val WECHAT_HOME_TABS = listOf("微信", "通讯录", "发现", "我")
    private val ALIPAY_HOME_TABS = listOf("首页", "理财", "生活", "消息", "我的")

    // 会话列表里的时间戳行（同时出现 >= 2 条说明在浏览聊天列表或历史账单列表）
    private val CHAT_LIST_TIME_REGEX = Regex(
        "^(?:(?:上午|下午|凌晨|中午|晚上)\\s*\\d{1,2}:\\d{2}|昨天|前天|周[一二三四五六日天]|星期[一二三四五六日天]|\\d{1,2}月\\d{1,2}日|\\d+周前的消息|\\d+天前的消息)$"
    )

    // 硬排除词：正在输密码、确认付款、聊天输入框、出示付款码或支付失败（已移除“朋友圈”，避免误杀带“分享到朋友圈”按钮的真支付成功页）
    private val HARD_EXCLUDE_MARKERS = listOf(
        "请输入支付密码",
        "输入支付密码",
        "确认支付",
        "确认付款",
        "立即支付",
        "立即付款",
        "使用指纹",
        "指纹支付",
        "面容支付",
        "刷脸支付",
        "向商家付钱",
        "发送消息",
        "按住说话",
        "所在位置",
        "提醒谁看",
        "待支付",
        "支付失败",
        "付款失败",
        "余额不足"
    )

    // 软排除词：历史账单/资产页（无强锚点时生效）
    private val SOFT_LIST_MARKERS = listOf(
        "全部账单",
        "月账单",
        "收支分析",
        "账单统计",
        "昨日收益",
        "总资产",
        "微信支付凭证",
        "支付管理"
    )

    // 金额周围带这些字样属于营销/优惠/余额，绝不能当成实付主金额
    private val NON_PAYMENT_AMOUNT_HINTS = listOf(
        "余额", "立减", "优惠", "已省", "省", "满减", "抵扣", "红包", "积分",
        "金币", "补贴", "原价", "可用", "领", "券", "抽奖", "返现", "体验金", "加息", "收益", "额度", "免息"
    )

    private val UI_NOISE_TEXTS = setOf(
        "支付成功", "付款成功", "交易成功", "已支付", "付款完成", "支付完成",
        "完成", "返回", "关闭", "确定", "知道了", "查看账单", "查看详情",
        "账单详情", "付款方式", "支付方式", "收款方", "商户", "收款人",
        "微信支付", "支付宝", "商家服务", "消费有礼", "摇一摇", "有优惠", "领优惠",
        "电子发票", "开发票", "向商家付款", "支付凭证", "免密支付", "已优惠", "实付",
        "实付金额", "订单金额", "付款金额", "交易时间", "交易单号", "商户单号", "当前状态",
        "扫一扫", "付钱", "收钱", "卡包", "我的", "首页", "消息", "生活", "理财",
        "安全支付中", "使用说明", "转账", "通讯录", "发现", "微信"
    )

    // 支持带 ¥/￥、OCR 把 ¥ 误认成 Y、纯小数（如 28.50）以及带「元」的整数/小数（如 15元、15.5元）
    private val STRICT_DECIMAL_LINE = Regex("^[¥￥Y-]?\\s*([0-9,]+\\.\\d{1,2})\\s*元?$")
    private val STRICT_YUAN_INT_LINE = Regex("^(?:[¥￥]\\s*([0-9,]+)|([0-9,]+)\\s*元)$")
    private val INLINE_YUAN = Regex("[¥￥]\\s*([0-9,]+(?:\\.\\d{1,2})?)")
    private val SUFFIX_YUAN = Regex("([0-9,]+(?:\\.\\d{1,2})?)\\s*元")
    private val CARD_LAST4_REGEX = Regex("[（(](\\d{4})[）)]")

    data class ParseDiagnostic(
        val payment: ParsedPayment?,
        val reason: String
    )

    // 服务器热更新动态规则（免发 APK 即可即时增补拦截词、黑名单 Activity 与支付锚点）
    @Volatile private var extraBlockedWechatActivities: List<String> = emptyList()
    @Volatile private var extraBlockedAlipayActivities: List<String> = emptyList()
    @Volatile private var extraChatListMarkers: List<String> = emptyList()
    @Volatile private var extraHardExcludeMarkers: List<String> = emptyList()
    @Volatile private var extraStrongSuccessAnchors: List<String> = emptyList()

    fun applyRemoteHotRules(rawJson: String) {
        if (rawJson.isBlank()) return
        try {
            val o = org.json.JSONObject(rawJson)
            fun strList(key: String): List<String> {
                val arr = o.optJSONArray(key) ?: return emptyList()
                return (0 until arr.length()).mapNotNull { i ->
                    arr.optString(i).trim().takeIf { it.isNotEmpty() }
                }
            }
            extraBlockedWechatActivities = strList("extra_blocked_wechat_activities").map { it.lowercase() }
            extraBlockedAlipayActivities = strList("extra_blocked_alipay_activities").map { it.lowercase() }
            extraChatListMarkers = strList("extra_chat_list_markers")
            extraHardExcludeMarkers = strList("extra_hard_exclude_markers")
            extraStrongSuccessAnchors = strList("extra_strong_success_anchors")
        } catch (_: Exception) {
        }
    }

    fun parseScreen(packageName: String, lines: List<String>, className: String? = null): ParsedPayment? =
        parseScreenWithDiagnostic(packageName, lines, className).payment

    fun isBlockedHomeOrChatActivity(packageName: String, className: String?): Boolean {
        val cls = (className ?: "").lowercase()
        if (cls.isBlank()) return false
        return when (packageName) {
            PKG_WECHAT -> BLOCKED_WECHAT_ACTIVITIES.any { cls.contains(it) } ||
                extraBlockedWechatActivities.any { cls.contains(it) }
            PKG_ALIPAY -> BLOCKED_ALIPAY_ACTIVITIES.any { cls.contains(it) } ||
                extraBlockedAlipayActivities.any { cls.contains(it) }
            else -> false
        }
    }

    private fun detectHomeOrChatListReason(packageName: String, cleanedLines: List<String>, fullText: String): String? {
        val markerHit = (CHAT_OR_HOME_LIST_MARKERS + extraChatListMarkers).firstOrNull { fullText.contains(it) }
        if (markerHit != null) return "命中聊天/消息列表($markerHit)"

        // 检测微信/支付宝底部主导航栏
        val tabSet = if (packageName == PKG_WECHAT) WECHAT_HOME_TABS else ALIPAY_HOME_TABS
        val exactTabsMatched = tabSet.count { tab -> cleanedLines.any { it == tab } }
        if (exactTabsMatched >= 3) return "命中App主界面底栏"

        // 微信聊天列表典型特征：多条会话时间行（如 “上午11:57”、“上午11:53”、“上午11:22”）
        val timeLineCount = cleanedLines.count { CHAT_LIST_TIME_REGEX.matches(it) }
        if (timeLineCount >= 2) return "命中多会话时间列表(${timeLineCount}条)"

        // 微信支付公众号聊天记录页（含多笔历史“微信支付凭证”）
        if (fullText.contains("微信支付凭证") && (fullText.contains("支付管理") || fullText.contains("我的账单"))) {
            return "命中微信支付历史消息页"
        }

        return null
    }

    fun parseScreenWithDiagnostic(
        packageName: String,
        lines: List<String>,
        className: String? = null
    ): ParseDiagnostic {
        val channel = when (packageName) {
            PKG_WECHAT -> "wechat"
            PKG_ALIPAY -> "alipay"
            else -> return ParseDiagnostic(null, "非目标包名")
        }

        // 0. 绝对屏蔽主界面 / 聊天列表 / 聊天详情页 Activity（绝不在打开微信或切回消息列表时误报！）
        if (isBlockedHomeOrChatActivity(packageName, className)) {
            return ParseDiagnostic(null, "屏蔽非支付页Activity(${className?.substringAfterLast('.')})")
        }

        val cleanedLines = lines
            .flatMap { it.split('\n') }
            .map { it.trim() }
            .filter { it.isNotEmpty() }

        if (cleanedLines.size < 2) return ParseDiagnostic(null, "文本行过少(${cleanedLines.size})")
        val fullText = cleanedLines.joinToString("\n")

        // 1. 强特征拦截：聊天列表 / 消息列表 / 微信主界面（即使 className 丢失或走 OCR 也 100% 拦截！）
        val chatListReason = detectHomeOrChatListReason(packageName, cleanedLines, fullText)
        if (chatListReason != null) return ParseDiagnostic(null, chatListReason)

        // 2. 硬排除：输密码/确认页/付款码页/聊天输入框
        val hardHit = (HARD_EXCLUDE_MARKERS + extraHardExcludeMarkers).firstOrNull { fullText.contains(it) }
        if (hardHit != null) return ParseDiagnostic(null, "命中排除页特征($hardHit)")

        // 3. 查找强/转账/弱支付成功锚点（强锚点要求是简洁的状态标题行，防止命中长段聊天文字）
        val allStrong = STRONG_SUCCESS_ANCHORS + extraStrongSuccessAnchors
        val strongIdx = cleanedLines.indexOfFirst { line ->
            line.length <= 18 && allStrong.any { anchor -> line.contains(anchor) }
        }
        val transferIdx = if (strongIdx == -1 && channel == "wechat" && fullText.contains("完成")) {
            cleanedLines.indexOfFirst { WECHAT_TRANSFER_ANCHOR.matches(it) }
        } else {
            -1
        }
        val anchorIdx = when {
            strongIdx != -1 -> strongIdx
            transferIdx != -1 -> transferIdx
            else -> {
                val weakIdx = cleanedLines.indexOfFirst { line ->
                    line.length <= 16 && WEAK_SUCCESS_ANCHORS.any { anchor -> line.contains(anchor) }
                }
                val hasResultStructure = cleanedLines.any { it == "完成" } ||
                    fullText.contains("付款方式") ||
                    fullText.contains("支付方式") ||
                    fullText.contains("收款方")
                if (weakIdx != -1 && hasResultStructure) weakIdx else -1
            }
        }
        if (anchorIdx == -1) return ParseDiagnostic(null, "未出现支付成功锚点")

        // 4. 若命中弱锚点（非强成功），检查是否属于历史账单列表/资产页
        if (strongIdx == -1 && transferIdx == -1) {
            val softHit = SOFT_LIST_MARKERS.firstOrNull { fullText.contains(it) }
            if (softHit != null) return ParseDiagnostic(null, "疑似列表页($softHit)")
        }

        // 5. 提取核心支付金额（优先聚焦锚点上下 6 行内，免疫底部优惠券/红包广告金额）
        val amountCandidate = extractPrimaryAmount(cleanedLines, anchorIdx)
            ?: return ParseDiagnostic(null, "命中成功页(${cleanedLines[anchorIdx]})但未提取到金额")
        val (amountCents, amountLineIdx) = amountCandidate

        // 6. 提取商户名（若是微信转账“待XX收款”，直接提取收款人名）
        val merchant = if (transferIdx != -1) {
            cleanedLines[transferIdx].removePrefix("待").removeSuffix("收款").trim()
                .let { if (it.isNotBlank()) "转账给$it" else "微信转账" }
        } else {
            extractMerchant(cleanedLines, anchorIdx, amountLineIdx)
        }

        // 7. 提取付款方式、卡尾号及亲属卡/亲情卡识别
        val (paymentMethod, cardLast4) = extractPaymentMethod(channel, cleanedLines)
        val isFamilyCard = listOf("亲属卡", "亲情卡", "亲密付", "家人卡").any {
            fullText.contains(it) || paymentMethod.contains(it)
        }

        val summaryRaw = cleanedLines.take(18).joinToString(" | ").take(360)
        return ParseDiagnostic(
            payment = ParsedPayment(
                amountCents = amountCents,
                direction = "expense",
                channel = channel,
                paymentMethod = paymentMethod,
                cardLast4 = cardLast4,
                merchant = merchant,
                rawText = summaryRaw,
                owner = if (isFamilyCard) "custody" else "me"
            ),
            reason = "解析成功"
        )
    }

    /**
     * 解析微信/支付宝/银行 App 推送的系统通知栏消息。
     * 重要修复：微信通知必须来自官方「微信支付 / 微信收款助手 / 服务通知」或含明确亲属卡/微信支付字样，
     * 严禁好友聊天消息里出现“已支付¥16.00”触发误报！
     */
    fun parseNotification(packageName: String, title: String, content: String): ParsedPayment? {
        val cleanTitle = title.trim()
        // 清理微信折叠前缀如 "[2条] 微信支付: 已支付¥16.00"
        val cleanContent = content.trim().replace(Regex("^\\[\\d+条]\\s*"), "")
        val text = "$cleanTitle $cleanContent".trim()
        if (text.length < 5) return null

        BankSmsParser.detectBankByPackage(packageName)?.let { bankSpec ->
            val syntheticSender = bankSpec.hotlines.firstOrNull().orEmpty()
            return BankSmsParser.parse(syntheticSender, text)
        }

        val channel = when (packageName) {
            PKG_WECHAT -> "wechat"
            PKG_ALIPAY -> "alipay"
            else -> return null
        }

        val isFamilyCard = listOf("亲属卡", "亲情卡", "亲密付", "家人卡").any { text.contains(it) }
        val isRefundNotice = listOf(
            "退款通知", "退款到账", "退款成功", "退款已到账", "已退回", "原路退回",
            "退回零钱", "退回余额", "退回银行卡", "售后退款", "退货退款"
        ).any { text.contains(it) }

        if (channel == "wechat") {
            val isOfficialWechatPay = cleanTitle == "微信支付" ||
                cleanTitle == "微信收款助手" ||
                cleanTitle == "服务通知" ||
                cleanContent.startsWith("微信支付:") ||
                cleanContent.startsWith("微信支付：") ||
                isFamilyCard ||
                isRefundNotice
            if (!isOfficialWechatPay) return null
        }

        val isPaymentNotice = isFamilyCard || isRefundNotice || listOf(
            "微信支付", "支付成功", "扣款成功", "付款成功", "已支付", "自动扣款", "免密支付",
            "动账通知", "交易提醒", "花呗", "余额宝", "一笔",
            "付款", "支出", "消费", "已扣除", "收款到账", "成功支付"
        ).any { text.contains(it) }
        if (!isPaymentNotice) return null

        if (listOf("验证码", "优惠券", "立减金", "红包待领取", "账单已生成", "还款提醒", "登录", "收益", "蚂蚁森林", "芭芭农场", "庄园").any { text.contains(it) }) {
            return null
        }

        val noBal = text.replace(Regex("余额[：:为]?\\s*[¥￥]?\\s*[0-9,]+(?:\\.\\d{1,2})?\\s*元?"), "")
        val amountStr = INLINE_YUAN.find(noBal)?.groupValues?.get(1)
            ?: SUFFIX_YUAN.find(noBal)?.groupValues?.get(1)
            ?: Regex("(?:支出|扣款|付款|消费|支付|到账|收款|扣除|退款|退回)\\s*([0-9,]+(?:\\.\\d{1,2})?)\\s*元?").find(noBal)?.groupValues?.get(1)
            ?: return null

        val amountCents = BankSmsParser.parseYuanToCents(amountStr) ?: return null
        val direction = if (isRefundNotice || text.contains("退款") || text.contains("退回") || text.contains("收款") || text.contains("到账") || text.contains("收入")) "income" else "expense"

        val extractedMerchant = (Regex("(?:向|在|来自|退款商户[:：]?|收款方[:：]?|商户[:：]?)\\s*([^，。,\\s支付扣款付款已退]{2,24})").find(noBal)?.groupValues?.get(1)
            ?.trim()
            ?.removeSuffix("的")
            ?.removeSuffix("订单")
            ?.removeSuffix("售后")
            ?.trim()
            ?.takeIf { it.length >= 2 }
            ?: listOf("淘宝", "天猫", "京东", "拼多多", "美团", "抖音", "饿了么", "携程", "12306", "滴滴").firstOrNull { noBal.contains(it) }
            ?: if (text.contains("乘车") || text.contains("地铁") || text.contains("公交")) "公共交通"
            else if (isFamilyCard) "亲属卡消费" else "")

        val merchant = when {
            isRefundNotice && extractedMerchant.isNotBlank() && !extractedMerchant.contains("退款") -> "${extractedMerchant}退款"
            isRefundNotice && extractedMerchant.isBlank() -> if (channel == "wechat") "微信退款" else "支付宝退款"
            else -> extractedMerchant
        }

        val defaultPm = when {
            isRefundNotice && isFamilyCard && channel == "wechat" -> "微信 · 亲属卡退款"
            isRefundNotice && isFamilyCard && channel == "alipay" -> "支付宝 · 亲情卡退款"
            isRefundNotice && channel == "wechat" -> "微信退款(通知)"
            isRefundNotice && channel == "alipay" -> "支付宝退款(通知)"
            isFamilyCard && channel == "wechat" -> "微信 · 亲属卡"
            isFamilyCard && channel == "alipay" -> "支付宝 · 亲情卡"
            channel == "wechat" -> "微信支付(通知)"
            else -> "支付宝(通知)"
        }
        return ParsedPayment(
            amountCents = amountCents,
            direction = direction,
            channel = channel,
            paymentMethod = defaultPm,
            merchant = merchant.trim(),
            rawText = text.take(260),
            owner = if (isFamilyCard) "custody" else "me"
        )
    }

    /**
     * 判断当前界面是否疑似真实支付结果页但节点树缺少文本/金额 -> 触发 Android 11+ 无障碍静默截屏 + ML Kit 离线 OCR！
     * 重要升级：
     * 1) 绝对禁止在微信 LauncherUI/ChattingUI 或消息列表页触发 OCR；
     * 2) 全面补齐微信 8.0+ 真实支付结果页 Activity（WalletOrderInfoNewUI / UIPageFragmentActivity Kinda / RemittanceResultNewUI）。
     */
    fun looksLikePaymentPageMissingAmount(packageName: String, lines: List<String>, className: String?): Boolean {
        if (isBlockedHomeOrChatActivity(packageName, className)) return false

        val cleanedLines = lines
            .flatMap { it.split('\n') }
            .map { it.trim() }
            .filter { it.isNotEmpty() }
        val fullText = cleanedLines.joinToString("\n")

        if (detectHomeOrChatListReason(packageName, cleanedLines, fullText) != null) return false
        if (HARD_EXCLUDE_MARKERS.any { fullText.contains(it) }) return false

        val hasStrongSuccess = cleanedLines.any { line ->
            line.length <= 18 && STRONG_SUCCESS_ANCHORS.any { line.contains(it) }
        }
        if (hasStrongSuccess) return true

        val cls = (className ?: "").lowercase()
        val isKnownPayResultClass = cls.contains("walletorderinfo") ||
            cls.contains("walletpaidorder") ||
            cls.contains("payresult") ||
            cls.contains("paydone") ||
            cls.contains("remittanceresult") ||
            cls.contains("cashier") ||
            cls.contains("mspcontainer") ||
            cls.contains("mspweb") ||
            cls.contains("msp.") ||
            cls.contains("pay.") ||
            cls.contains("trade")

        if (isKnownPayResultClass) return true

        // 微信 8.0+ 新版 Kinda 支付成功页（UIPageFragmentActivity）或小程序支付结果弹层（AppBrandUI）：
        // 往往在节点树里只暴露极少控件（如仅“完成”或自定义绘制的空节点），此时必须触发静默离线 OCR！
        if (packageName == PKG_WECHAT) {
            val isKindaOrMiniPay = cls.contains("uipagefragmentactivity") ||
                cls.contains("walletpayui") ||
                cls.contains("remittance")
            val hasFinishOrTransfer = cleanedLines.any {
                it == "完成" || it.contains("支付") || it.contains("付款") || WECHAT_TRANSFER_ANCHOR.matches(it)
            }
            if (isKindaOrMiniPay && (cleanedLines.size <= 8 || hasFinishOrTransfer)) return true
        }

        // 支付宝 WebView / 小程序 / 浮层页面
        if (packageName == PKG_ALIPAY) {
            val isWebOrDialog = cls.contains("h5activity") || cls.contains("nebula") || cls.contains("dialog") || cls.contains("translucent")
            val hasFinishHint = cleanedLines.any { it == "完成" || it.contains("付款") || it.contains("支付") || it.contains("收款方") }
            if (isWebOrDialog && (cleanedLines.size <= 6 || hasFinishHint)) return true
            if (cleanedLines.size <= 4 && hasFinishHint) return true
        }
        return false
    }

    private fun extractPrimaryAmount(lines: List<String>, anchorIdx: Int): Pair<Long, Int>? {
        val candidates = mutableListOf<Triple<Long, Int, Int>>() // (cents, lineIdx, priorityScore)

        lines.forEachIndexed { idx, line ->
            if (NON_PAYMENT_AMOUNT_HINTS.any { line.contains(it) }) return@forEachIndexed
            if (Regex("\\d{4}[-/]\\d{1,2}[-/]\\d{1,2}").containsMatchIn(line)) return@forEachIndexed
            if (Regex("\\d{7,}").containsMatchIn(line)) return@forEachIndexed

            val signedDist = idx - anchorIdx
            val absDist = kotlin.math.abs(signedDist)
            val posBonus = when {
                signedDist in 0..4 -> 70 - signedDist * 6
                absDist <= 6 -> 45
                absDist <= 10 -> 15
                else -> -25
            }

            if ((line == "¥" || line == "￥") && idx + 1 < lines.size) {
                val nextLine = lines[idx + 1]
                val nextMatch = Regex("^([0-9,]+(?:\\.\\d{1,2})?)$").find(nextLine)
                if (nextMatch != null) {
                    val cents = parseCents(nextMatch.groupValues[1])
                    if (cents != null) {
                        candidates.add(Triple(cents, idx + 1, 110 + posBonus))
                        return@forEachIndexed
                    }
                }
            }

            val inlineMatch = INLINE_YUAN.find(line)
            if (inlineMatch != null) {
                val cents = parseCents(inlineMatch.groupValues[1])
                if (cents != null) {
                    val cleanBonus = if (line.length <= 16) 100 else 65
                    candidates.add(Triple(cents, idx, cleanBonus + posBonus))
                    return@forEachIndexed
                }
            }

            val decMatch = STRICT_DECIMAL_LINE.find(line)
            if (decMatch != null) {
                val cents = parseCents(decMatch.groupValues[1])
                if (cents != null) {
                    candidates.add(Triple(cents, idx, 88 + posBonus))
                    return@forEachIndexed
                }
            }

            val intMatch = STRICT_YUAN_INT_LINE.find(line)
            if (intMatch != null) {
                val rawNum = intMatch.groupValues[1].ifEmpty { intMatch.groupValues[2] }
                val cents = parseCents(rawNum)
                if (cents != null) {
                    candidates.add(Triple(cents, idx, 80 + posBonus))
                }
            }
        }

        val best = candidates.maxByOrNull { it.third } ?: return null
        return best.first to best.second
    }

    private fun extractMerchant(lines: List<String>, anchorIdx: Int, amountIdx: Int): String {
        for (i in lines.indices) {
            val line = lines[i]
            val inlineTag = Regex("^(?:收款方|商户名称|商户全称|付款给|收款商户|收款人|商品)[:：\\s]+(.+)$").find(line)
            if (inlineTag != null) {
                val v = inlineTag.groupValues[1].trim()
                if (isGoodMerchantCandidate(v)) return v.take(48)
            }
            if (line in setOf("收款方", "商户名称", "商户全称", "商品", "收款商户", "收款人") && i + 1 < lines.size) {
                val next = lines[i + 1].trim()
                if (isGoodMerchantCandidate(next)) return next.take(48)
            }
        }

        val searchIndices = buildList {
            if (anchorIdx + 1 < amountIdx) {
                for (i in (anchorIdx + 1) until amountIdx) add(i)
            }
            if (amountIdx - 1 >= 0) add(amountIdx - 1)
            if (amountIdx + 1 < lines.size) add(amountIdx + 1)
            if (anchorIdx + 1 < lines.size) add(anchorIdx + 1)
            if (anchorIdx + 2 < lines.size) add(anchorIdx + 2)
        }.distinct()

        for (i in searchIndices) {
            val candidate = lines[i].trim()
            if (isGoodMerchantCandidate(candidate)) return candidate.take(48)
        }
        return ""
    }

    private fun isGoodMerchantCandidate(text: String): Boolean {
        if (text.length !in 2..40) return false
        if (text in UI_NOISE_TEXTS) return false
        if (text.startsWith("¥") || text.startsWith("￥")) return false
        if (STRICT_DECIMAL_LINE.matches(text) || STRICT_YUAN_INT_LINE.matches(text)) return false
        if (CHAT_LIST_TIME_REGEX.matches(text)) return false
        if (Regex(".*\\d+\\s*(?:分钟|小时|天|周|个月)前.*").matches(text)) return false
        if (NON_PAYMENT_AMOUNT_HINTS.any { text.contains(it) }) return false
        if (Regex("^[0-9.:\\-/\\s]+$").matches(text)) return false
        if (listOf("零钱", "花呗", "余额宝", "储蓄卡", "信用卡", "银行", "免密", "活动", "抽奖", "领取", "账单").any { text.contains(it) }) {
            return false
        }
        return true
    }

    private fun extractPaymentMethod(channel: String, lines: List<String>): Pair<String, String> {
        val defaultPm = if (channel == "wechat") "微信支付" else "支付宝"
        val methodKeywords = listOf(
            "工商银行", "招商银行", "建设银行", "农业银行", "中国银行", "交通银行", "邮储银行", "中信银行",
            "零钱通", "零钱", "花呗", "余额宝", "亲属卡", "亲情卡", "亲密付", "先用后付", "信用卡", "储蓄卡"
        )

        for (i in lines.indices) {
            val line = lines[i]
            if ((line == "付款方式" || line == "支付方式") && i + 1 < lines.size) {
                val pm = lines[i + 1].trim().take(32)
                val last4 = CARD_LAST4_REGEX.find(pm)?.groupValues?.get(1) ?: ""
                return pm to last4
            }
            val inline = Regex("^(?:付款方式|支付方式)[:：\\s]+(.+)$").find(line)
            if (inline != null) {
                val pm = inline.groupValues[1].trim().take(32)
                val last4 = CARD_LAST4_REGEX.find(pm)?.groupValues?.get(1) ?: ""
                return pm to last4
            }
        }

        for (line in lines) {
            if (line.length <= 28 && methodKeywords.any { line.contains(it) }) {
                val last4 = CARD_LAST4_REGEX.find(line)?.groupValues?.get(1) ?: ""
                val prefix = if (channel == "wechat") "微信" else "支付宝"
                val pm = if (line.startsWith(prefix)) line else "$prefix · $line"
                return pm.take(36) to last4
            }
        }

        return defaultPm to ""
    }

    private fun parseCents(raw: String): Long? {
        val v = raw.replace(",", "").trim().toDoubleOrNull() ?: return null
        if (v <= 0.0 || v > 1_000_000.0) return null
        return (v * 100.0).roundToLong()
    }
}
