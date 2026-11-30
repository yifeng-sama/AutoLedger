package com.autoledger.parser

import java.util.Calendar
import java.util.Locale
import kotlin.math.roundToLong

data class ParsedSubscriptionInfo(
    val name: String,
    val expireDate: String, // YYYY-MM-DD
    val amountCents: Long,
    val priceFound: Boolean,
    val priceEstimated: Boolean,
    val priceSource: String,
    val billingCycle: String, // monthly | quarterly | yearly | once
    val autoRenew: Boolean,
    val renewModeHint: String, // auto | manual | unknown
    val category: String,
    val note: String,
    val rawPreview: String
)

/**
 * 会员续费截屏离线 OCR 兜底解析器（针对 7 类真实界面强化：2位年份、待生效叠加卡、优惠券防误抓、离线参考官价预估）
 */
object SubscriptionOcrParser {

    private data class ServicePriceEntry(
        val keywords: List<String>,
        val stdName: String,
        val category: String,
        val prices: Map<String, Long>,
        val desc: String
    )

    private val SERVICE_CATALOG = listOf(
        ServicePriceEntry(listOf("88vip", "淘宝88"), "淘宝88VIP", "购物", mapOf("yearly" to 8800L, "monthly" to 800L), "淘宝88VIP官方年费约¥88/年"),
        ServicePriceEntry(listOf("plus会员", "京东plus"), "京东PLUS会员", "购物", mapOf("yearly" to 9900L, "monthly" to 1000L), "京东PLUS年卡常规约¥99/年"),
        ServicePriceEntry(listOf("百度网盘", "10t大空间", "10万转存", "度小满", "一刻相册", "svip 5", "svip5"), "百度网盘SVIP", "数码", mapOf("yearly" to 18800L, "quarterly" to 5300L, "monthly" to 1900L), "百度网盘SVIP连续包年约¥188/年"),
        ServicePriceEntry(listOf("骑行卡", "时长卡"), "共享单车骑行卡", "交通", mapOf("monthly" to 1690L, "once" to 1690L, "quarterly" to 4500L), "共享单车30天畅骑卡约¥16.9/月"),
        ServicePriceEntry(listOf("apple music", "苹果音乐"), "Apple Music", "娱乐", mapOf("monthly" to 1200L, "yearly" to 12000L), "Apple Music国区个人版¥12/月"),
        ServicePriceEntry(listOf("哔哩哔哩", "bilibili", "大会员"), "B站大会员", "娱乐", mapOf("yearly" to 16800L, "quarterly" to 4500L, "monthly" to 1500L), "B站大会员连续包年约¥168/年"),
        ServicePriceEntry(listOf("爱奇艺"), "爱奇艺VIP", "娱乐", mapOf("monthly" to 2500L, "quarterly" to 6800L, "yearly" to 23800L), "爱奇艺黄金VIP包月约¥25/月"),
        ServicePriceEntry(listOf("腾讯视频"), "腾讯视频VIP", "娱乐", mapOf("monthly" to 2500L, "quarterly" to 6800L, "yearly" to 23800L), "腾讯视频VIP包月约¥25/月"),
        ServicePriceEntry(listOf("优酷"), "优酷VIP", "娱乐", mapOf("monthly" to 2500L, "quarterly" to 6800L, "yearly" to 22800L), "优酷VIP包月约¥25/月"),
        ServicePriceEntry(listOf("芒果tv", "芒果"), "芒果TV会员", "娱乐", mapOf("monthly" to 2200L, "quarterly" to 5800L, "yearly" to 21800L), "芒果TV包月约¥22/月"),
        ServicePriceEntry(listOf("qq音乐", "绿钻"), "QQ音乐绿钻", "娱乐", mapOf("monthly" to 1500L, "quarterly" to 4500L, "yearly" to 15800L), "QQ音乐绿钻包月约¥15/月"),
        ServicePriceEntry(listOf("网易云", "黑胶"), "网易云黑胶VIP", "娱乐", mapOf("monthly" to 1500L, "quarterly" to 4500L, "yearly" to 15800L), "网易云黑胶包月约¥15/月"),
        ServicePriceEntry(listOf("夸克"), "夸克网盘SVIP", "数码", mapOf("monthly" to 1980L, "quarterly" to 5500L, "yearly" to 19800L), "夸克网盘SVIP包月约¥19.8/月"),
        ServicePriceEntry(listOf("阿里云盘"), "阿里云盘会员", "数码", mapOf("monthly" to 2500L, "yearly" to 23800L), "阿里云盘包月约¥25/月"),
        ServicePriceEntry(listOf("icloud"), "iCloud+ 云存储", "数码", mapOf("monthly" to 2100L, "yearly" to 25200L), "iCloud+ 200GB国区¥21/月"),
        ServicePriceEntry(listOf("wps"), "WPS超级会员", "学习", mapOf("monthly" to 1500L, "yearly" to 14800L), "WPS超级会员包年约¥148/年"),
        ServicePriceEntry(listOf("美团神会员", "美团会员"), "美团神会员", "餐饮", mapOf("monthly" to 1500L), "美团神会员月卡约¥15/月"),
        ServicePriceEntry(listOf("饿了么", "吃货卡"), "饿了么超级吃货卡", "餐饮", mapOf("monthly" to 1500L), "饿了么吃货卡约¥15/月"),
        ServicePriceEntry(listOf("知乎", "盐选"), "知乎盐选会员", "学习", mapOf("monthly" to 1900L, "yearly" to 19800L), "知乎盐选包月约¥19/月"),
        ServicePriceEntry(listOf("微信读书"), "微信读书付费会员", "学习", mapOf("monthly" to 1900L, "yearly" to 16800L), "微信读书包月约¥19/月"),
        ServicePriceEntry(listOf("chatgpt", "openai"), "ChatGPT Plus", "数码", mapOf("monthly" to 14500L), "ChatGPT Plus $20/月"),
        ServicePriceEntry(listOf("claude"), "Claude Pro", "数码", mapOf("monthly" to 14500L), "Claude Pro $20/月"),
        ServicePriceEntry(listOf("gemini", "google ai"), "Google AI Pro", "数码", mapOf("monthly" to 14500L), "Google AI Pro $19.99/月"),
        ServicePriceEntry(listOf("youtube"), "YouTube Premium", "娱乐", mapOf("monthly" to 3000L, "yearly" to 30000L), "YouTube Premium约¥30/月"),
        ServicePriceEntry(listOf("spotify"), "Spotify Premium", "娱乐", mapOf("monthly" to 2500L), "Spotify Premium约¥25/月"),
        ServicePriceEntry(listOf("迅雷"), "迅雷超级会员", "数码", mapOf("monthly" to 2500L, "yearly" to 24800L), "迅雷超级会员约¥25/月")
    )

    private val FULL_DATE_REGEX = Regex("(20\\d{2})\\s*[-./年]\\s*(\\d{1,2})\\s*[-./月]\\s*(\\d{1,2})\\s*日?")
    private val SHORT_YEAR_DATE_REGEX = Regex("(?<!\\d)(\\d{2})\\s*[-./年]\\s*(\\d{1,2})\\s*[-./月]\\s*(\\d{1,2})\\s*日?")
    private val MONTH_DAY_REGEX = Regex("(\\d{1,2})\\s*月\\s*(\\d{1,2})\\s*日")
    private val ZERO_DAYS_REGEX = Regex("(?<!\\d)0\\s*天")
    private val EXPIRY_HINTS = listOf("到期", "有效期", "有效至", "下次扣款", "下次扣费", "扣款日", "扣费日", "续费日", "续期", "截止", "至")
    private val NON_EXPIRY_HINTS = listOf("开通时间", "购买时间", "创建时间", "下单时间", "签约时间", "首次开通")
    private val AUTO_RENEW_PRICE_REGEX = Regex("每[年季月]按\\s*([0-9]+(?:\\.\\d{1,2})?)\\s*元\\s*自动续费")
    private val NOISE_PRICE_WORDS = listOf("已省", "省", "原价", "优惠", "立减", "券", "秒周边", "一键领", "联合会员", "打车", "大促")

    private val AMOUNT_REGEXES = listOf(
        Regex("[¥￥]\\s*([0-9,]+(?:\\.\\d{1,2})?)"),
        Regex("([0-9,]+(?:\\.\\d{1,2})?)\\s*元\\s*(?:/\\s*(?:月|季|年))?"),
        Regex("(?:扣款|扣费|续费|价格|金额)[：:\\s]*([0-9,]+(?:\\.\\d{1,2})?)")
    )

    fun lookupEstimatedPrice(name: String, billingCycle: String): Pair<Long, String> {
        val lower = name.lowercase()
        val cycle = if (billingCycle in listOf("monthly", "quarterly", "yearly", "once")) billingCycle else "monthly"
        for (entry in SERVICE_CATALOG) {
            if (entry.keywords.any { lower.contains(it) }) {
                val exact = entry.prices[cycle]
                if (exact != null) return exact to "本地官价预估 · ${entry.desc}"
                val yearly = entry.prices["yearly"]
                val monthly = entry.prices["monthly"]
                val derived = when {
                    yearly != null && cycle == "monthly" -> (yearly / 12L).coerceAtLeast(500L)
                    monthly != null && cycle == "yearly" -> monthly * 10L
                    monthly != null && cycle == "quarterly" -> monthly * 3L
                    else -> entry.prices.values.firstOrNull() ?: 0L
                }
                if (derived > 0L) return derived to "本地官价预估 · ${entry.desc}"
            }
        }
        return 0L to ""
    }

    fun parse(lines: List<String>, refYear: Int = Calendar.getInstance().get(Calendar.YEAR)): ParsedSubscriptionInfo {
        val cleaned = lines
            .flatMap { it.split('\n') }
            .map { it.trim() }
            .filter { it.isNotEmpty() }
        val fullText = cleaned.joinToString("\n")
        val lower = fullText.lowercase()

        // 1. 识别服务名称与分类（优先主界面特征，防底部广告误导）
        var detectedName = ""
        var detectedCat = "娱乐"
        if (fullText.contains("管理订阅") && fullText.contains("续期选项")) {
            detectedName = "Apple Music"
            detectedCat = "娱乐"
        } else {
            for (entry in SERVICE_CATALOG) {
                if (entry.keywords.any { lower.contains(it) }) {
                    detectedName = entry.stdName
                    detectedCat = entry.category
                    break
                }
            }
        }
        if (detectedName.isBlank()) {
            detectedName = cleaned.firstOrNull { line ->
                line.length in 2..20 &&
                    (line.contains("会员") || line.contains("VIP", ignoreCase = true) || line.contains("套餐") || line.contains("连续包"))
            }?.take(20) ?: "未知会员"
        }

        // 2. 识别到期日期（支持 2 位年份 + 排除已过期 + 叠加待生效时长卡）
        val (expireDate, stackedNote) = extractBestExpireDate(cleaned, fullText, refYear)

        // 3. 识别续费周期
        val cycle = when {
            listOf("包年", "每年", "年卡", "年度", "/年", "12个月", "88VIP", "PLUS").any { fullText.contains(it, ignoreCase = true) } -> "yearly"
            listOf("包季", "每季", "季卡", "季度", "/季", "3个月").any { fullText.contains(it) } -> "quarterly"
            listOf("包月", "每月", "月卡", "月度", "/月", "连续包月", "按月", "1 个月", "1个月", "30天").any { fullText.contains(it) } -> "monthly"
            else -> "monthly"
        }

        // 4. 识别续费金额（优先「每年按168元自动续费」，过滤优惠券/已省/广告）
        var amountCents = extractAmountCents(cleaned, fullText)
        val priceFound = amountCents > 0L
        var priceEstimated = false
        var priceSource = if (priceFound) "截屏直接识别" else ""
        if (!priceFound) {
            val (estCents, estSrc) = lookupEstimatedPrice(detectedName, cycle)
            if (estCents > 0L) {
                amountCents = estCents
                priceEstimated = true
                priceSource = estSrc
            }
        }

        // 5. 识别自动/手动续费提示
        val explicitlyClosed = listOf("已关闭自动续费", "未开通自动续费", "自动续费已关闭", "已取消自动续费", "不自动续费")
            .any { fullText.contains(it) }
        val explicitlyAuto = !explicitlyClosed &&
            listOf("取消订阅", "将于", "自动续费已开启", "连续包月", "连续包季", "连续包年", "下次扣款", "下次扣费", "自动扣款", "签约中")
                .any { fullText.contains(it) }
        val renewModeHint = when {
            explicitlyClosed || detectedName.contains("骑行卡") -> "manual"
            explicitlyAuto -> "auto"
            else -> "unknown"
        }

        return ParsedSubscriptionInfo(
            name = detectedName,
            expireDate = expireDate,
            amountCents = amountCents,
            priceFound = priceFound,
            priceEstimated = priceEstimated,
            priceSource = priceSource,
            billingCycle = cycle,
            autoRenew = renewModeHint == "auto",
            renewModeHint = renewModeHint,
            category = detectedCat,
            note = stackedNote,
            rawPreview = cleaned.take(10).joinToString(" | ").take(240)
        )
    }

    private fun extractBestExpireDate(lines: List<String>, fullText: String, refYear: Int): Pair<String, String> {
        val candidates = mutableListOf<Pair<String, Int>>() // (YYYY-MM-DD, score)

        lines.forEachIndexed { idx, line ->
            val neighbor = buildString {
                if (idx > 0) append(lines[idx - 1]).append(' ')
                append(line)
                if (idx + 1 < lines.size) append(' ').append(lines[idx + 1])
            }
            if (neighbor.contains("已过期") || ZERO_DAYS_REGEX.containsMatchIn(neighbor)) return@forEachIndexed

            val isNonExpiry = NON_EXPIRY_HINTS.any { line.contains(it) }
            val hasExpiryHint = EXPIRY_HINTS.any { neighbor.contains(it) }
            val baseScore = (if (hasExpiryHint) 100 else 30) - (if (isNonExpiry) 80 else 0)

            FULL_DATE_REGEX.findAll(line).forEach { m ->
                val y = m.groupValues[1].toIntOrNull() ?: return@forEach
                val mo = m.groupValues[2].toIntOrNull() ?: return@forEach
                val d = m.groupValues[3].toIntOrNull() ?: return@forEach
                if (mo in 1..12 && d in 1..31) {
                    val fmt = String.format(Locale.US, "%04d-%02d-%02d", y, mo, d)
                    val futureBonus = if (y >= refYear) 20 else -30
                    candidates.add(fmt to (baseScore + futureBonus))
                }
            }

            // 兼容 2 位年份（如京东 PLUS 的 "27.09.04到期"）
            SHORT_YEAR_DATE_REGEX.findAll(line).forEach { m ->
                val yy = m.groupValues[1].toIntOrNull() ?: return@forEach
                val mo = m.groupValues[2].toIntOrNull() ?: return@forEach
                val d = m.groupValues[3].toIntOrNull() ?: return@forEach
                if (yy in 25..40 && mo in 1..12 && d in 1..31) {
                    val y = 2000 + yy
                    val fmt = String.format(Locale.US, "%04d-%02d-%02d", y, mo, d)
                    candidates.add(fmt to (baseScore + 15))
                }
            }

            if (candidates.isEmpty()) {
                MONTH_DAY_REGEX.findAll(line).forEach { m ->
                    val mo = m.groupValues[1].toIntOrNull() ?: return@forEach
                    val d = m.groupValues[2].toIntOrNull() ?: return@forEach
                    if (mo in 1..12 && d in 1..31) {
                        val fmt = String.format(Locale.US, "%04d-%02d-%02d", refYear, mo, d)
                        candidates.add(fmt to (baseScore - 10))
                    }
                }
            }
        }

        var chosen = if (candidates.isNotEmpty()) {
            candidates.sortedWith(compareByDescending<Pair<String, Int>> { it.second }.thenByDescending { it.first })
                .first().first
        } else {
            val cal = Calendar.getInstance().apply { add(Calendar.DAY_OF_MONTH, 30) }
            String.format(
                Locale.US,
                "%04d-%02d-%02d",
                cal.get(Calendar.YEAR),
                cal.get(Calendar.MONTH) + 1,
                cal.get(Calendar.DAY_OF_MONTH)
            )
        }

        // 检查叠加待生效卡（如 骑行卡 待生效 + 30天）
        var note = ""
        if (fullText.contains("待生效") || fullText.contains("自动生效")) {
            var extraDays = 0
            for (i in lines.indices) {
                if (lines[i].contains("待生效") || lines[i].contains("自动生效")) {
                    val ctx = lines.subList((i - 2).coerceAtLeast(0), i + 1).joinToString(" ")
                    val dm = Regex("(\\d{1,3})\\s*天").find(ctx)
                    if (dm != null) {
                        extraDays = dm.groupValues[1].toIntOrNull() ?: 0
                        break
                    }
                }
            }
            if (extraDays in 1..366) {
                val parts = chosen.split("-")
                if (parts.size == 3) {
                    val cal = Calendar.getInstance().apply {
                        set(parts[0].toInt(), parts[1].toInt() - 1, parts[2].toInt())
                        add(Calendar.DAY_OF_MONTH, extraDays)
                    }
                    val finalDate = String.format(
                        Locale.US,
                        "%04d-%02d-%02d",
                        cal.get(Calendar.YEAR),
                        cal.get(Calendar.MONTH) + 1,
                        cal.get(Calendar.DAY_OF_MONTH)
                    )
                    note = "当前卡${chosen}到期 + 待生效${extraDays}天卡"
                    chosen = finalDate
                }
            }
        }

        return chosen to note
    }

    private fun extractAmountCents(lines: List<String>, fullText: String): Long {
        // 最优先：明确标示次年/下期续费价格（如「每年按168元自动续费」）
        AUTO_RENEW_PRICE_REGEX.find(fullText)?.let { m ->
            val yuan = m.groupValues[1].toDoubleOrNull()
            if (yuan != null && yuan in 0.5..5000.0) {
                return (yuan * 100.0).roundToLong()
            }
        }

        val scores = mutableListOf<Pair<Long, Int>>()
        for (line in lines) {
            if (NOISE_PRICE_WORDS.any { line.contains(it) }) continue
            val renewalHint = listOf("续费", "续期", "扣款", "扣费", "包月", "包年", "包季", "/月", "/年", "每月", "每年", "个人").any { line.contains(it) }
            if (!renewalHint) continue
            for (rx in AMOUNT_REGEXES) {
                val m = rx.find(line) ?: continue
                val yuan = m.groupValues[1].replace(",", "").toDoubleOrNull() ?: continue
                if (yuan in 0.5..5000.0) {
                    val cents = (yuan * 100.0).roundToLong()
                    scores.add(cents to 100)
                    break
                }
            }
        }
        return scores.maxByOrNull { it.second }?.first ?: 0L
    }
}
