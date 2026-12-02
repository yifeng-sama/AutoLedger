package com.autoledger.parser

import com.autoledger.data.ParsedScreenshotResult
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale
import kotlin.math.roundToLong

enum class SmartScreenshotScene(val key: String, val label: String) {
    PICKUP_SMS("pickup_sms", "快递取件码短信"),
    SINGLE_TX("single_tx", "单笔账单 / 动账短信"),
    LEDGER_BILLS("ledger_bills", "多笔账本明细"),
    SUBSCRIPTION("subscription", "会员订阅");

    companion object {
        fun fromKey(raw: String?): SmartScreenshotScene =
            entries.firstOrNull { it.key.equals(raw?.trim(), ignoreCase = true) } ?: SUBSCRIPTION
    }
}

data class SmartPickupDraft(
    val code: String,
    val station: String = "",
    val carrier: String = "",
    val rawText: String = ""
)

data class SmartTransactionDraft(
    val amountCents: Long,
    val direction: String = "expense", // expense | income
    val merchant: String = "",
    val category: String = "其他",
    val purpose: String = "",
    val paymentMethod: String = "",
    val channel: String = "manual",
    val occurredTime: String = "",
    val occurredAtMs: Long = 0L
)

data class SmartScreenshotResult(
    val scene: SmartScreenshotScene,
    val sceneLabel: String = scene.label,
    val confidence: Float = 0.85f,
    val reason: String = "",
    val recognizedBy: String = "local_rule",
    val billHintCount: Int = 0,
    val pickupCodes: List<SmartPickupDraft> = emptyList(),
    val transaction: SmartTransactionDraft? = null,
    val subscription: ParsedScreenshotResult? = null
)

/**
 * 截图自适应本地分类与兜底提取引擎：
 * 当收到用户分享的任意截图（且离线/未连 DeepSeek 或需要本地即时兜底）时，
 * 自动分辨 4 大场景：快递取件码短信 / 单笔支付或银行动账短信 / 多笔账本明细 / 会员订阅页。
 */
object SmartScreenshotClassifier {

    private val GENERIC_BANKS = listOf(
        "工商银行" to "sms_icbc",
        "工行" to "sms_icbc",
        "招商银行" to "sms_cmb",
        "招行" to "sms_cmb",
        "建设银行" to "manual",
        "建行" to "manual",
        "农业银行" to "manual",
        "农行" to "manual",
        "中国银行" to "manual",
        "中行" to "manual",
        "交通银行" to "manual",
        "交行" to "manual",
        "平安银行" to "manual",
        "中信银行" to "manual",
        "浦发银行" to "manual",
        "民生银行" to "manual",
        "光大银行" to "manual",
        "广发银行" to "manual",
        "兴业银行" to "manual",
        "邮储银行" to "manual",
        "邮政储蓄" to "manual",
        "信用卡" to "manual",
        "储蓄卡" to "manual"
    )

    private val LEDGER_LIST_HINTS = listOf(
        "账单明细", "月账单", "全部交易类型", "交易明细", "收支明细",
        "微信账单", "支付宝账单", "本月支出", "总支出", "总收入",
        "筛选", "记账", "账本", "收支统计"
    )

    private val SUB_HINTS = listOf(
        "到期", "有效期", "自动续费", "连续包月", "连续包年", "连续包季",
        "取消订阅", "管理订阅", "续期", "会员中心", "88vip", "plus会员",
        "svip", "大会员", "骑行卡", "apple music", "黑胶", "绿钻"
    )

    private val AMOUNT_LINE_REGEX = Regex(
        """(?<![A-Za-z0-9.])([+\-−]?)\s*(?:[¥￥]\s*)?(\d{1,6}(?:,\d{3})*\.\d{1,2}|(?<=[+\-−¥￥])\s*\d{1,6})(?:\s*元)?(?![A-Za-z0-9.%])"""
    )

    private val BALANCE_STRIP_REGEX = Regex(
        """(?:活期|可用|账户|当前)?余额(?:为)?\s*(?:人民币|RMB|CNY|[¥￥])?\s*[0-9,]+(?:\.\d{1,2})?\s*元?"""
    )

    private val ACTION_AMOUNT_REGEX = Regex(
        """(?:支出|消费|扣款|扣费|付款|代扣|转出|刷卡|实付|支付|收入|入账|退款|退回|转入|到账)(?:[（(][^）)]{1,28}[）)])?\s*(?:人民币|RMB|CNY|[¥￥])?\s*([0-9,]+(?:\.\d{1,2})?)\s*元?"""
    )

    private val CURRENCY_AMOUNT_REGEX = Regex(
        """(?:人民币|RMB|CNY|[¥￥])\s*([0-9,]+(?:\.\d{1,2})?)\s*元?"""
    )

    private val CARD_TAIL_REGEX = Regex("""(?:尾号(?:为)?|账户|卡号[*xX]*|一卡通)\s*(\d{4})""")
    private val FULL_DATETIME_REGEX = Regex("""(20\d{2})[-/.年](\d{1,2})[-/.月](\d{1,2})[日号]?\s+(\d{1,2}):(\d{2})""")
    private val MD_TIME_REGEX = Regex("""(?<!\d)(\d{1,2})[-/.月](\d{1,2})[日号]?\s*(\d{1,2}):(\d{2})""")

    fun parseOccurredTimeMs(raw: String, refYear: Int = Calendar.getInstance().get(Calendar.YEAR)): Long {
        val text = raw.trim()
        if (text.isBlank()) return 0L
        FULL_DATETIME_REGEX.find(text)?.let { m ->
            return buildTimeMs(
                m.groupValues[1].toInt(),
                m.groupValues[2].toInt(),
                m.groupValues[3].toInt(),
                m.groupValues[4].toInt(),
                m.groupValues[5].toInt()
            )
        }
        MD_TIME_REGEX.find(text)?.let { m ->
            val mo = m.groupValues[1].toInt()
            val d = m.groupValues[2].toInt()
            val hh = m.groupValues[3].toInt()
            val mm = m.groupValues[4].toInt()
            return buildTimeMs(refYear, mo, d, hh, mm)
        }
        return try {
            val fmt = SimpleDateFormat("yyyy-MM-dd", Locale.US)
            fmt.isLenient = false
            fmt.parse(text.take(10))?.time ?: 0L
        } catch (_: Exception) {
            0L
        }
    }

    private fun buildTimeMs(year: Int, month: Int, day: Int, hour: Int, minute: Int): Long {
        if (month !in 1..12 || day !in 1..31 || hour !in 0..23 || minute !in 0..59) return 0L
        return Calendar.getInstance().apply {
            set(Calendar.YEAR, year)
            set(Calendar.MONTH, month - 1)
            set(Calendar.DAY_OF_MONTH, day)
            set(Calendar.HOUR_OF_DAY, hour)
            set(Calendar.MINUTE, minute)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis
    }

    fun extractSingleTransaction(lines: List<String>): SmartTransactionDraft? {
        val cleaned = lines.flatMap { it.split('\n') }.map { it.trim() }.filter { it.isNotEmpty() }
        val full = cleaned.joinToString("\n")
        if (full.length < 4) return null

        // 1. 优先复用成熟的工行/招行解析器
        BankSmsParser.parse("", full)?.let { p ->
            val occMs = parseOccurredTimeMs(full)
            val (cat, autoPurpose, _) = LocalClassifier.classify(
                db = null,
                merchant = p.merchant,
                direction = p.direction,
                occurredAt = occMs.takeIf { it > 0L } ?: System.currentTimeMillis(),
                rawText = full
            )
            return SmartTransactionDraft(
                amountCents = p.amountCents,
                direction = p.direction,
                merchant = p.merchant,
                category = cat,
                purpose = autoPurpose.ifBlank { p.merchant },
                paymentMethod = p.paymentMethod,
                channel = p.channel,
                occurredAtMs = occMs
            )
        }

        // 2. 尝试复用微信/支付宝单笔支付成功页解析器
        val pkgHint = when {
            full.contains("微信支付") || full.contains("零钱") -> "com.tencent.mm"
            full.contains("支付宝") || full.contains("花呗") || full.contains("余额宝") -> "com.eg.android.AlipayGphone"
            else -> ""
        }
        if (pkgHint.isNotBlank()) {
            PaymentScreenParser.parseScreen(pkgHint, cleaned)?.let { p ->
                val occMs = parseOccurredTimeMs(full)
                val (cat, autoPurpose, _) = LocalClassifier.classify(
                    db = null,
                    merchant = p.merchant,
                    direction = p.direction,
                    occurredAt = occMs.takeIf { it > 0L } ?: System.currentTimeMillis(),
                    rawText = full
                )
                return SmartTransactionDraft(
                    amountCents = p.amountCents,
                    direction = p.direction,
                    merchant = p.merchant,
                    category = cat,
                    purpose = autoPurpose.ifBlank { p.merchant },
                    paymentMethod = p.paymentMethod,
                    channel = p.channel,
                    occurredAtMs = occMs
                )
            }
        }

        // 3. 通用银行动账短信 & 单笔消费详情解析（严格排除余额数字）
        val noBalance = BALANCE_STRIP_REGEX.replace(full, "")
        val amtStr = ACTION_AMOUNT_REGEX.find(noBalance)?.groupValues?.get(1)
            ?: CURRENCY_AMOUNT_REGEX.find(noBalance)?.groupValues?.get(1)
            ?: return null
        val yuan = amtStr.replace(",", "").toDoubleOrNull() ?: return null
        val cents = (yuan * 100.0).roundToLong()
        if (cents <= 0L || cents > 50_000_000L) return null

        val hasRefund = full.contains("退款") || full.contains("退回") || full.contains("冲正")
        val hasExp = listOf("支出", "消费", "扣款", "扣费", "付款", "刷卡", "支付成功", "代扣", "转出", "实付").any { full.contains(it) }
        val hasInc = listOf("收入", "入账", "收款", "转入", "工资", "代发", "到账", "返现", "退款", "退回").any { full.contains(it) }
        val direction = when {
            hasRefund -> "income"
            hasExp -> "expense"
            hasInc -> "income"
            else -> "expense"
        }

        var channel = "manual"
        var paymentMethod = ""
        for ((bk, ch) in GENERIC_BANKS) {
            if (full.contains(bk)) {
                paymentMethod = bk
                channel = ch
                break
            }
        }
        if (paymentMethod.isBlank()) {
            when {
                full.contains("微信") || full.contains("零钱") -> {
                    channel = "wechat"
                    paymentMethod = "微信支付"
                }
                full.contains("支付宝") || full.contains("花呗") -> {
                    channel = "alipay"
                    paymentMethod = "支付宝"
                }
            }
        }
        val tail = CARD_TAIL_REGEX.find(full)?.groupValues?.get(1).orEmpty()
        if (tail.isNotBlank() && paymentMethod.isNotBlank() && !paymentMethod.contains(tail)) {
            paymentMethod = "$paymentMethod($tail)"
        }

        val merchant = extractMerchantFromText(full).ifBlank {
            paymentMethod.ifBlank { if (direction == "income") "截图收入" else "截图记账" }
        }
        val occMs = parseOccurredTimeMs(full)
        val (cat, autoPurpose, _) = LocalClassifier.classify(
            db = null,
            merchant = merchant,
            direction = direction,
            occurredAt = occMs.takeIf { it > 0L } ?: System.currentTimeMillis(),
            rawText = full
        )

        return SmartTransactionDraft(
            amountCents = cents,
            direction = direction,
            merchant = merchant,
            category = cat,
            purpose = autoPurpose.ifBlank { merchant },
            paymentMethod = paymentMethod,
            channel = channel,
            occurredAtMs = occMs
        )
    }

    private fun extractMerchantFromText(full: String): String {
        val patterns = listOf(
            Regex("""在[【\[]([^】\]]{2,36})[】\]]"""),
            Regex("""(?:支出|消费|扣款|收入)[（(]([^）)]{2,36})[）)]"""),
            Regex("""(?:商户全称|商户|收款方|交易对象|商品说明|付款给)[：:\s]*([^\r\n]{2,36})""")
        )
        for (p in patterns) {
            val cand = p.find(full)?.groupValues?.get(1)?.trim().orEmpty()
            if (cand.isNotBlank() && !cand.contains("余额")) {
                return cand.take(36)
            }
        }
        return ""
    }

    fun classify(ocrLines: List<String>): SmartScreenshotResult {
        val cleaned = ocrLines.flatMap { it.split('\n') }.map { it.trim() }.filter { it.isNotEmpty() }
        val full = cleaned.joinToString("\n")
        val lower = full.lowercase()

        // 1. 强特征：快递取件码短信
        val pickups = PickupCodeParser.parseAll("", full)
        if (pickups.isNotEmpty()) {
            return SmartScreenshotResult(
                scene = SmartScreenshotScene.PICKUP_SMS,
                confidence = 0.94f,
                reason = "检测到 ${pickups.size} 个快递取件码",
                recognizedBy = "本地离线规则",
                pickupCodes = pickups.map {
                    SmartPickupDraft(
                        code = it.code,
                        station = it.station,
                        carrier = it.carrier,
                        rawText = it.rawText
                    )
                }
            )
        }

        // 2. 统计多笔账单 / 银行短信 / 单笔支付 / 会员特征
        val ledgerKwCount = LEDGER_LIST_HINTS.count { full.contains(it) }
        val amountLines = cleaned.count { ln ->
            val noisy = listOf("已省", "原价", "立减", "优惠券", "余额", "总支出", "总收入", "月支出", "月收入").any { ln.contains(it) }
            !noisy && AMOUNT_LINE_REGEX.containsMatchIn(ln)
        }
        val hasBankSms = GENERIC_BANKS.any { full.contains(it.first) } &&
            listOf("尾号", "余额", "快捷支付", "网上支付", "支出", "消费", "扣款", "入账", "转入", "转出").any { full.contains(it) }
        val hasSinglePay = listOf("支付成功", "付款成功", "账单详情", "交易单号", "商户单号", "当前状态").any { full.contains(it) }
        val subScore = SUB_HINTS.count { lower.contains(it) }

        // 3. 多笔账本/账单列表（微信账单、支付宝账单、第三方记账 App、多条短信列表）
        if ((ledgerKwCount >= 2 && amountLines >= 2) || (amountLines >= 3 && subScore <= 1)) {
            return SmartScreenshotResult(
                scene = SmartScreenshotScene.LEDGER_BILLS,
                confidence = 0.88f,
                reason = "检测到多笔账单明细（约 $amountLines 行金额记录）",
                recognizedBy = "本地离线规则",
                billHintCount = amountLines
            )
        }

        // 4. 单笔银行动账短信或单笔支付结果页
        if ((hasBankSms || hasSinglePay) && subScore <= 1) {
            extractSingleTransaction(cleaned)?.let { tx ->
                return SmartScreenshotResult(
                    scene = SmartScreenshotScene.SINGLE_TX,
                    confidence = 0.90f,
                    reason = "检测到银行动账短信或单笔支付截图",
                    recognizedBy = "本地离线规则",
                    billHintCount = 1,
                    transaction = tx
                )
            }
        }

        // 5. 会员订阅页
        if (subScore >= 1) {
            val sub = SubscriptionOcrParser.parse(cleaned)
            return SmartScreenshotResult(
                scene = SmartScreenshotScene.SUBSCRIPTION,
                confidence = 0.85f,
                reason = "检测到会员订阅页面特征（${sub.name}）",
                recognizedBy = "本地离线规则",
                subscription = ParsedScreenshotResult(
                    name = sub.name,
                    expireDate = sub.expireDate,
                    amountCents = sub.amountCents,
                    priceFound = sub.priceFound,
                    priceEstimated = sub.priceEstimated,
                    priceSource = sub.priceSource,
                    billingCycle = sub.billingCycle,
                    renewModeHint = sub.renewModeHint,
                    category = sub.category,
                    note = sub.note,
                    recognizedBy = "本地离线 OCR"
                )
            )
        }

        // 6. 宽松兜底
        if (amountLines >= 2) {
            return SmartScreenshotResult(
                scene = SmartScreenshotScene.LEDGER_BILLS,
                confidence = 0.65f,
                reason = "检测到多处金额，按账本列表处理",
                recognizedBy = "本地离线规则",
                billHintCount = amountLines
            )
        }
        extractSingleTransaction(cleaned)?.let { tx ->
            return SmartScreenshotResult(
                scene = SmartScreenshotScene.SINGLE_TX,
                confidence = 0.68f,
                reason = "检测到单笔交易金额，按单笔记账处理",
                recognizedBy = "本地离线规则",
                billHintCount = 1,
                transaction = tx
            )
        }

        val sub = SubscriptionOcrParser.parse(cleaned)
        return SmartScreenshotResult(
            scene = SmartScreenshotScene.SUBSCRIPTION,
            confidence = 0.50f,
            reason = "未命中明确账单或短信特征，默认按会员处理（可随时一键切换）",
            recognizedBy = "本地离线规则",
            subscription = ParsedScreenshotResult(
                name = sub.name,
                expireDate = sub.expireDate,
                amountCents = sub.amountCents,
                priceFound = sub.priceFound,
                priceEstimated = sub.priceEstimated,
                priceSource = sub.priceSource,
                billingCycle = sub.billingCycle,
                renewModeHint = sub.renewModeHint,
                category = sub.category,
                note = sub.note,
                recognizedBy = "本地离线 OCR"
            )
        )
    }
}
