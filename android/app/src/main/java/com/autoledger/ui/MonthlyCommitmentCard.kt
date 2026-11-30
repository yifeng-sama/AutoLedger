package com.autoledger.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.autoledger.data.CommitmentBreakdownItem
import com.autoledger.data.CreditBillItem
import com.autoledger.data.FriendLoanItem
import com.autoledger.data.MonthlyCommitmentItem
import com.autoledger.data.MonthlyCommitmentSummary
import com.autoledger.data.OverviewParser
import com.autoledger.data.PhonePlanItem
import com.autoledger.data.PlannedExpenseItem
import com.autoledger.data.RecurringRuleItem
import com.autoledger.data.SubscriptionItem

private fun itemTypeToKind(itemType: String): LedgerKind = when (itemType) {
    "credit_bill", "friend_loan" -> LedgerKind.Owed
    "phone_plan" -> LedgerKind.Prepaid
    "planned" -> LedgerKind.Planned
    else -> LedgerKind.Recurring
}

private fun formatCompactMonthBadge(ym: String, currentYm: String): String {
    val (ty, tm, _) = OverviewParser.parseYmInfo(ym)
    val (cy, _, _) = OverviewParser.parseYmInfo(currentYm)
    return if (ty == cy) "${tm}月" else "${ty % 100}年${tm}月"
}

private fun relativeMonthHint(ym: String, currentYm: String): String = when (ym) {
    currentYm -> "本月"
    OverviewParser.shiftYm(currentYm, 1) -> "下月"
    OverviewParser.shiftYm(currentYm, -1) -> "上月"
    else -> "${OverviewParser.parseYmInfo(ym).first}年"
}

/**
 * 离线兜底聚合器：当网络不可达时，根据已拉取到本地的 5 类清单估算所选月份应付总额。
 */
fun buildFallbackCommitmentSummary(
    ym: String,
    owner: String,
    creditBills: List<CreditBillItem>,
    friendLoans: List<FriendLoanItem> = emptyList(),
    phonePlans: List<PhonePlanItem>,
    subscriptions: List<SubscriptionItem>,
    recurringRules: List<RecurringRuleItem>,
    plannedExpenses: List<PlannedExpenseItem>
): MonthlyCommitmentSummary {
    val curYm = OverviewParser.currentYm()
    val (ty, tm, maxDay) = OverviewParser.parseYmInfo(ym)
    val items = mutableListOf<MonthlyCommitmentItem>()
    val totals = linkedMapOf(
        "credit_bill" to (0L to 0),
        "friend_loan" to (0L to 0),
        "phone_plan" to (0L to 0),
        "subscription" to (0L to 0),
        "recurring" to (0L to 0),
        "planned" to (0L to 0)
    )
    fun addItem(it: MonthlyCommitmentItem) {
        items.add(it)
        val prev = totals[it.itemType] ?: (0L to 0)
        totals[it.itemType] = (prev.first + it.amountCents) to (prev.second + 1)
    }

    if (ym >= curYm) {
        creditBills.filter { it.enabled && it.owner == owner }.forEach { b ->
            b.monthlyBills.filter { it.ym == ym && !it.paid && it.amountCents > 0L }.forEach { m ->
                addItem(
                    MonthlyCommitmentItem(
                        key = "credit_bill:${b.id}:${m.repayDate}",
                        itemType = "credit_bill",
                        typeLabel = "白条/月付",
                        refId = b.id,
                        name = "${b.name} (${tm}月账单)",
                        dueDate = m.repayDate,
                        dueLabel = m.repayDate.takeLast(5).ifBlank { "${tm}月" },
                        daysLeft = b.daysUntilRepay,
                        amountCents = m.amountCents,
                        category = b.category,
                        subtitle = m.note.ifBlank { if (b.autoRepay) "${b.repayAccount.ifBlank { "自动" }}扣款" else "每月${b.repayDay}日还款" },
                        isDueSoon = b.isDueSoon,
                        actionTarget = "credit_bill"
                    )
                )
            }
        }
        friendLoans.filter { it.enabled && !it.isPaid && it.owner == owner && it.dueYm == ym && it.amountCents > 0L }.forEach { loan ->
            addItem(
                MonthlyCommitmentItem(
                    key = "friend_loan:${loan.id}:${loan.dueDate.ifBlank { ym }}",
                    itemType = "friend_loan",
                    typeLabel = "朋友借账",
                    refId = loan.id,
                    name = "还 ${loan.friendName}" + if (loan.title.isNotBlank()) " · ${loan.title}" else "",
                    dueDate = loan.dueDate,
                    dueLabel = if (loan.dueDate.length == 10) loan.dueDate.takeLast(5) else "${tm}月内",
                    daysLeft = loan.daysUntilDue,
                    amountCents = loan.amountCents,
                    category = loan.category,
                    subtitle = loan.note.ifBlank { if (loan.dueDate.isNotBlank()) "预计 ${loan.dueDate.takeLast(5)} 归还" else "预计 ${tm} 月归还" },
                    isDueSoon = loan.isDueSoon,
                    actionTarget = "friend_loan"
                )
            )
        }
        phonePlans.filter { it.enabled && it.owner == owner && it.rechargeAmountCents > 0L }.forEach { p ->
            if (p.nextRechargeDate.startsWith(ym) || (ym == curYm && (p.isOverdue || p.isLowBalance))) {
                addItem(
                    MonthlyCommitmentItem(
                        key = "phone_plan:${p.id}:${p.nextRechargeDate}",
                        itemType = "phone_plan",
                        typeLabel = "电话费",
                        refId = p.id,
                        name = "话费充值 · ${p.name}",
                        dueDate = p.nextRechargeDate,
                        dueLabel = p.nextRechargeDate.takeLast(5).ifBlank { "${tm}月内" },
                        daysLeft = p.daysUntilRecharge,
                        amountCents = p.rechargeAmountCents,
                        category = p.category,
                        subtitle = "余额 ${formatMoneyYuan(p.balanceCents)} · 月租 ${formatMoneyYuan(p.monthlyFeeCents, whole = true)}",
                        isDueSoon = p.isDueSoon,
                        actionTarget = "phone_plan"
                    )
                )
            }
        }
        subscriptions.filter { it.enabled && it.owner == owner && it.planRenew && it.amountCents > 0L }.forEach { s ->
            if (s.expireDate.startsWith(ym)) {
                addItem(
                    MonthlyCommitmentItem(
                        key = "subscription:${s.id}:${s.expireDate}",
                        itemType = "subscription",
                        typeLabel = "会员订阅",
                        refId = s.id,
                        name = s.name,
                        dueDate = s.expireDate,
                        dueLabel = s.expireDate.takeLast(5),
                        daysLeft = s.daysLeft,
                        amountCents = s.amountCents,
                        category = s.category,
                        subtitle = if (s.renewMode == "auto") "自动续费" else "计划续费",
                        isDueSoon = s.isDueSoon,
                        actionTarget = "subscription"
                    )
                )
            }
        }
        recurringRules.filter {
            it.enabled && it.direction == "expense" && it.owner == owner && it.amountCents > 0L &&
                !(ym == curYm && it.lastRunYm == ym)
        }.forEach { r ->
            val d = r.dayOfMonth.coerceIn(1, maxDay)
            val dateStr = String.format(java.util.Locale.US, "%04d-%02d-%02d", ty, tm, d)
            addItem(
                MonthlyCommitmentItem(
                    key = "recurring:${r.id}:$ym",
                    itemType = "recurring",
                    typeLabel = "固定账单",
                    refId = r.id,
                    name = r.name,
                    dueDate = dateStr,
                    dueLabel = dateStr.takeLast(5),
                    daysLeft = 0,
                    amountCents = r.amountCents,
                    category = r.category,
                    subtitle = "每月${r.dayOfMonth}日 · ${r.paymentMethod.ifBlank { "固定账单" }}",
                    isDueSoon = false,
                    actionTarget = "recurring"
                )
            )
        }
    }
    plannedExpenses.filter { it.status == "pending" && it.owner == owner && it.targetYm == ym && it.amountCents > 0L }.forEach { pe ->
        addItem(
            MonthlyCommitmentItem(
                key = "planned:${pe.id}:$ym",
                itemType = "planned",
                typeLabel = "近期预付",
                refId = pe.id,
                name = pe.title,
                dueDate = pe.expectedDate,
                dueLabel = if (pe.expectedDate.length == 10) pe.expectedDate.takeLast(5) else "${tm}月内",
                daysLeft = 999,
                amountCents = pe.amountCents,
                category = pe.category,
                subtitle = pe.note.ifBlank { pe.groupShortLabel },
                isDueSoon = false,
                actionTarget = "planned"
            )
        )
    }

    val labels = mapOf(
        "credit_bill" to "白条/月付",
        "friend_loan" to "朋友借账",
        "phone_plan" to "电话费",
        "subscription" to "会员订阅",
        "recurring" to "固定账单",
        "planned" to "近期预付"
    )
    val sorted = items.sortedWith(compareBy<MonthlyCommitmentItem> { it.dueDate.ifBlank { "$ym-99" } }.thenByDescending { it.amountCents })
    val breakdown = totals.map { (k, v) ->
        CommitmentBreakdownItem(k, labels[k] ?: k, v.first, v.second)
    }
    return MonthlyCommitmentSummary(
        ym = ym,
        owner = owner,
        totalDueCents = sorted.sumOf { it.amountCents },
        itemCount = sorted.size,
        breakdown = breakdown,
        items = sorted
    )
}

/**
 * 会员与账单「全部」顶置月度全量应付汇总块：
 * - 单一 36sp 主角总金额（静音角分），无装饰条；
 * - 右上角内置月份切换器（< 11月 >），支持查看下个月/未来月份总应付金额；
 * - 形状图腾表达 5 类构成，默认收起，点击块内原地展开各项待付明细并支持直达操作。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun MonthlyCommitmentSummaryCard(
    ym: String,
    summary: MonthlyCommitmentSummary,
    isLoading: Boolean,
    onShiftMonth: (Int) -> Unit,
    onResetCurrentMonth: () -> Unit,
    onClickItem: (MonthlyCommitmentItem) -> Unit
) {
    val sem = LocalLedgerColors.current
    val currentYm = remember { OverviewParser.currentYm() }
    val (_, monthNum, _) = remember(ym) { OverviewParser.parseYmInfo(ym) }
    val relHint = remember(ym, currentYm) { relativeMonthHint(ym, currentYm) }
    var expanded by remember(ym) { mutableStateOf(false) }

    val nonZeroBreakdown = remember(summary.breakdown) {
        summary.breakdown.filter { it.amountCents > 0L }
    }

    PulseGroupedSurface {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(enabled = summary.itemCount > 0) { expanded = !expanded }
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.Top
            ) {
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = "${monthNum}月应付总计",
                            style = PulseType.meta,
                            color = sem.textMuted,
                            maxLines = 1,
                            softWrap = false
                        )
                        PulseStatusPill(text = relHint, tone = PulsePillTone.Neutral)
                        if (isLoading) {
                            Text("刷新中", style = PulseType.caption, color = sem.textMuted)
                        }
                    }

                    PulseAmountText(
                        cents = summary.totalDueCents,
                        style = PulseType.amountHero,
                        color = if (summary.totalDueCents > 0L) sem.textPrimary else sem.textMuted,
                        quietCents = true
                    )
                }

                // 右上角紧凑月份选择器：< 11月 >
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(10.dp))
                        .background(sem.subCardBg)
                        .padding(2.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(
                        onClick = { onShiftMonth(-1) },
                        modifier = Modifier.size(28.dp)
                    ) {
                        Icon(
                            LedgerIcons.ChevronLeft,
                            contentDescription = "上个月",
                            tint = sem.textSecondary,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                    Text(
                        text = formatCompactMonthBadge(ym, currentYm),
                        style = PulseType.tab,
                        color = sem.textPrimary,
                        maxLines = 1,
                        softWrap = false,
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .clickable(enabled = ym != currentYm) { onResetCurrentMonth() }
                            .padding(horizontal = 6.dp, vertical = 3.dp)
                    )
                    IconButton(
                        onClick = { onShiftMonth(1) },
                        modifier = Modifier.size(28.dp)
                    ) {
                        Icon(
                            LedgerIcons.ChevronRight,
                            contentDescription = "下个月",
                            tint = sem.textSecondary,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                }
            }

            if (nonZeroBreakdown.isNotEmpty()) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    nonZeroBreakdown.forEach { b ->
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp)
                        ) {
                            KindGlyph(kind = itemTypeToKind(b.type), color = sem.textSecondary, glyphSize = 10.dp)
                            Text(
                                text = b.label,
                                style = PulseType.label,
                                color = sem.textMuted,
                                maxLines = 1,
                                softWrap = false
                            )
                            Text(
                                text = formatMoneyYuan(b.amountCents),
                                style = PulseType.label,
                                fontWeight = FontWeight.SemiBold,
                                color = sem.textPrimary,
                                maxLines = 1,
                                softWrap = false
                            )
                        }
                    }
                }
            } else {
                Text(
                    text = "${monthNum}月暂无已排期的待付账单，可点右上角箭头查看下个月",
                    style = PulseType.meta,
                    color = sem.textMuted
                )
            }
        }

        if (summary.itemCount > 0) {
            HorizontalDivider(thickness = 0.75.dp, color = sem.divider)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 44.dp)
                    .clickable { expanded = !expanded }
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = if (expanded) {
                        "共 ${summary.itemCount} 项待付 · 收起各项明细"
                    } else {
                        "共 ${summary.itemCount} 项待付 · 点击展开各项明细"
                    },
                    style = PulseType.tab,
                    color = sem.accent
                )
                Icon(
                    imageVector = if (expanded) Icons.Default.KeyboardArrowUp else Icons.Default.KeyboardArrowDown,
                    contentDescription = null,
                    tint = sem.accent,
                    modifier = Modifier.size(18.dp)
                )
            }
        }

        if (expanded && summary.items.isNotEmpty()) {
            summary.items.forEach { item ->
                PulseInsetDivider(start = 40.dp)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 54.dp)
                        .background(sem.subCardBg.copy(alpha = 0.45f))
                        .clickable { onClickItem(item) }
                        .padding(horizontal = 16.dp, vertical = 9.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    KindGlyph(kind = itemTypeToKind(item.itemType), color = sem.textSecondary, glyphSize = 12.dp)
                    Spacer(Modifier.width(12.dp))
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Text(
                                text = item.name,
                                style = PulseType.rowTitle,
                                color = sem.textPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f, fill = false)
                            )
                            PulseStatusPill(text = item.typeLabel, tone = PulsePillTone.Neutral)
                        }
                        Text(
                            text = buildString {
                                if (item.dueLabel.isNotBlank()) append(item.dueLabel)
                                if (item.subtitle.isNotBlank()) {
                                    if (isNotEmpty()) append(" · ")
                                    append(item.subtitle)
                                }
                            },
                            style = PulseType.meta,
                            color = sem.textMuted,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Spacer(Modifier.width(8.dp))
                    PulseAmountText(cents = item.amountCents, style = PulseType.rowAmount, color = sem.textPrimary)
                }
            }
        }
    }
}
