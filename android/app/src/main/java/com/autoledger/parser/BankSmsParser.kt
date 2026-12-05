package com.autoledger.parser

import kotlin.math.roundToLong

object BankSmsParser {

    data class BankSpec(
        val channel: String,
        val fullName: String,
        val shortName: String,
        val hotlines: List<String>,
        val bodyKeywords: List<String>,
        val packageHints: List<String>
    )

    val SUPPORTED_BANKS: List<BankSpec> = listOf(
        BankSpec("sms_icbc", "工商银行", "工行", listOf("95588"), listOf("工商银行", "工行"), listOf("icbc")),
        BankSpec("sms_cmb", "招商银行", "招行", listOf("95555"), listOf("招商银行", "招行"), listOf("cmb", "cmbchina")),
        BankSpec("sms_ccb", "建设银行", "建行", listOf("95533"), listOf("建设银行", "建行"), listOf("ccb")),
        BankSpec("sms_abc", "农业银行", "农行", listOf("95599"), listOf("农业银行", "农行"), listOf("abchina", "android.bankabc")),
        BankSpec("sms_boc", "中国银行", "中行", listOf("95566"), listOf("中国银行", "中行"), listOf("chinamworld.bocmbci", "bocmbci")),
        BankSpec("sms_comm", "交通银行", "交行", listOf("95559"), listOf("交通银行", "交行"), listOf("bankcomm")),
        BankSpec("sms_psbc", "邮储银行", "邮储", listOf("95580"), listOf("邮储银行", "邮政储蓄", "邮储"), listOf("psbc")),
        BankSpec("sms_citic", "中信银行", "中信", listOf("95558"), listOf("中信银行", "中信信用卡"), listOf("ecitic")),
        BankSpec("sms_pingan", "平安银行", "平安", listOf("95511"), listOf("平安银行", "平安信用卡"), listOf("pingan.paces")),
        BankSpec("sms_spdb", "浦发银行", "浦发", listOf("95528"), listOf("浦发银行", "浦发信用卡"), listOf("spdb")),
        BankSpec("sms_cib", "兴业银行", "兴业", listOf("95561"), listOf("兴业银行", "兴业信用卡"), listOf("cib.cibmb")),
        BankSpec("sms_ceb", "光大银行", "光大", listOf("95595"), listOf("光大银行", "光大信用卡"), listOf("cebbank")),
        BankSpec("sms_cmbc", "民生银行", "民生", listOf("95568"), listOf("民生银行", "民生信用卡"), listOf("cmbc")),
        BankSpec("sms_gdb", "广发银行", "广发", listOf("95508"), listOf("广发银行", "广发信用卡"), listOf("cgbchina"))
    )

    private val BANK_BY_CHANNEL = SUPPORTED_BANKS.associateBy { it.channel }

    fun isSmsChannel(channel: String): Boolean = channel.startsWith("sms_")

    fun bankShortLabel(channel: String): String = BANK_BY_CHANNEL[channel]?.shortName ?: "银行卡"

    fun bankFullName(channel: String): String = BANK_BY_CHANNEL[channel]?.fullName ?: "银行卡"

    fun detectBankByPackage(packageName: String): BankSpec? {
        val lower = packageName.lowercase()
        return SUPPORTED_BANKS.firstOrNull { spec ->
            spec.packageHints.any { hint -> lower.contains(hint) }
        }
    }

    private fun detectBank(cleanSender: String, text: String): BankSpec? {
        SUPPORTED_BANKS.firstOrNull { spec ->
            spec.hotlines.any { code -> cleanSender.contains(code) }
        }?.let { return it }
        return SUPPORTED_BANKS.firstOrNull { spec ->
            spec.bodyKeywords.any { kw -> text.contains(kw) }
        }
    }

    private val IGNORE_KEYWORDS = listOf(
        "验证码", "校验码", "动态码", "确认码", "登录", "密码", "修改",
        "退订", "回TD", "回复TD", "拒收", "广告", "优惠券", "立减金",
        "免费领取", "邀请您", "账单已出", "本期账单", "最低还款", "还款日",
        "信用额度", "临时额度", "分期优惠", "温馨提示：您已开通", "密码错误", "余额不足", "交易失败"
    )

    private val EXPENSE_KEYWORDS = listOf(
        "支出", "消费", "扣款", "扣费", "付款", "快捷支付", "网上支付",
        "POS", "代扣", "扣划", "转出", "取现", "提现", "缴费", "刷卡", "预授权", "支取", "交易人民币-"
    )

    private val INCOME_KEYWORDS = listOf(
        "收入", "入账", "退款", "退回", "退货", "冲正", "转入", "工资", "代发", "存入", "到账", "返现"
    )

    private val REFUND_KEYWORDS = listOf("退款", "退回", "退货", "冲正", "原路退")

    private val CARD_REGEXES = listOf(
        Regex("尾号(?:为)?\\s*(\\d{4})"),
        Regex("账户\\s*(\\d{4})"),
        Regex("卡号\\s*[*xX]+(\\d{4})"),
        Regex("一卡通\\s*(\\d{4})"),
        Regex("(?:储蓄卡|借记卡|信用卡)[（(]?(?:尾号)?\\s*(\\d{4})[）)]?")
    )

    // 匹配如：支出人民币38.50元 / 支出(支付宝-麦当劳)18.50元 / 扣款RMB 128.00元 / 支取人民币50.00元 / 交易人民币-36.00
    private val AMOUNT_WITH_ACTION_REGEX = Regex(
        "(?:支出|消费|扣款|扣费|付款|代扣|扣划|转出|刷卡|支取|收入|入账|退款|退回|退货|转入|到账|金额)" +
            "(?:[（(][^）)]{1,32}[）)])?" +
            "\\s*(?:人民币|RMB|CNY|¥|￥)?\\s*[-+]?\\s*([0-9,]+(?:\\.\\d{1,2})?)\\s*元?"
    )

    private val CURRENCY_AMOUNT_REGEX = Regex("(?:人民币|RMB|CNY|¥|￥)\\s*[-+]?\\s*([0-9,]+(?:\\.\\d{1,2})?)\\s*元?")

    fun parse(sender: String, body: String): ParsedPayment? {
        val text = body.trim()
        if (text.length < 10) return null

        // 1. 强过滤验证码、推销、账单提醒、失败提示
        if (IGNORE_KEYWORDS.any { text.contains(it, ignoreCase = true) }) {
            return null
        }

        // 2. 识别 14 家主流银行（号码前缀优先，其次正文银行名）
        val cleanSender = sender.replace(Regex("[^0-9]"), "")
        val bank = detectBank(cleanSender, text) ?: return null

        // 3. 过滤内部还款（避免信用卡还款重复记成支出）
        if (text.contains("还款") && !REFUND_KEYWORDS.any { text.contains(it) }) {
            return null
        }

        // 4. 判定交易方向（农行等带“人民币-36.00”负号优先判为支出，退款/退回/冲正优先判为收入）
        val hasExpense = EXPENSE_KEYWORDS.any { text.contains(it, ignoreCase = true) }
        val hasIncome = INCOME_KEYWORDS.any { text.contains(it, ignoreCase = true) }
        val hasNegativeCurrency = Regex("(?:人民币|RMB|CNY|¥|￥)\\s*-\\s*\\d").containsMatchIn(text)
        if (!hasExpense && !hasIncome && !hasNegativeCurrency) return null

        val isRefund = REFUND_KEYWORDS.any { text.contains(it) }
        val direction = when {
            isRefund -> "income"
            hasExpense || hasNegativeCurrency -> "expense"
            else -> "income"
        }

        // 5. 提取交易金额（先剔除“余额xxx元”片段，避免误抓余额！）
        val textWithoutBalance = text.replace(
            Regex("(?:活期|可用|账户|当前|交易后)?余额(?:为)?\\s*(?:人民币|RMB|CNY|¥|￥)?\\s*[0-9,]+(?:\\.\\d{1,2})?\\s*元?"),
            ""
        )

        val amountStr = AMOUNT_WITH_ACTION_REGEX.find(textWithoutBalance)?.groupValues?.get(1)
            ?: CURRENCY_AMOUNT_REGEX.find(textWithoutBalance)?.groupValues?.get(1)
            ?: return null

        val amountCents = parseYuanToCents(amountStr) ?: return null
        if (amountCents <= 0L) return null

        // 6. 提取银行卡尾号
        val cardLast4 = CARD_REGEXES.firstNotNullOfOrNull { it.find(text)?.groupValues?.get(1) } ?: ""

        // 7. 提取商户/摘要
        val rawMerchant = extractMerchant(text, bank)
        val merchant = if (isRefund && !rawMerchant.contains("退款") && !rawMerchant.contains("退货")) {
            "${rawMerchant}退款".take(48)
        } else {
            rawMerchant
        }
        val paymentMethod = if (cardLast4.isNotBlank()) "${bank.fullName}($cardLast4)" else bank.fullName

        return ParsedPayment(
            amountCents = amountCents,
            direction = direction,
            channel = bank.channel,
            paymentMethod = paymentMethod,
            cardLast4 = cardLast4,
            merchant = merchant,
            rawText = text.take(260)
        )
    }

    private fun extractMerchant(text: String, bank: BankSpec): String {
        // 常见：在【支付宝-瑞幸咖啡】快捷支付扣款 / 在[美团]消费
        val inBracket = Regex("在[【\\[]([^】\\]]{2,40})[】\\]]").find(text)?.groupValues?.get(1)
        if (!inBracket.isNullOrBlank()) return cleanBankMerchant(inBracket)

        // 工行/建行常见：快捷支付支出(支付宝-麦当劳)18.50元 / 消费支出(滴滴出行) / 退款(淘宝)
        val inActionParen = Regex("(?:支出|收入|消费|扣款|退款|退回|交易)[（(]([^）)]{2,40})[）)]").find(text)?.groupValues?.get(1)
        if (!inActionParen.isNullOrBlank()) return cleanBankMerchant(inActionParen)

        // 信用卡常见：消费人民币188.00元（美团点评）
        val afterYuanParen = Regex("元\\s*[（(]([^）)]{2,40})[）)]").find(text)?.groupValues?.get(1)
        if (!afterYuanParen.isNullOrBlank() && !afterYuanParen.contains("余额")) {
            return cleanBankMerchant(afterYuanParen)
        }

        // 商户字段显式标注：商户: xxx / 交易商户：xxx
        val labeled = Regex("(?:交易)?商户[:：]\\s*([^，。,\\s]{2,32})").find(text)?.groupValues?.get(1)
        if (!labeled.isNullOrBlank()) return cleanBankMerchant(labeled)

        // 常见机构关键词兜底
        val fallbackHints = listOf("支付宝", "财付通", "微信支付", "美团", "京东", "拼多多", "淘宝", "抖音", "滴滴", "铁路", "ETC", "云闪付", "POS消费")
        for (hint in fallbackHints) {
            if (text.contains(hint, ignoreCase = true)) return hint
        }
        return "${bank.shortName}卡动账"
    }

    private fun cleanBankMerchant(raw: String): String {
        return raw.trim()
            .replace(Regex("^(支付宝|微信支付|财付通|云闪付|网联)[-—_:：\\s]+"), "")
            .trim()
            .take(48)
    }

    internal fun parseYuanToCents(raw: String): Long? {
        val normalized = raw.replace(",", "").trim()
        val value = normalized.toDoubleOrNull() ?: return null
        if (value <= 0.0 || value > 10_000_000.0) return null
        return (value * 100.0).roundToLong()
    }
}
