package com.autoledger.data

import java.util.Locale
import kotlin.math.roundToLong

data class AaSplitResult(
    val totalPeople: Int,
    val includeSelf: Boolean,
    val owedPeople: Int,
    val perPersonCents: Long,
    val totalOwedCents: Long,
    val selfCostCents: Long
)

object AaSplitCalculator {
    fun computeSplit(totalCents: Long, totalPeople: Int, includeSelf: Boolean): AaSplitResult {
        if (totalCents <= 0L || totalPeople <= 0 || (includeSelf && totalPeople < 2)) {
            return AaSplitResult(
                totalPeople = 0,
                includeSelf = includeSelf,
                owedPeople = 0,
                perPersonCents = 0L,
                totalOwedCents = 0L,
                selfCostCents = totalCents.coerceAtLeast(0L)
            )
        }
        val perPerson = ((totalCents + totalPeople / 2L) / totalPeople).coerceAtLeast(1L)
        val owedPeople = if (includeSelf) totalPeople - 1 else totalPeople
        val totalOwed = minOf(totalCents, perPerson * owedPeople)
        val selfCost = (totalCents - totalOwed).coerceAtLeast(0L)
        return AaSplitResult(
            totalPeople = totalPeople,
            includeSelf = includeSelf,
            owedPeople = owedPeople,
            perPersonCents = perPerson,
            totalOwedCents = totalOwed,
            selfCostCents = selfCost
        )
    }

    /** 计算本次核销 N 人对应的实收分额及是否全部结清 */
    fun computePartialSettleCents(
        totalOwedCents: Long,
        owedPeople: Int,
        perPersonCents: Long,
        alreadySettledPeople: Int,
        alreadySettledCents: Long,
        settlePeopleCount: Int
    ): Pair<Long, Boolean> {
        val target = totalOwedCents.coerceAtLeast(0L)
        val remainingPeople = (owedPeople - alreadySettledPeople).coerceAtLeast(0)
        val remainingCents = (target - alreadySettledCents).coerceAtLeast(0L)
        if (owedPeople <= 0 || remainingPeople <= 0 || settlePeopleCount >= remainingPeople) {
            return remainingCents to true
        }
        val stepPeople = settlePeopleCount.coerceIn(1, remainingPeople)
        val unit = if (perPersonCents > 0L) perPersonCents else ((target.toDouble() / owedPeople).roundToLong())
        val add = minOf(remainingCents, unit * stepPeople)
        return add to (stepPeople >= remainingPeople)
    }
}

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
    val aaTotalPeople: Int = 0,
    val aaIncludeSelf: Boolean = true,
    val aaSettledPeople: Int = 0,
    val aaSettledCents: Long = 0L,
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
