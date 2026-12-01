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
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.autoledger.data.BackendClient
import com.autoledger.data.PhonePlanCandidateBill
import com.autoledger.data.PhonePlanItem
import com.autoledger.data.Prefs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Locale
import kotlin.math.roundToLong

data class PhonePlanDraft(
    val editingId: Long? = null,
    val name: String = "",
    val carrier: String = "中国移动",
    val phoneTail: String = "",
    val planDescription: String = "",
    val monthlyFeeCents: Long = 2900L,
    val rechargeAmountCents: Long = 5000L,
    val balanceCents: Long = 5000L,
    val billingDay: Int = 1,
    val deductMode: String = "monthly",
    val lowBalanceThresholdCents: Long = 0L,
    val remindDaysBefore: Int = 5,
    val category: String = "居家",
    val owner: String = "me",
    val note: String = ""
)

private fun fmtYuan(cents: Long): String = String.format(Locale.US, "%.2f", cents / 100.0)

private fun fmtCompactYuan(cents: Long): String {
    val y = cents / 100.0
    return if (cents % 100L == 0L) "${cents / 100L}" else String.format(Locale.US, "%.2f", y)
}

@Composable
fun PhonePlanCard(
    plan: PhonePlanItem,
    onRechargeClick: () -> Unit,
    onEditClick: () -> Unit,
    onDeleteClick: () -> Unit
) {
    val sem = LocalLedgerColors.current
    var menuExpanded by remember { mutableStateOf(false) }
    val isDaily = plan.deductMode == "daily"
    val cycles = if (plan.monthlyFeeCents > 0L) {
        (plan.balanceCents.toFloat() / plan.monthlyFeeCents.toFloat()).coerceAtLeast(0f)
    } else 6f
    val shortAfterBill = plan.balanceAfterNextBillCents < 0L || plan.isOverdue
    val hideAmounts = LocalPrivacyHideAmounts.current
    val runwayTone = when {
        plan.isOverdue || (!isDaily && shortAfterBill) -> sem.dangerText
        (isDaily && plan.isDueSoon) || (!isDaily && (cycles < 1.5f || plan.isDueSoon)) -> sem.warnText
        else -> sem.textSecondary
    }

    PulseGroupedSurface {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // 1. 头部：○ 预付余额图腾 + 卡名 + 等宽尾号 + 状态徽标 + 溢出菜单
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        modifier = Modifier.weight(1f),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        KindGlyph(LedgerKind.Prepaid, color = sem.textSecondary, glyphSize = 12.dp)
                        Text(
                            text = plan.name,
                            style = PulseType.titleSmall,
                            color = sem.textPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false)
                        )
                        if (plan.phoneTail.isNotBlank()) {
                            Text(
                                text = "••${plan.phoneTail}",
                                style = PulseType.mono,
                                color = sem.textMuted,
                                maxLines = 1,
                                softWrap = false
                            )
                        }
                    }
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        val (badgeText, badgeTone) = when {
                            plan.isOverdue -> "已欠费" to PulsePillTone.Crit
                            isDaily && plan.isDueSoon -> "${plan.daysUntilRecharge.coerceAtLeast(0)} 天内充" to PulsePillTone.Warn
                            isDaily -> (if (plan.daysCovered >= 60) "约 ${plan.monthsCovered} 个月" else "可撑 ${plan.daysCovered} 天") to PulsePillTone.Ok
                            shortAfterBill -> "不足下期" to PulsePillTone.Crit
                            plan.isDueSoon -> "${plan.daysUntilRecharge.coerceAtLeast(0)} 天内充" to PulsePillTone.Warn
                            else -> "可撑 ${plan.monthsCovered} 期" to PulsePillTone.Ok
                        }
                        PulseStatusPill(text = badgeText, tone = badgeTone)
                        Box {
                            IconButton(
                                onClick = { menuExpanded = true },
                                modifier = Modifier.size(30.dp)
                            ) {
                                Icon(
                                    LedgerIcons.MoreVert,
                                    contentDescription = "更多操作",
                                    tint = sem.textMuted,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                            DropdownMenu(
                                expanded = menuExpanded,
                                onDismissRequest = { menuExpanded = false }
                            ) {
                                DropdownMenuItem(
                                    text = { Text("编辑 / 校准套餐", style = PulseType.body) },
                                    onClick = { menuExpanded = false; onEditClick() }
                                )
                                DropdownMenuItem(
                                    text = { Text("删除电话卡", style = PulseType.body, color = sem.dangerText) },
                                    onClick = { menuExpanded = false; onDeleteClick() }
                                )
                            }
                        }
                    }
                }
                val subMeta = buildList {
                    if (plan.carrier.isNotBlank()) add(plan.carrier)
                    if (isDaily) {
                        val dailyStr = when {
                            hideAmounts -> "约$MASKED_MONEY_YUAN/天"
                            plan.dailyFeeCents > 0L -> "约¥${fmtYuan(plan.dailyFeeCents)}/天"
                            else -> "按天均摊"
                        }
                        add("按天均摊扣（$dailyStr）")
                    } else {
                        add("每月 ${plan.billingDay} 日扣租")
                    }
                    if (plan.planDescription.isNotBlank()) add(plan.planDescription)
                }.joinToString(" · ")
                Text(
                    text = subMeta,
                    style = PulseType.meta,
                    color = sem.textMuted,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }

            // 2. 主次数值行：24sp 当前话费余额（墨色，绝不滥用主题色）| 17sp 下期扣租后余额
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.Bottom
            ) {
                Column {
                    Text("当前话费余额", style = PulseType.label, color = sem.textMuted)
                    PulseAmountText(
                        cents = plan.balanceCents,
                        style = PulseType.amountLarge,
                        color = if (plan.isOverdue) sem.dangerText else sem.textPrimary
                    )
                }
                Column(horizontalAlignment = Alignment.End) {
                    Text(if (isDaily) "本月底扣完后" else "下期扣租后", style = PulseType.label, color = sem.textMuted)
                    PulseAmountText(
                        cents = plan.balanceAfterNextBillCents,
                        style = PulseType.metric,
                        color = if (shortAfterBill) sem.dangerText else sem.textSecondary,
                        signed = plan.balanceAfterNextBillCents < 0L
                    )
                }
            }

            // 3. 6 格续航条（RunwayMeter）
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                RunwayMeter(cycles = cycles, cells = 6, tone = runwayTone)
                Text(
                    text = when {
                        plan.isOverdue -> "已欠费"
                        isDaily -> "预计可撑 ${plan.daysCovered} 天"
                        else -> String.format(Locale.US, "续航 %.1f 个月", cycles)
                    },
                    style = PulseType.caption,
                    color = if (plan.isOverdue || (!isDaily && shortAfterBill)) sem.dangerText else sem.textMuted
                )
            }

            HorizontalDivider(thickness = 0.75.dp, color = sem.divider)

            // 4. 关键参数摘要行
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = if (hideAmounts) "月租 $MASKED_MONEY_YUAN" else "月租 ¥${fmtCompactYuan(plan.monthlyFeeCents)}",
                    style = PulseType.label,
                    color = sem.textSecondary
                )
                Text(
                    text = if (hideAmounts) "固定充 $MASKED_MONEY_YUAN" else "固定充 ¥${fmtCompactYuan(plan.rechargeAmountCents)}",
                    style = PulseType.label,
                    color = sem.textSecondary
                )
                Text(
                    text = "预计交费 ${if (plan.isOverdue) "立即" else plan.nextRechargeDate.takeLast(5)}",
                    style = PulseType.label,
                    color = if (shortAfterBill || plan.isDueSoon) sem.dangerText else sem.textSecondary
                )
            }

            // 5. 主操作行：充值（Tonal 40dp）+ 校准余额（Outlined 40dp）
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .height(40.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(sem.selectedBg)
                        .clickable(onClick = onRechargeClick),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = if (hideAmounts) "充值 $MASKED_MONEY_YUAN" else "充值 ¥${fmtCompactYuan(plan.rechargeAmountCents)}",
                        style = PulseType.button,
                        color = sem.onAccentContainer,
                        maxLines = 1,
                        softWrap = false
                    )
                }
                OutlinedButton(
                    onClick = onEditClick,
                    shape = RoundedCornerShape(10.dp),
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 0.dp),
                    modifier = Modifier.height(40.dp)
                ) {
                    Text("校准余额", style = PulseType.tab, maxLines = 1, softWrap = false)
                }
            }
        }
    }
}

@Composable
fun PhoneRechargeConfirmDialog(
    prefs: Prefs,
    plan: PhonePlanItem,
    onDismiss: () -> Unit,
    onConfirm: (amountCents: Long, matchedTxId: Long?, recordExpense: Boolean) -> Unit
) {
    val sem = LocalLedgerColors.current
    var loadingCandidates by remember(plan.id) { mutableStateOf(true) }
    var candidates by remember(plan.id) { mutableStateOf<List<PhonePlanCandidateBill>>(emptyList()) }
    var selectedTxId by remember(plan.id) { mutableStateOf<Long?>(null) }
    var amountText by remember(plan.id) { mutableStateOf(fmtYuan(plan.rechargeAmountCents)) }
    var recordExpense by remember(plan.id) { mutableStateOf(false) }

    LaunchedEffect(plan.id) {
        loadingCandidates = true
        val list = withContext(Dispatchers.IO) {
            BackendClient(prefs).fetchPhonePlanCandidateBills(plan.id)
        }
        loadingCandidates = false
        candidates = list
        val top = list.firstOrNull()
        if (top != null && (top.strongMatch || top.score >= 45)) {
            selectedTxId = top.id
            if (top.inferredFaceCents > 0L) {
                amountText = fmtYuan(top.inferredFaceCents)
            }
            recordExpense = false
        }
    }

    val selectedBill = candidates.firstOrNull { it.id == selectedTxId }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("话费充值 · ${plan.name}", fontSize = 16.sp, fontWeight = FontWeight.Bold) },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = "当前余额 ¥${fmtYuan(plan.balanceCents)}，月租 ¥${fmtYuan(plan.monthlyFeeCents)}/月。优惠实付（如 ¥49.89）会自动换算为整数到账面额（¥50.00）累加余额。",
                    fontSize = 12.sp,
                    color = sem.textMuted,
                    lineHeight = 17.sp
                )

                if (loadingCandidates) {
                    Text("正在检索近期疑似话费账单...", style = PulseType.caption, color = sem.textMuted)
                } else if (candidates.isNotEmpty()) {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text("发现近期话费账单（点击关联，不重复记账）", style = PulseType.label, color = sem.accent)
                            if (selectedTxId != null) {
                                Text(
                                    text = "取消关联",
                                    style = PulseType.caption,
                                    color = sem.textMuted,
                                    modifier = Modifier.clickable {
                                        selectedTxId = null
                                        amountText = fmtYuan(plan.rechargeAmountCents)
                                    }
                                )
                            }
                        }
                        candidates.take(3).forEach { bill ->
                            val picked = selectedTxId == bill.id
                            val shape = RoundedCornerShape(10.dp)
                            val promoDiff = bill.inferredFaceCents != bill.paidAmountCents
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(shape)
                                    .background(if (picked) sem.selectedBg else sem.subCardBg)
                                    .border(
                                        width = if (picked) 1.2.dp else 0.75.dp,
                                        color = if (picked) sem.accent else sem.border,
                                        shape = shape
                                    )
                                    .clickable {
                                        if (picked) {
                                            selectedTxId = null
                                            amountText = fmtYuan(plan.rechargeAmountCents)
                                        } else {
                                            selectedTxId = bill.id
                                            if (bill.inferredFaceCents > 0L) {
                                                amountText = fmtYuan(bill.inferredFaceCents)
                                            }
                                            recordExpense = false
                                        }
                                    }
                                    .padding(horizontal = 10.dp, vertical = 8.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                    Text(
                                        text = bill.merchant.ifBlank { bill.purpose.ifBlank { "话费充值" } },
                                        style = PulseType.label,
                                        fontWeight = FontWeight.SemiBold,
                                        color = if (picked) sem.onAccentContainer else sem.textPrimary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        text = "${bill.dateStr} · 实付 ¥${fmtYuan(bill.paidAmountCents)}" +
                                            if (promoDiff) " → 面额 ¥${fmtCompactYuan(bill.inferredFaceCents)}" else "",
                                        style = PulseType.caption,
                                        color = if (picked) sem.onAccentContainer.copy(alpha = 0.85f) else sem.textMuted,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                Spacer(Modifier.width(8.dp))
                                Text(
                                    text = "+¥${fmtCompactYuan(bill.inferredFaceCents)}",
                                    style = PulseType.tab,
                                    color = if (picked) sem.accent else sem.textPrimary
                                )
                            }
                        }
                    }
                }

                OutlinedTextField(
                    value = amountText,
                    onValueChange = { amountText = it },
                    label = { Text("本次到账话费面额（元，整数入账）") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    modifier = Modifier.fillMaxWidth()
                )

                if (selectedBill != null) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .background(sem.successBg)
                            .padding(horizontal = 10.dp, vertical = 7.dp)
                    ) {
                        Text(
                            text = "已关联「${selectedBill.merchant.ifBlank { "话费账单" }}」(实付 ¥${fmtYuan(selectedBill.paidAmountCents)})，将按面额累加余额，不会重复记账。",
                            style = PulseType.caption,
                            color = sem.successText
                        )
                    }
                } else {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { recordExpense = !recordExpense }
                    ) {
                        Checkbox(checked = recordExpense, onCheckedChange = { recordExpense = it })
                        Text(
                            text = "同时记入消费账单（若微信/支付宝已自动记账请保持不勾选，避免重复）",
                            fontSize = 11.sp,
                            color = sem.textSecondary,
                            lineHeight = 15.sp
                        )
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val cents = ((amountText.toDoubleOrNull() ?: 0.0) * 100.0).roundToLong()
                    if (cents > 0L) onConfirm(cents, selectedTxId, if (selectedTxId != null) false else recordExpense)
                }
            ) { Text("确认充值") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        }
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PhonePlanEditorDialog(
    initial: PhonePlanDraft,
    custodyName: String,
    onDismiss: () -> Unit,
    onSave: (PhonePlanDraft) -> Unit
) {
    val sem = LocalLedgerColors.current
    var name by remember { mutableStateOf(initial.name) }
    var carrier by remember { mutableStateOf(initial.carrier) }
    var phoneTail by remember { mutableStateOf(initial.phoneTail) }
    var planDesc by remember { mutableStateOf(initial.planDescription) }
    var monthlyFeeStr by remember { mutableStateOf(fmtYuan(initial.monthlyFeeCents)) }
    var rechargeStr by remember { mutableStateOf(fmtYuan(initial.rechargeAmountCents)) }
    var balanceStr by remember { mutableStateOf(fmtYuan(initial.balanceCents)) }
    var billingDayStr by remember { mutableStateOf(initial.billingDay.toString()) }
    var deductMode by remember { mutableStateOf(initial.deductMode.ifBlank { "monthly" }) }
    var thresholdStr by remember { mutableStateOf(if (initial.lowBalanceThresholdCents > 0L) fmtYuan(initial.lowBalanceThresholdCents) else "0") }
    var remindDaysStr by remember { mutableStateOf(initial.remindDaysBefore.toString()) }
    var owner by remember { mutableStateOf(initial.owner) }
    var errorTip by remember { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                if (initial.editingId == null) "添加电话卡与套餐" else "编辑 / 校准电话卡",
                fontSize = 16.sp,
                fontWeight = FontWeight.Bold
            )
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(9.dp)
            ) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("卡片名称（如：中国移动主卡 / 流量副卡）") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                Text("运营商", fontSize = 11.sp, color = sem.textMuted)
                val carrierPresets = remember { com.autoledger.data.HotConfigStore.current().carrierPresets }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    carrierPresets.forEach { c ->
                        FilterChip(
                            selected = carrier == c,
                            onClick = {
                                carrier = c
                                if (name.isBlank()) name = c
                                if (initial.editingId == null && c.contains("电信")) {
                                    deductMode = "daily"
                                }
                            },
                            label = { Text(c, fontSize = 11.sp) }
                        )
                    }
                }

                OutlinedTextField(
                    value = phoneTail,
                    onValueChange = { phoneTail = it.filter { ch -> ch.isDigit() }.take(4) },
                    label = { Text("手机号尾号 4 位（选填）") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.fillMaxWidth()
                )

                OutlinedTextField(
                    value = planDesc,
                    onValueChange = { planDesc = it },
                    label = { Text("自定义套餐内容（如：8元保号 + 10元20G流量包）") },
                    minLines = 2,
                    maxLines = 3,
                    modifier = Modifier.fillMaxWidth()
                )

                Text("月租扣费方式", fontSize = 11.sp, color = sem.textMuted)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = deductMode == "monthly",
                        onClick = { deductMode = "monthly" },
                        label = { Text("按月一次扣", fontSize = 11.sp) }
                    )
                    FilterChip(
                        selected = deductMode == "daily",
                        onClick = { deductMode = "daily" },
                        label = { Text("按天均摊扣（电信等）", fontSize = 11.sp) }
                    )
                }

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = monthlyFeeStr,
                        onValueChange = { monthlyFeeStr = it },
                        label = { Text(if (deductMode == "daily") "固定月租总额 (¥)" else "月租 (¥)") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        modifier = Modifier.weight(1f)
                    )
                    if (deductMode != "daily") {
                        OutlinedTextField(
                            value = billingDayStr,
                            onValueChange = { billingDayStr = it.filter { ch -> ch.isDigit() }.take(2) },
                            label = { Text("扣费日(1-28)") },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            modifier = Modifier.weight(1f)
                        )
                    }
                }

                OutlinedTextField(
                    value = rechargeStr,
                    onValueChange = { rechargeStr = it },
                    label = { Text("每次固定充值金额 (¥)") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    modifier = Modifier.fillMaxWidth()
                )
                val rechargePresets = remember { com.autoledger.data.HotConfigStore.current().rechargePresetsYuan }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    rechargePresets.forEach { amt ->
                        FilterChip(
                            selected = (rechargeStr.toDoubleOrNull() ?: 0.0).roundToLong() == amt.toLong(),
                            onClick = { rechargeStr = "$amt.00" },
                            label = { Text("¥$amt", fontSize = 11.sp) }
                        )
                    }
                }

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = balanceStr,
                        onValueChange = { balanceStr = it },
                        label = { Text("当前余额 (¥)") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        modifier = Modifier.weight(1f)
                    )
                    OutlinedTextField(
                        value = thresholdStr,
                        onValueChange = { thresholdStr = it },
                        label = { Text("低余额预警 (¥)") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        modifier = Modifier.weight(1f)
                    )
                }

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(
                        value = remindDaysStr,
                        onValueChange = { remindDaysStr = it.filter { ch -> ch.isDigit() }.take(2) },
                        label = { Text("提前提醒(天)") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.weight(1f)
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        FilterChip(
                            selected = owner == "me",
                            onClick = { owner = "me" },
                            label = { Text("我的账本", fontSize = 11.sp) }
                        )
                        FilterChip(
                            selected = owner == "custody",
                            onClick = { owner = "custody" },
                            label = { Text(custodyName.take(4), fontSize = 11.sp) }
                        )
                    }
                }

                HorizontalDivider(color = sem.border)
                Text(
                    if (deductMode == "daily") {
                        "说明：按天均摊模式将每月固定月租按当月实际天数每日扣减（月底累计严格等于月租总额）；充值账单（含优惠实付如 49.89）自动按整数面额入账余额。"
                    } else {
                        "说明：每月到达扣费日系统自动从余额扣减月租；充值账单（含优惠实付如 49.89）自动按整数面额入账余额，余额不足时自动计入本月待扣。"
                    },
                    fontSize = 10.sp,
                    color = sem.textMuted,
                    lineHeight = 14.sp
                )
                if (errorTip.isNotBlank()) {
                    Text(errorTip, fontSize = 11.sp, color = sem.dangerText)
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val cleanName = name.trim().ifBlank { carrier.trim() }
                    val feeCents = ((monthlyFeeStr.toDoubleOrNull() ?: -1.0) * 100.0).roundToLong()
                    val recCents = ((rechargeStr.toDoubleOrNull() ?: 0.0) * 100.0).roundToLong()
                    val balCents = ((balanceStr.toDoubleOrNull() ?: 0.0) * 100.0).roundToLong()
                    val thCents = ((thresholdStr.toDoubleOrNull() ?: 0.0) * 100.0).roundToLong().coerceAtLeast(0L)
                    val bDay = (billingDayStr.toIntOrNull() ?: 1).coerceIn(1, 28)
                    val remDays = (remindDaysStr.toIntOrNull() ?: 5).coerceIn(1, 60)

                    if (cleanName.isBlank()) {
                        errorTip = "请填写卡片名称"
                        return@Button
                    }
                    if (feeCents < 0L) {
                        errorTip = "请填写正确的月租金额"
                        return@Button
                    }
                    if (recCents <= 0L) {
                        errorTip = "固定充值金额需大于 0"
                        return@Button
                    }
                    onSave(
                        initial.copy(
                            name = cleanName,
                            carrier = carrier.trim(),
                            phoneTail = phoneTail.trim(),
                            planDescription = planDesc.trim(),
                            monthlyFeeCents = feeCents,
                            rechargeAmountCents = recCents,
                            balanceCents = balCents,
                            billingDay = bDay,
                            deductMode = deductMode,
                            lowBalanceThresholdCents = thCents,
                            remindDaysBefore = remDays,
                            owner = owner
                        )
                    )
                }
            ) { Text("保存") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        }
    )
}
