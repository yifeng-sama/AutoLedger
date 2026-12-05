package com.autoledger.data

import java.util.Locale

object SyncState {
    const val AWAITING_CONFIRM = "AWAITING_CONFIRM" // 兼容旧版数据库迁移字段
    const val PENDING = "PENDING"
    const val SYNCED = "SYNCED"
    const val MERGED = "MERGED"
    const val PENDING_UPDATE = "PENDING_UPDATE"
    const val PENDING_DELETE = "PENDING_DELETE"
}

object ConfirmStatus {
    const val PENDING = "pending"
    const val CONFIRMED = "confirmed"
}

data class LocalTransaction(
    val localId: Long = 0L,
    val clientEventId: String,
    val serverId: Long? = null,
    val occurredAt: Long,
    val amountCents: Long,
    val direction: String = "expense", // expense | income | transfer
    val channel: String, // wechat | alipay | sms_icbc | sms_cmb | manual
    val paymentMethod: String,
    val cardLast4: String = "",
    val merchant: String = "",
    val category: String = "其他",
    val purpose: String = "",
    val purposeSource: String = "auto", // user | memory | ai | auto
    val deviceName: String = "",
    val rawText: String = "",
    val owner: String = "me", // me | custody
    val txKind: String = "normal", // normal | custody_deposit | custody_withdraw
    val reimburseStatus: String = "none", // none | pending | settled
    val reimburseAmountCents: Long = 0L,
    val reimburseNote: String = "",
    val confirmStatus: String = ConfirmStatus.CONFIRMED, // pending | confirmed
    val syncState: String = SyncState.PENDING,
    val isDeleted: Boolean = false,
    val updatedAt: Long = System.currentTimeMillis()
) {
    val amountYuan: Double
        get() = amountCents / 100.0

    fun formattedAmount(): String = String.format(Locale.US, "%.2f", amountYuan)
}

data class MerchantMemory(
    val merchantKey: String,
    val category: String,
    val purpose: String,
    val hitCount: Int,
    val updatedAt: Long
)
