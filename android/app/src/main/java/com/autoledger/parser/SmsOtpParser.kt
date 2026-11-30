package com.autoledger.parser

data class ParsedSmsOtp(
    val code: String,
    val appName: String,
    val sender: String,
    val body: String
)

/**
 * 精准本地验证码短信提取器：
 * - 仅捕获包含明确验证码/动态码关键词的短信，严格排除普通银行消费扣款通知、营销广告、订单号与尾号。
 */
object SmsOtpParser {

    private val OTP_KEYWORDS = listOf(
        "验证码", "校验码", "动态码", "动态密码", "动态口令", "确认码", "安全码", "登录码",
        "短信码", "随机码", "认证码", "一次性密码", "一次性", "口令码", "口令", "交易密码",
        "临时密码", "登录密码", "提取码",
        "verification code", "security code", "auth code", "login code", "passcode",
        "one-time", "verification", "verify", "otp", "pin", "code"
    )

    // 高置信度：验证码紧跟在关键词后（允许中间出现少量中文连接词或符号）
    private val DIRECT_AFTER_KEYWORD = Regex(
        """(?:验证码|校验码|动态码|动态密码|动态口令|确认码|安全码|登录码|短信码|随机码|认证码|临时密码|登录密码|口令|verification\s*code|security\s*code|auth\s*code|login\s*code|passcode|otp|pin|code)[^0-9A-Za-z]{0,14}([0-9]{4,8}|[A-Za-z0-9]{6})""",
        RegexOption.IGNORE_CASE
    )

    // 倒装格式：如 "482916是您的登录验证码" / "G-123456 is your Google verification code"
    private val DIRECT_BEFORE_KEYWORD = Regex(
        """(?:^|[^0-9A-Za-z])(?:G-)?([0-9]{4,8})(?=[^0-9]{0,16}(?:是您的|为您的|为本次|is\s+your|验证码|校验码|动态码|口令|verification|code))""",
        RegexOption.IGNORE_CASE
    )

    // 泛化兜底：独立 4~8 位纯数字（排除 11 位手机号、4 位年份 202x、金额小数、卡尾号）
    private val STANDALONE_DIGITS = Regex("""(?<![0-9.,¥￥:])([0-9]{4,8})(?![0-9.%元分])""")

    private val APP_SIGNATURE = Regex("""[【\[]([^【】\[\]\n]{1,20})[】\]]""")

    fun parse(sender: String, body: String, allowAllSms: Boolean = false): ParsedSmsOtp? {
        val cleanBody = body.replace("\r", " ").replace("\n", " ").trim()
        if (cleanBody.length < 2) return null
        val lower = cleanBody.lowercase()

        val hasKeyword = OTP_KEYWORDS.any { lower.contains(it) }
        if (!hasKeyword && !allowAllSms) return null

        // 优先尝试强规则提取
        val directAfter = DIRECT_AFTER_KEYWORD.find(cleanBody)?.groupValues?.getOrNull(1)
        val directBefore = DIRECT_BEFORE_KEYWORD.find(cleanBody)?.groupValues?.getOrNull(1)
        var code = directAfter ?: directBefore

        // 兜底提取独立 4~8 位数字，避开尾号/年份/客服热线
        if (code.isNullOrBlank()) {
            val masked = cleanBody
                .replace(Regex("""尾号\s*[0-9]{4}"""), " ")
                .replace(Regex("""[0-9]{4}[-/年][0-9]{1,2}[-/月]?[0-9]{0,2}"""), " ")
                .replace(Regex("""[0-9]{1,2}:[0-9]{2}"""), " ")
                .replace(Regex("""(?:400|800|955|106)[0-9-]{4,}"""), " ")
            code = STANDALONE_DIGITS.findAll(masked)
                .map { it.groupValues[1] }
                .firstOrNull { cand ->
                    !(cand.length == 4 && (cand.startsWith("202") || cand.startsWith("199")))
                }
        }

        if (code.isNullOrBlank() && !allowAllSms) return null

        val appName = APP_SIGNATURE.find(cleanBody)?.groupValues?.getOrNull(1)?.trim().orEmpty()
            .ifBlank { sender.trim().take(20) }
            .ifBlank { "未知来源" }

        return ParsedSmsOtp(
            code = code.orEmpty().trim(),
            appName = appName,
            sender = sender.trim().take(32),
            body = cleanBody.take(400)
        )
    }
}
