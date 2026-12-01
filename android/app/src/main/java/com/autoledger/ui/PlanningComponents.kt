package com.autoledger.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.autoledger.data.BudgetPlanData
import com.autoledger.data.OverviewParser
import com.autoledger.data.PlannedExpenseItem
import java.util.Calendar
import java.util.Locale
import kotlin.math.roundToLong

private val BUDGET_GROUP_CHOICES = listOf(
    "food" to "餐饮饮食",
    "transport" to "交通出行",
    "shopping" to "购物日用",
    "entertainment" to "娱乐数码",
    "living" to "居家学习",
    "other" to "医疗人情其他"
)

@Composable
fun BudgetPlanSection(
    budgetPlan: BudgetPlanData?,
    planYm: String,
    onSelectPlanYm: (String) -> Unit,
    onApplySuggestion: () -> Unit,
    onSavePlan: (List<Pair<String, Long>>) -> Unit
) {
    val sem = LocalLedgerColors.current
    val curYm = remember { OverviewParser.currentYm() }
    val nextYm = remember(curYm) { OverviewParser.shiftYm(curYm, 1) }
    var showEditDialog by remember { mutableStateOf(false) }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 104.dp),
        verticalArrangement = Arrangement.spacedBy(24.dp)
    ) {
        // 1. 地面主角数字 + 紧凑分段切换（本月 | 规划下月）
        item {
            val totalPlanned = budgetPlan?.totalPlannedCents ?: 0L
            val totalSug = budgetPlan?.totalSuggestedCents ?: 0L
            val isNext = planYm == nextYm
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "${planYm.substring(5).toIntOrNull() ?: planYm}月${if (totalPlanned > 0L) "已规划预算" else "建议总预算"}",
                        style = PulseType.label,
                        color = sem.textMuted
                    )
                    PulseAmountText(
                        cents = if (totalPlanned > 0L) totalPlanned else totalSug,
                        style = PulseType.amountLarge,
                        whole = true
                    )
                }
                PulseSegmentedToggle(
                    options = listOf("本月", "规划下月"),
                    selected = if (isNext) 1 else 0,
                    onSelect = { idx -> onSelectPlanYm(if (idx == 0) curYm else nextYm) }
                )
            }
        }

        // 2. 6 大类真表格（一次表头、右对齐等宽数字、底行汇总、计划列用主题色标识可编辑）
        val groups = budgetPlan?.groups.orEmpty()
        if (groups.isEmpty()) {
            item {
                PulseGroupedSurface {
                    Box(Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) {
                        Text("正在加载上月消费习惯分析...", style = PulseType.meta, color = sem.textMuted)
                    }
                }
            }
        } else {
            item {
                val isNext = planYm == nextYm
                val totalPrev = budgetPlan?.totalPrevSpentCents ?: 0L
                val totalSug = budgetPlan?.totalSuggestedCents ?: 0L
                val totalPlanned = budgetPlan?.totalPlannedCents ?: 0L
                val totalSpent = budgetPlan?.totalCurrentSpentCents ?: 0L
                val totalPre = budgetPlan?.totalPrechargeCents ?: 0L
                val totalProjected = budgetPlan?.totalProjectedCents ?: (totalSpent + totalPre)
                val (ymYear, ymMonth, daysInMonth) = remember(planYm) { OverviewParser.parseYmInfo(planYm) }
                val todayCal = remember { Calendar.getInstance() }
                val isCurrentMonth = todayCal.get(Calendar.YEAR) == ymYear && (todayCal.get(Calendar.MONTH) + 1) == ymMonth
                val paceFrac: Float? = if (isCurrentMonth) {
                    todayCal.get(Calendar.DAY_OF_MONTH).coerceIn(1, daysInMonth).toFloat() / daysInMonth.toFloat()
                } else {
                    null
                }

                PulseGroupedSurface {
                    // 表头仅出现一次
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(sem.subCardBg)
                            .padding(horizontal = 16.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("消费大类", style = PulseType.caption, color = sem.textMuted, modifier = Modifier.weight(1.3f))
                        Text("上月实花", style = PulseType.caption, color = sem.textMuted, textAlign = androidx.compose.ui.text.style.TextAlign.End, modifier = Modifier.weight(1f))
                        Text("习惯建议", style = PulseType.caption, color = sem.textMuted, textAlign = androidx.compose.ui.text.style.TextAlign.End, modifier = Modifier.weight(1f))
                        Text("预算计划", style = PulseType.caption, color = sem.accent, textAlign = androidx.compose.ui.text.style.TextAlign.End, modifier = Modifier.weight(1f))
                    }
                    groups.forEachIndexed { idx, g ->
                        if (idx > 0) HorizontalDivider(thickness = 0.75.dp, color = sem.divider)
                        val hasPlan = g.plannedBudgetCents > 0L
                        val targetCents = if (hasPlan) g.plannedBudgetCents else g.suggestedBudgetCents
                        val hasTarget = targetCents > 0L
                        val spentCents = g.currentSpentCents
                        val dueCents = g.prechargeCents
                        val usedCents = g.projectedCents
                        val spentFrac = when {
                            hasTarget -> spentCents.toFloat() / targetCents.toFloat()
                            spentCents > 0L -> 1f
                            else -> 0f
                        }
                        val dueFrac = when {
                            hasTarget -> dueCents.toFloat() / targetCents.toFloat()
                            spentCents == 0L && dueCents > 0L -> 1f
                            else -> 0f
                        }
                        val isOver = hasTarget && usedCents > targetCents
                        val isWarn = hasTarget && !isOver && usedCents * 10L >= targetCents * 9L
                        val pct = if (hasTarget) ((usedCents.toDouble() * 100.0) / targetCents.toDouble()).roundToLong() else 0L
                        val barTone = when {
                            isOver -> sem.dangerText
                            isWarn || (!hasTarget && usedCents > 0L) -> sem.warnText
                            else -> sem.accent
                        }
                        val dueDisplay = displayMoneyYuan(dueCents, whole = true)
                        val spentDisplay = displayMoneyYuan(spentCents, whole = true)
                        val leftCaption = if (isNext) {
                            if (dueCents > 0L) "已锁定待扣 $dueDisplay" else "下月暂未占用"
                        } else {
                            buildString {
                                append("已花 $spentDisplay")
                                if (dueCents > 0L) append(" · 待扣 $dueDisplay")
                            }
                        }
                        val rightCaption = when {
                            !hasTarget -> if (usedCents > 0L) "未设预算" else "暂未设定"
                            isOver -> "超支 ${displayMoneyYuan(usedCents - targetCents, whole = true)} (${pct}%)"
                            hasPlan -> "剩 ${displayMoneyYuan(targetCents - usedCents, whole = true)} · ${pct}%"
                            else -> "占建议 ${pct}%"
                        }

                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { showEditDialog = true }
                                .padding(horizontal = 16.dp, vertical = 12.dp),
                            verticalArrangement = Arrangement.spacedBy(7.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Row(
                                    modifier = Modifier.weight(1.3f),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(7.dp)
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .width(7.dp)
                                            .height(7.dp)
                                            .clip(RoundedCornerShape(2.dp))
                                            .background(groupKeyColor(g.groupKey, sem.isDark))
                                    )
                                    Text(
                                        text = g.shortLabel,
                                        style = PulseType.body,
                                        fontWeight = FontWeight.Medium,
                                        color = sem.textPrimary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                Text(
                                    text = displayMoneyYuan(g.prevSpentCents, whole = true),
                                    style = PulseType.body,
                                    color = sem.textMuted,
                                    textAlign = androidx.compose.ui.text.style.TextAlign.End,
                                    maxLines = 1,
                                    softWrap = false,
                                    modifier = Modifier.weight(1f)
                                )
                                Text(
                                    text = displayMoneyYuan(g.suggestedBudgetCents, whole = true),
                                    style = PulseType.body,
                                    color = sem.textSecondary,
                                    textAlign = androidx.compose.ui.text.style.TextAlign.End,
                                    maxLines = 1,
                                    softWrap = false,
                                    modifier = Modifier.weight(1f)
                                )
                                Text(
                                    text = if (g.plannedBudgetCents > 0L) displayMoneyYuan(g.plannedBudgetCents, whole = true) else "未设",
                                    style = PulseType.body,
                                    fontWeight = FontWeight.SemiBold,
                                    color = sem.accent,
                                    textAlign = androidx.compose.ui.text.style.TextAlign.End,
                                    maxLines = 1,
                                    softWrap = false,
                                    modifier = Modifier.weight(1f)
                                )
                            }

                            PulseBudgetMeter(
                                spent = spentFrac,
                                due = dueFrac,
                                pace = null,
                                tone = barTone
                            )

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = leftCaption,
                                    style = PulseType.caption,
                                    color = sem.textMuted,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = rightCaption,
                                    style = PulseType.caption,
                                    fontWeight = if (isOver || isWarn) FontWeight.SemiBold else FontWeight.Medium,
                                    color = when {
                                        isOver -> sem.dangerText
                                        isWarn -> sem.warnText
                                        else -> sem.textMuted
                                    },
                                    maxLines = 1,
                                    softWrap = false
                                )
                            }
                        }
                    }
                    HorizontalDivider(thickness = 1.dp, color = sem.divider)
                    val totalHasPlan = totalPlanned > 0L
                    val totalTarget = if (totalHasPlan) totalPlanned else totalSug
                    val totalHasTarget = totalTarget > 0L
                    val totalSpentFrac = if (totalHasTarget) totalSpent.toFloat() / totalTarget.toFloat() else 0f
                    val totalDueFrac = if (totalHasTarget) totalPre.toFloat() / totalTarget.toFloat() else 0f
                    val totalOver = totalHasTarget && totalProjected > totalTarget
                    val totalWarn = totalHasTarget && !totalOver && totalProjected * 10L >= totalTarget * 9L
                    val totalPct = if (totalHasTarget) ((totalProjected.toDouble() * 100.0) / totalTarget.toDouble()).roundToLong() else 0L
                    val totalTone = when {
                        totalOver -> sem.dangerText
                        totalWarn -> sem.warnText
                        else -> sem.accent
                    }
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(sem.raisedBg)
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text("合计", style = PulseType.tab, color = sem.textPrimary, modifier = Modifier.weight(1.3f))
                            Text(displayMoneyYuan(totalPrev, whole = true), style = PulseType.tab, color = sem.textMuted, textAlign = androidx.compose.ui.text.style.TextAlign.End, modifier = Modifier.weight(1f))
                            Text(displayMoneyYuan(totalSug, whole = true), style = PulseType.tab, color = sem.textSecondary, textAlign = androidx.compose.ui.text.style.TextAlign.End, modifier = Modifier.weight(1f))
                            Text(
                                text = if (totalPlanned > 0L) displayMoneyYuan(totalPlanned, whole = true) else "未设",
                                style = PulseType.tab,
                                color = sem.accent,
                                textAlign = androidx.compose.ui.text.style.TextAlign.End,
                                modifier = Modifier.weight(1f)
                            )
                        }
                        PulseBudgetMeter(
                            spent = totalSpentFrac,
                            due = totalDueFrac,
                            pace = paceFrac,
                            tone = totalTone
                        )
                        val totalSpentDisp = displayMoneyYuan(totalSpent, whole = true)
                        val totalPreDisp = displayMoneyYuan(totalPre, whole = true)
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = if (isNext) {
                                    if (totalPre > 0L) "下月已锁定待扣 $totalPreDisp" else "下月总预算暂未占用"
                                } else {
                                    buildString {
                                        append("总已花 $totalSpentDisp")
                                        if (totalPre > 0L) append(" · 待扣 $totalPreDisp")
                                    }
                                },
                                style = PulseType.caption,
                                color = sem.textMuted,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = when {
                                    !totalHasTarget -> "未设总预算"
                                    totalOver -> "总超支 ${displayMoneyYuan(totalProjected - totalTarget, whole = true)} (${totalPct}%)"
                                    totalHasPlan -> "总剩 ${displayMoneyYuan(totalTarget - totalProjected, whole = true)} · ${totalPct}%"
                                    else -> "占建议 ${totalPct}%"
                                },
                                style = PulseType.caption,
                                fontWeight = if (totalOver || totalWarn) FontWeight.SemiBold else FontWeight.Medium,
                                color = when {
                                    totalOver -> sem.dangerText
                                    totalWarn -> sem.warnText
                                    else -> sem.textSecondary
                                },
                                maxLines = 1,
                                softWrap = false
                            )
                        }
                    }
                }
            }

            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .weight(1.4f)
                            .height(40.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(sem.selectedBg)
                            .clickable(onClick = onApplySuggestion)
                            .padding(horizontal = 12.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text("一键采纳习惯建议", style = PulseType.button, color = sem.onAccentContainer, maxLines = 1, softWrap = false)
                    }
                    OutlinedButton(
                        onClick = { showEditDialog = true },
                        enabled = budgetPlan != null,
                        modifier = Modifier
                            .weight(0.75f)
                            .height(40.dp),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 0.dp),
                        shape = RoundedCornerShape(10.dp)
                    ) {
                        Text("微调", style = PulseType.button, maxLines = 1, softWrap = false)
                    }
                }
            }
        }
    }

    if (showEditDialog && budgetPlan != null) {
        BudgetPlanEditDialog(
            plan = budgetPlan,
            onDismiss = { showEditDialog = false },
            onSave = { items ->
                showEditDialog = false
                onSavePlan(items)
            }
        )
    }
}

@Composable
private fun BudgetPlanEditDialog(
    plan: BudgetPlanData,
    onDismiss: () -> Unit,
    onSave: (List<Pair<String, Long>>) -> Unit
) {
    val sem = LocalLedgerColors.current
    val inputs = remember(plan.ym, plan.owner) {
        mutableStateMapOf<String, String>().apply {
            plan.groups.forEach { g ->
                val v = if (g.plannedBudgetCents > 0L) g.plannedBudgetCents else g.suggestedBudgetCents
                put(g.groupKey, if (v > 0L) String.format(Locale.US, "%.0f", v / 100.0) else "")
            }
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("${plan.ym} 大类预算", fontSize = 16.sp, fontWeight = FontWeight.Bold, maxLines = 1, softWrap = false)
                TextButton(onClick = {
                    plan.groups.forEach { g ->
                        inputs[g.groupKey] = if (g.suggestedBudgetCents > 0L) {
                            String.format(Locale.US, "%.0f", g.suggestedBudgetCents / 100.0)
                        } else ""
                    }
                }) { Text("填入建议值", fontSize = 11.sp, maxLines = 1, softWrap = false) }
            }
        },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                plan.groups.forEach { g ->
                    OutlinedTextField(
                        value = inputs[g.groupKey].orEmpty(),
                        onValueChange = { inputs[g.groupKey] = it },
                        label = {
                            Text(
                                "${g.label}（建议 ¥${String.format(Locale.US, "%.0f", g.suggestedBudgetCents / 100.0)}）",
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
                Text(
                    "保存后将自动汇总为 ${plan.ym} 的月度总预算并同步所有设备。",
                    fontSize = 11.sp,
                    color = sem.textMuted
                )
            }
        },
        confirmButton = {
            Button(onClick = {
                val out = plan.groups.map { g ->
                    val yuan = inputs[g.groupKey]?.trim()?.toDoubleOrNull()?.coerceAtLeast(0.0) ?: 0.0
                    g.groupKey to (yuan * 100.0).roundToLong()
                }
                onSave(out)
            }) { Text("保存预算", maxLines = 1, softWrap = false) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消", maxLines = 1, softWrap = false) }
        }
    )
}

@Composable
fun PlannedExpensesSection(
    items: List<PlannedExpenseItem>,
    selectedYm: String,
    owner: String,
    onCreate: (title: String, amountCents: Long, groupKey: String, targetYm: String, autoRollover: Boolean, note: String) -> Unit,
    onUpdate: (id: Long, title: String, amountCents: Long, groupKey: String, targetYm: String, autoRollover: Boolean, note: String) -> Unit,
    onSettle: (id: Long, createTransaction: Boolean) -> Unit,
    onRolloverNext: (id: Long) -> Unit,
    onDelete: (id: Long) -> Unit
) {
    val sem = LocalLedgerColors.current
    var editingItem by remember { mutableStateOf<PlannedExpenseItem?>(null) }
    var showCreateDialog by remember { mutableStateOf(false) }
    var settlingItem by remember { mutableStateOf<PlannedExpenseItem?>(null) }

    val pendingItems = remember(items) { items.filter { it.status == "pending" } }
    val totalPendingCents = remember(pendingItems) { pendingItems.sumOf { it.amountCents } }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 104.dp),
        verticalArrangement = Arrangement.spacedBy(24.dp)
    ) {
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("待支付计划预付款", style = PulseType.label, color = sem.textMuted)
                    PulseAmountText(cents = totalPendingCents, style = PulseType.amountLarge)
                }
                Box(
                    modifier = Modifier
                        .height(32.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(sem.selectedBg)
                        .clickable { showCreateDialog = true }
                        .padding(horizontal = 12.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text("+ 新增", style = PulseType.tab, color = sem.onAccentContainer, maxLines = 1, softWrap = false)
                }
            }
        }

        if (pendingItems.isEmpty()) {
            item {
                PulseGroupedSurface {
                    Box(Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) {
                        Text("暂无待买预付款备忘", style = PulseType.meta, color = sem.textMuted)
                    }
                }
            }
        } else {
            item {
                PulseGroupedSurface {
                    pendingItems.forEachIndexed { idx, item ->
                        if (idx > 0) PulseInsetDivider(start = 40.dp)
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { editingItem = item }
                                .padding(horizontal = 16.dp, vertical = 14.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                KindGlyph(LedgerKind.Planned, color = sem.textSecondary, glyphSize = 13.dp)
                                Spacer(Modifier.width(12.dp))
                                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        Text(
                                            text = item.title,
                                            style = PulseType.rowTitle,
                                            color = sem.textPrimary,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f, fill = false)
                                        )
                                        if (item.rolloverCount > 0) {
                                            PulseStatusPill("顺延", PulsePillTone.Warn)
                                        }
                                    }
                                    Text(
                                        text = "${item.targetYm} · ${item.groupLabel}" + (if (item.autoRollover) " · 自动顺延" else ""),
                                        style = PulseType.meta,
                                        color = sem.textMuted,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    if (item.note.isNotBlank()) {
                                        Text(
                                            text = item.note,
                                            style = PulseType.label,
                                            color = sem.textSecondary,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                }
                                Spacer(Modifier.width(10.dp))
                                PulseAmountText(cents = item.amountCents, style = PulseType.rowAmount)
                            }
                            Row(
                                modifier = Modifier.padding(start = 25.dp),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Box(
                                    modifier = Modifier
                                        .height(32.dp)
                                        .clip(RoundedCornerShape(10.dp))
                                        .background(sem.selectedBg)
                                        .clickable { settlingItem = item }
                                        .padding(horizontal = 12.dp),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text("核销入账", style = PulseType.tab, color = sem.onAccentContainer)
                                }
                                OutlinedButton(
                                    onClick = { onRolloverNext(item.id) },
                                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp),
                                    shape = RoundedCornerShape(10.dp),
                                    modifier = Modifier.height(32.dp)
                                ) {
                                    Text("顺延下月", style = PulseType.tab, maxLines = 1, softWrap = false)
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (showCreateDialog) {
        PlannedExpenseEditorDialog(
            initial = null,
            defaultYm = selectedYm,
            onDismiss = { showCreateDialog = false },
            onDelete = null,
            onSave = { title, cents, gk, ym, autoRoll, note ->
                showCreateDialog = false
                onCreate(title, cents, gk, ym, autoRoll, note)
            }
        )
    }

    editingItem?.let { cur ->
        PlannedExpenseEditorDialog(
            initial = cur,
            defaultYm = cur.targetYm,
            onDismiss = { editingItem = null },
            onDelete = {
                editingItem = null
                onDelete(cur.id)
            },
            onSave = { title, cents, gk, ym, autoRoll, note ->
                editingItem = null
                onUpdate(cur.id, title, cents, gk, ym, autoRoll, note)
            }
        )
    }

    settlingItem?.let { cur ->
        AlertDialog(
            onDismissRequest = { settlingItem = null },
            title = { Text("已购买「${cur.title}」？", fontSize = 16.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis) },
            text = {
                Text(
                    "金额 ¥${fmtCents(cur.amountCents)}。\n如果微信/支付宝/银行短信已自动记账，选「仅核销」移出预付款防算重；如果未自动记账，选「核销并记账」。",
                    fontSize = 13.sp,
                    color = sem.textSecondary
                )
            },
            confirmButton = {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedButton(onClick = {
                        settlingItem = null
                        onSettle(cur.id, true)
                    }) { Text("核销并记账", fontSize = 12.sp, maxLines = 1, softWrap = false) }
                    Button(onClick = {
                        settlingItem = null
                        onSettle(cur.id, false)
                    }) { Text("仅核销", fontSize = 12.sp, maxLines = 1, softWrap = false) }
                }
            },
            dismissButton = {
                TextButton(onClick = { settlingItem = null }) { Text("取消", maxLines = 1, softWrap = false) }
            }
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PlannedExpenseEditorDialog(
    initial: PlannedExpenseItem?,
    defaultYm: String,
    onDismiss: () -> Unit,
    onDelete: (() -> Unit)?,
    onSave: (title: String, amountCents: Long, groupKey: String, targetYm: String, autoRollover: Boolean, note: String) -> Unit
) {
    val sem = LocalLedgerColors.current
    val curYm = remember { OverviewParser.currentYm() }
    val nextYm = remember(curYm) { OverviewParser.shiftYm(curYm, 1) }

    var title by remember { mutableStateOf(initial?.title.orEmpty()) }
    var amountText by remember {
        mutableStateOf(
            if ((initial?.amountCents ?: 0L) > 0L) String.format(Locale.US, "%.2f", initial!!.amountCents / 100.0) else ""
        )
    }
    var groupKey by remember { mutableStateOf(initial?.groupKey ?: "shopping") }
    var targetYm by remember { mutableStateOf(initial?.targetYm ?: defaultYm) }
    var autoRollover by remember { mutableStateOf(initial?.autoRollover ?: true) }
    var note by remember { mutableStateOf(initial?.note.orEmpty()) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                if (initial != null) "编辑预付款备忘" else "新增近期预付款",
                fontSize = 16.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                softWrap = false
            )
        },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                OutlinedTextField(
                    value = title,
                    onValueChange = { title = it },
                    label = { Text("打算花在哪（如：买冬衣、体检、聚餐）", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = amountText,
                    onValueChange = { amountText = it },
                    label = { Text("预计金额（元）", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Text("所属大类（将自动扣减该大类预算）：", fontSize = 12.sp, color = sem.textMuted)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    BUDGET_GROUP_CHOICES.forEach { (k, lbl) ->
                        FilterChip(
                            selected = groupKey == k,
                            onClick = { groupKey = k },
                            label = { Text(lbl, fontSize = 11.sp, maxLines = 1, softWrap = false) }
                        )
                    }
                }
                Text("计入哪个月的预扣账单：", fontSize = 12.sp, color = sem.textMuted)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = targetYm == curYm,
                        onClick = { targetYm = curYm },
                        label = { Text("本月 ($curYm)", fontSize = 11.sp, maxLines = 1, softWrap = false) }
                    )
                    FilterChip(
                        selected = targetYm == nextYm,
                        onClick = { targetYm = nextYm },
                        label = { Text("下月 ($nextYm)", fontSize = 11.sp, maxLines = 1, softWrap = false) }
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        "月末未买自动顺延到下个月",
                        fontSize = 12.sp,
                        color = sem.textPrimary,
                        modifier = Modifier.weight(1f)
                    )
                    Switch(checked = autoRollover, onCheckedChange = { autoRollover = it })
                }
                OutlinedTextField(
                    value = note,
                    onValueChange = { note = it },
                    label = { Text("备注（可选）", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = {
            Button(onClick = {
                val t = title.trim()
                val yuan = amountText.trim().toDoubleOrNull() ?: return@Button
                if (t.isBlank() || yuan <= 0.0) return@Button
                onSave(t, (yuan * 100.0).roundToLong(), groupKey, targetYm, autoRollover, note.trim())
            }) { Text("保存", maxLines = 1, softWrap = false) }
        },
        dismissButton = {
            Row {
                if (onDelete != null) {
                    TextButton(onClick = onDelete) { Text("删除", color = sem.dangerText, maxLines = 1, softWrap = false) }
                }
                TextButton(onClick = onDismiss) { Text("取消", maxLines = 1, softWrap = false) }
            }
        }
    )
}

@Composable
private fun PlanSegTab(
    label: String,
    selected: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    val sem = LocalLedgerColors.current
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(7.dp))
            .background(if (selected) sem.cardBg else Color.Transparent)
            .clickable(onClick = onClick)
            .padding(vertical = 7.dp, horizontal = 6.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            fontSize = 12.sp,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
            color = if (selected) sem.accent else sem.textMuted,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis
        )
    }
}
