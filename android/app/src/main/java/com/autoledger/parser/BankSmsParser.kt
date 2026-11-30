package com.autoledger.parser

import kotlin.math.roundToLong

object BankSmsParser {

    private val IGNORE_KEYWORDS = listOf(
        "验证码", "校验码", "动态码", "确认码", "登录", "密码", "修改",
        "退订", "回TD", "回复TD", "拒收", "广告", "优惠券", "立减金",
        "免费领取", "邀请您", "账单已出", "本期账单", "最低还款", "还款日",
        "信用额度", "临时额度", "分期优惠", "温馨提示：您已开通", "密码错误", "余额不足", "交易失败"
    )

    private val EXPENSE_KEYWORDS = listOf(
        "支出", "消费", "扣款", "扣费", "付款", "快捷支付", "网上支付",
        "POS", "代扣", "扣划", "转出", "取现", "提现", "缴费", "刷卡", "预授权"
    )

    private val INCOME_KEYWORDS = listOf(
        "收入", "入账", "退款", "退回", "冲正", "转入", "工资", "代发", "存入", "到账", "返现"
    )

    private val CARD_REGEXES = listOf(
        Regex("尾号(?:为)?\\s*(\\d{4})"),
        Regex("账户\\s*(\\d{4})"),
        Regex("卡号\\s*[*xX]+(\\d{4})"),
        Regex("一卡通\\s*(\\d{4})")
    )

    // 匹配如：支出人民币38.50元 / 支出(支付宝-麦当劳)18.50元 / 扣款RMB 128.00元 / 消费56.80元
    private val AMOUNT_WITH_ACTION_REGEX = Regex(
        "(?:支出|消费|扣款|扣费|付款|代扣|扣划|转出|刷卡|收入|入账|退款|退回|转入|到账)" +
            "(?:[（(][^）)]{1,32}[）)])?" +
            "\\s*(?:人民币|RMB|CNY|¥|￥)?\\s*([0-9,]+(?:\\.\\d{1,2})?)\\s*元?"
    )

    private val CURRENCY_AMOUNT_REGEX = Regex("(?:人民币|RMB|CNY|¥|￥)\\s*([0-9,]+(?:\\.\\d{1,2})?)\\s*元?")

    fun parse(sender: String, body: String): ParsedPayment? {
        val text = body.trim()
        if (text.length < 10) return null

        // 1. 强过滤验证码、推销、账单提醒、失败提示
        if (IGNORE_KEYWORDS.any { text.contains(it, ignoreCase = true) }) {
            return null
        }

        // 2. 识别工行(95588) / 招行(95555)
        val cleanSender = sender.replace(Regex("[^0-9]"), "")
        val channel = when {
            cleanSender.contains("95588") || text.contains("工商银行") || text.contains("工行") -> "sms_icbc"
            cleanSender.contains("95555") || text.contains("招商银行") || text.contains("招行") -> "sms_cmb"
            else -> return null
        }

        // 3. 过滤内部还款（避免招行/工行信用卡还款重复记成支出）
        if (text.contains("还款") && !text.contains("退款")) {
            return null
        }

        // 4. 判定交易方向
        val hasExpense = EXPENSE_KEYWORDS.any { text.contains(it, ignoreCase = true) }
        val hasIncome = INCOME_KEYWORDS.any { text.contains(it, ignoreCase = true) }
        if (!hasExpense && !hasIncome) return null

        // 如果同时包含（极少见，比如“消费退款”），退款优先判为收入
        val direction = when {
            text.contains("退款") || text.contains("退回") || text.contains("冲正") -> "income"
            hasExpense -> "expense"
            else -> "income"
        }

        // 5. 提取交易金额（先剔除“余额xxx元”片段，避免误抓余额！）
        val textWithoutBalance = text.replace(
            Regex("(?:活期|可用|账户|当前)?余额(?:为)?\\s*(?:人民币|RMB|¥|￥)?\\s*[0-9,]+(?:\\.\\d{1,2})?\\s*元?"),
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
        val merchant = extractMerchant(text)
        val bankName = if (channel == "sms_icbc") "工商银行" else "招商银行"
        val paymentMethod = if (cardLast4.isNotBlank()) "$bankName($cardLast4)" else bankName

        return ParsedPayment(
            amountCents = amountCents,
            direction = direction,
            channel = channel,
            paymentMethod = paymentMethod,
            cardLast4 = cardLast4,
            merchant = merchant,
            rawText = text.take(260)
        )
    }

    private fun extractMerchant(text: String): String {
        // 招行常见：在【支付宝-瑞幸咖啡】快捷支付扣款 / 在[美团]消费
        val inBracket = Regex("在[【\\[]([^】\\]]{2,40})[】\\]]").find(text)?.groupValues?.get(1)
        if (!inBracket.isNullOrBlank()) return cleanBankMerchant(inBracket)

        // 工行常见：快捷支付支出(支付宝-麦当劳)18.50元 / 消费支出(滴滴出行)
        val inActionParen = Regex("(?:支出|收入|消费|扣款)[（(]([^）)]{2,40})[）)]").find(text)?.groupValues?.get(1)
        if (!inActionParen.isNullOrBlank()) return cleanBankMerchant(inActionParen)

        // 招行信用卡常见：消费人民币188.00元（美团点评）
        val afterYuanParen = Regex("元\\s*[（(]([^）)]{2,40})[）)]").find(text)?.groupValues?.get(1)
        if (!afterYuanParen.isNullOrBlank() && !afterYuanParen.contains("余额")) {
            return cleanBankMerchant(afterYuanParen)
        }

        // 常见机构关键词兜底
        val fallbackHints = listOf("支付宝", "财付通", "微信支付", "美团", "京东", "滴滴", "铁路", "ETC", "云闪付", "POS消费")
        for (hint in fallbackHints) {
            if (text.contains(hint, ignoreCase = true)) return hint
        }
        return if (text.contains("工行") || text.contains("工商银行")) "工行卡动账" else "招行卡动账"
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
