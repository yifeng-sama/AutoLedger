package com.autoledger.parser

data class ParsedPickupCode(
    val code: String,
    val station: String,
    val carrier: String,
    val sender: String,
    val rawText: String
)

/**
 * 中文快递/驿站/快递柜取件码短信解析器：
 * - 覆盖菜鸟驿站、丰巢、兔喜生活、妈妈驿站、小兵驿站、近邻宝、速递易、京东、顺丰、四通一达、邮政 EMS、买菜自提点等；
 * - 支持一条短信包含多个取件码（如 "12-3-4567、12-3-4568"）；
 * - 严格隔离登录/支付验证码与银行动账短信，杜绝误把验证码或手机号当取件码。
 */
object PickupCodeParser {

    private val STRONG_ANCHOR_KEYWORDS = listOf(
        "取件码", "取货码", "提货码", "开箱码", "取件密码", "取货密码",
        "货架号", "货架码", "入柜码", "凭码取件", "取件凭码", "取件号"
    )

    private val COURIER_CONTEXT_KEYWORDS = listOf(
        "菜鸟", "丰巢", "兔喜", "妈妈驿站", "小兵驿站", "熊猫快收", "驿小哥", "多多驿站",
        "近邻宝", "速递易", "蜜蜂箱", "驿站", "快递柜", "智能柜", "服务站",
        "快递超市", "自提点", "自提柜", "代收点", "包裹", "快件", "快递",
        "顺丰", "京东", "中通", "圆通", "韵达", "申通", "极兔", "邮政", "EMS",
        "快递已到", "已存入", "已到站", "已到店", "已放至", "多多买菜", "美团优选"
    )

    private val PICKUP_VERBS = listOf(
        "取件", "领取", "取出", "提取", "取走", "自提", "取货", "开箱", "取尾号", "取包裹", "到店"
    )

    private val OTP_OR_BANK_EXCLUDE = listOf(
        "验证码", "动态码", "校验码", "动态密码", "登录密码", "支付密码",
        "切勿泄露", "泄露给他人", "银行卡", "余额", "扣款", "支出", "转账", "还款"
    )

    private val SIGNATURE_REGEX = Regex("""[【\[]([^】\]\r\n]{2,18})[】\]]""")

    // 锚点后连续提取一个或多个取件码（支持 "12-3-4567、12-3-4568" / "T2347" / "A21-1-1584" / "839201"）
    private val ANCHORED_LIST_REGEX = Regex(
        """(?:取件码|取货码|提货码|开箱码|取件密码|取货密码|货架号|货架码|入柜码|取件号)[为是:：\s【\[「]*([A-Za-z0-9\-]+(?:\s*[、,，/和及]\s*[A-Za-z0-9\-]+)*)"""
    )

    // "凭 308-4-5422 到多多驿站取..." / "请凭A21-1-1584到店...提取" / "凭[T2347]取走"
    private val PING_CODE_REGEX = Regex(
        """凭\s*(?:取件码|取货码|提货码|开箱码|码)?\s*[【\[「]?([A-Za-z0-9]{1,5}(?:-[A-Za-z0-9]{1,6}){1,3}|[A-Za-z]{1,2}\d{3,8}[A-Za-z]?|\d{4,8}[A-Za-z]?)[】\]」]?\s*(?:到店|到|前往|至|取件|取货|取走|提取|领取|取出|自提|开箱)"""
    )

    // 典型货架分段取件码（如 12-3-4567、308-4-5422、A21-1-1584）
    private val SHELF_CODE_REGEX = Regex(
        """(?<![A-Za-z0-9\-])([A-Za-z]{0,2}\d{1,4}-[A-Za-z0-9]{1,4}-[A-Za-z0-9]{1,6})(?![A-Za-z0-9\-])"""
    )

    private val SINGLE_TOKEN_REGEX = Regex("""^[A-Za-z0-9]{1,6}(?:-[A-Za-z0-9]{1,6}){0,3}$""")
    private val MOBILE_PHONE_REGEX = Regex("""^1[3-9]\d{9}$""")
    private val HOTLINE_REGEX = Regex("""^(?:400|800|95)\d{3,8}$""")
    private val DATE_LIKE_REGEX = Regex("""^20\d{2}-\d{1,2}-\d{1,2}$""")

    private val KNOWN_CARRIERS = listOf(
        "菜鸟驿站" to "菜鸟驿站",
        "菜鸟裹裹" to "菜鸟裹裹",
        "菜鸟" to "菜鸟驿站",
        "驿小哥" to "驿小哥",
        "多多驿站" to "多多驿站",
        "丰巢" to "丰巢",
        "兔喜生活" to "兔喜生活",
        "兔喜" to "兔喜生活",
        "妈妈驿站" to "妈妈驿站",
        "小兵驿站" to "小兵驿站",
        "熊猫快收" to "熊猫快收",
        "近邻宝" to "近邻宝",
        "速递易" to "速递易",
        "蜜蜂箱" to "蜜蜂箱",
        "京东快递服务站" to "京东快递服务站",
        "京东快递" to "京东快递",
        "京东" to "京东快递",
        "顺丰" to "顺丰",
        "中通" to "中通",
        "圆通" to "圆通",
        "韵达" to "韵达",
        "申通" to "申通",
        "极兔" to "极兔",
        "邮政" to "中国邮政",
        "EMS" to "EMS",
        "多多买菜" to "多多买菜",
        "美团优选" to "美团优选"
    )

    private val STATION_PATTERNS = listOf(
        Regex("""(?:取件|驿站|自提)?地址[：:]\s*([^，。；！？\r\n]{2,34})"""),
        Regex("""存放在\s*([^，。；！？\r\n]{2,34})"""),
        Regex("""到店\s*([^，。；！？\r\n]{2,34}?)?(?:提取|取件|领取|取出|取货|自提)"""),
        Regex("""(?:已到达|已到|已放至|已存入|送达至?)\s*([^，。；！？\r\n]{2,34})"""),
        Regex("""(?:前往|请到|请至|到)\s*([^，。；！？\r\n]{2,34}?(?:菜鸟驿站|驿站|快递柜|丰巢柜?|智能柜|快递超市|自提点|自提柜|代收点|服务站|便利店|菜鸟|网点|门店|店))""")
    )

    fun parse(sender: String, body: String): ParsedPickupCode? = parseAll(sender, body).firstOrNull()

    fun parseAll(sender: String, body: String): List<ParsedPickupCode> {
        val text = body.trim()
        if (text.length < 6) return emptyList()

        val hasStrongAnchor = STRONG_ANCHOR_KEYWORDS.any { text.contains(it) }
        val hasCourierContext = COURIER_CONTEXT_KEYWORDS.any { text.contains(it) }
        val hasPickupVerb = PICKUP_VERBS.any { text.contains(it) }

        if (!hasStrongAnchor) {
            if (!hasCourierContext || !hasPickupVerb) return emptyList()
            if (OTP_OR_BANK_EXCLUDE.any { text.contains(it) }) return emptyList()
        } else {
            // 即便包含锚点，若明显是登录验证码/银行提示（且没有明确“取件码/取货码/提货码/开箱码”）仍排除
            val hasExplicitPickupWord = text.contains("取件码") || text.contains("取货码") ||
                text.contains("提货码") || text.contains("开箱码") || text.contains("取件密码")
            if (!hasExplicitPickupWord && OTP_OR_BANK_EXCLUDE.any { text.contains(it) }) {
                return emptyList()
            }
        }

        val codes = LinkedHashSet<String>()

        // 1. 优先从强锚点后提取（支持多个取件码）
        for (m in ANCHORED_LIST_REGEX.findAll(text)) {
            val group = m.groupValues[1]
            val parts = group.split(Regex("""\s*[、,，/和及]\s*"""))
            for (part in parts) {
                val cleaned = cleanCodeCandidate(part)
                if (isValidPickupCode(cleaned, strictDigitMin = 2)) {
                    codes.add(cleaned)
                }
            }
        }

        // 2. 提取 "凭 XXX 取件"
        if (codes.isEmpty()) {
            for (m in PING_CODE_REGEX.findAll(text)) {
                val cleaned = cleanCodeCandidate(m.groupValues[1])
                if (isValidPickupCode(cleaned, strictDigitMin = 2)) {
                    codes.add(cleaned)
                }
            }
        }

        // 3. 在已确认的快递上下文中提取标准货架分段码（如 12-3-4567）
        if (codes.isEmpty() && (hasStrongAnchor || hasCourierContext)) {
            for (m in SHELF_CODE_REGEX.findAll(text)) {
                val cleaned = cleanCodeCandidate(m.groupValues[1])
                if (isValidPickupCode(cleaned, strictDigitMin = 3)) {
                    codes.add(cleaned)
                }
            }
        }

        if (codes.isEmpty()) return emptyList()

        val carrier = extractCarrier(text)
        val station = extractStation(text, carrier)

        return codes.take(5).map { code ->
            ParsedPickupCode(
                code = code,
                station = station,
                carrier = carrier,
                sender = sender.trim(),
                rawText = text.take(500)
            )
        }
    }

    private fun cleanCodeCandidate(raw: String): String =
        raw.trim().trim('【', '】', '[', ']', '「', '」', '(', ')', '（', '）', '.', '。', '，', ',')

    private fun isValidPickupCode(code: String, strictDigitMin: Int): Boolean {
        if (code.length !in 4..18) return false
        if (!SINGLE_TOKEN_REGEX.matches(code)) return false
        val digitCount = code.count { it.isDigit() }
        if (digitCount < strictDigitMin) return false
        if (MOBILE_PHONE_REGEX.matches(code)) return false
        if (HOTLINE_REGEX.matches(code)) return false
        if (DATE_LIKE_REGEX.matches(code)) return false
        if (code in setOf("2024", "2025", "2026", "2027", "2028", "2029", "2030")) return false
        // 不允许纯超长数字（超过 10 位通常是运单号/手机号）
        if (code.all { it.isDigit() } && code.length > 9) return false
        return true
    }

    private fun extractCarrier(text: String): String {
        val sig = SIGNATURE_REGEX.find(text)?.groupValues?.getOrNull(1)?.trim().orEmpty()
        for ((kw, label) in KNOWN_CARRIERS) {
            if (sig.contains(kw, ignoreCase = true)) return label
        }
        if (sig.isNotBlank() && sig.length <= 12) return sig
        for ((kw, label) in KNOWN_CARRIERS) {
            if (text.contains(kw, ignoreCase = true)) return label
        }
        return "快递驿站"
    }

    private fun extractStation(text: String, fallbackCarrier: String): String {
        val noSig = SIGNATURE_REGEX.replace(text, " ").trim()
        for (regex in STATION_PATTERNS) {
            val raw = regex.find(noSig)?.groupValues?.getOrNull(1)?.trim().orEmpty()
            if (raw.length < 2) continue
            val cleaned = raw
                .replace(Regex("""(?:请)?(?:凭.*)?(?:到店)?(?:提取|取走|取件|领取|取出|自提|取尾号.*|取您的.*|取包裹.*)$"""), "")
                .replace(Regex("""^(?:位于|在)"""), "")
                .trim(' ', '，', '。', '：', ':', '（', '(', '）', ')')
            if (
                cleaned.length >= 2 &&
                !cleaned.startsWith("取件码") &&
                !cleaned.startsWith("凭") &&
                !cleaned.startsWith("取走") &&
                !cleaned.startsWith("提取") &&
                !cleaned.startsWith("请")
            ) {
                return cleaned.take(30)
            }
        }
        return fallbackCarrier
    }
}
