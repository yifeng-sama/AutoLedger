package com.autoledger.parser

data class ParsedPayment(
    val amountCents: Long,
    val direction: String = "expense", // expense | income | transfer
    val channel: String, // wechat | alipay | sms_icbc | sms_cmb
    val paymentMethod: String,
    val cardLast4: String = "",
    val merchant: String = "",
    val rawText: String = "",
    val owner: String = "me" // me | custody (自动识别微信亲属卡/支付宝亲情卡)
)
