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
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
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
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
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
import com.autoledger.data.CreditBillItem
import com.autoledger.data.CreditBillMonthItem
import com.autoledger.data.OverviewParser
import java.util.Locale
import kotlin.math.roundToLong

data class CreditBillDraft(
    val editingId: Long? = null,
    val name: String = "京东白条",
    val provider: String = "jd_baitiao",
    val repayDay: Int = 11,
    val autoRepay: Boolean = false,
    val repayAccount: String = "",
    val creditLimitCents: Long = 0L,
    val availableLimitCents: Long = 0L,
    val monthlyBills: List<CreditBillMonthItem> = listOf(
        CreditBillMonthItem(
            ym = OverviewParser.shiftYm(OverviewParser.currentYm(), 1),
            amountCents = 0L,
            paid = false,
            repayDate = "",
            note = ""
        )
    ),
    val remindDaysBefore: Int = 5,
    val category: String = "购物",
    val owner: String = "me",
    val note: String = ""
)

private fun fmtCreditYuan(cents: Long): String = String.format(Locale.US, "%.2f", cents / 100.0)

private fun fmtMonthShort(ym: String): String {
    val parts = ym.split("-")
    return if (parts.size == 2) "${parts[0]}年${parts[1].toIntOrNull() ?: parts[1]}月" else ym
}

@Composable
fun CreditBillCard(
    bill: CreditBillItem,
    onPayClick: () -> Unit,
    onEditClick: () -> Unit,
    onDeleteClick: () -> Unit
) {
    val sem = LocalLedgerColors.current
    val unpaidMonths = remember(bill.monthlyBills) {
        bill.monthlyBills.filter { !it.paid && it.amountCents > 0L }
    }
    var menuExpanded by remember { mutableStateOf(false) }

    PulseGroupedSurface {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // 1. 头部：■ 欠款图腾 + 账户名 + 剩余天数徽标 + 溢出菜单（编辑/删除收纳进菜单）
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
                        KindGlyph(LedgerKind.Owed, color = sem.textSecondary, glyphSize = 12.dp)
                        Text(
                            text = bill.name,
                            style = PulseType.titleSmall,
                            color = sem.textPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        val (badgeTxt, badgeTone) = when {
                            bill.totalOutstandingCents <= 0L -> "已还清" to PulsePillTone.Ok
                            bill.isOverdue -> "逾期 ${-bill.daysUntilRepay} 天" to PulsePillTone.Crit
                            bill.daysUntilRepay == 0 -> "今日还款" to PulsePillTone.Crit
                            bill.daysUntilRepay <= 3 -> "${bill.daysUntilRepay} 天后还" to PulsePillTone.Crit
                            bill.daysUntilRepay <= 7 -> "${bill.daysUntilRepay} 天后还" to PulsePillTone.Warn
                            else -> "${bill.daysUntilRepay} 天后还" to PulsePillTone.Neutral
                        }
                        PulseStatusPill(text = badgeTxt, tone = badgeTone)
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
                                    text = { Text("编辑账单", style = PulseType.body) },
                                    onClick = { menuExpanded = false; onEditClick() }
                                )
                                DropdownMenuItem(
                                    text = { Text("删除账单", style = PulseType.body, color = sem.dangerText) },
                                    onClick = { menuExpanded = false; onDeleteClick() }
                                )
                            }
                        }
                    }
                }
                val meta = buildList {
                    add("每月 ${bill.repayDay} 日")
                    if (bill.autoRepay) {
                        add(if (bill.repayAccount.isNotBlank()) "${bill.repayAccount}自动扣款" else "自动扣款")
                    } else {
                        add(if (bill.repayAccount.isNotBlank()) bill.repayAccount else "手动还款")
                    }
                }.joinToString(" · ")
                Text(
                    text = meta,
                    style = PulseType.meta,
                    color = sem.textMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            // 2. 主次数值行：24sp 下期应还（主角） | 17sp 剩余总待还（配角）
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.Bottom
            ) {
                Column {
                    Text(
                        text = if (bill.nextRepayDate.isNotBlank()) "下期应还 · ${bill.nextRepayDate.takeLast(5)}" else "当前待还",
                        style = PulseType.label,
                        color = sem.textMuted
                    )
                    PulseAmountText(
                        cents = bill.nextBillAmountCents,
                        style = PulseType.amountLarge,
                        color = if (bill.isOverdue) sem.dangerText else sem.textPrimary
                    )
                }
                Column(horizontalAlignment = Alignment.End) {
                    Text("剩余总待还", style = PulseType.label, color = sem.textMuted)
                    PulseAmountText(
                        cents = bill.totalOutstandingCents,
                        style = PulseType.metric,
                        color = sem.textSecondary
                    )
                }
            }

            // 3. 可选信用额度细进度条（4dp 墨灰色，绝不误用主题色）
            if (bill.creditLimitCents > 0L) {
                val usedFrac = (bill.totalOutstandingCents.toFloat() / bill.creditLimitCents.toFloat()).coerceIn(0f, 1f)
                Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = "可用额度 ${displayMoneyYuan(bill.availableLimitCents)}",
                            style = PulseType.label,
                            color = sem.textMuted
                        )
                        Text(
                            text = "总额 ${displayMoneyYuan(bill.creditLimitCents, whole = true)}",
                            style = PulseType.label,
                            color = sem.textMuted
                        )
                    }
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(4.dp)
                            .clip(CircleShape)
                            .background(sem.subCardBg)
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth(usedFrac)
                                .height(4.dp)
                                .clip(CircleShape)
                                .background(sem.textSecondary)
                        )
                    }
                }
            }

            // 4. 分期排期明细（虚线分隔，36dp 舒适行高）
            if (unpaidMonths.isNotEmpty()) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    unpaidMonths.forEachIndexed { idx, m ->
                        if (idx == 0) HorizontalDivider(thickness = 0.75.dp, color = sem.divider)
                        else PulseDashedDivider()
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(36.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(
                                modifier = Modifier.weight(1f),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(6.dp)
                                        .clip(CircleShape)
                                        .background(if (idx == 0) sem.textPrimary else sem.faint)
                                )
                                Text(
                                    text = fmtMonthShort(m.ym),
                                    style = PulseType.body,
                                    fontWeight = if (idx == 0) FontWeight.Medium else FontWeight.Normal,
                                    color = sem.textPrimary
                                )
                                Text(
                                    text = buildString {
                                        if (m.repayDate.isNotBlank()) append(m.repayDate.takeLast(5))
                                        if (m.note.isNotBlank()) {
                                            if (isNotEmpty()) append(" · ")
                                            append(m.note)
                                        }
                                    },
                                    style = PulseType.caption,
                                    color = sem.textMuted,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            PulseAmountText(
                                cents = m.amountCents,
                                style = PulseType.body,
                                color = if (idx == 0) sem.textPrimary else sem.textSecondary
                            )
                        }
                    }
                }
            }

            // 5. 唯一全宽 Tonal 主操作按钮（40dp）
            if (bill.nextBillAmountCents > 0L && bill.nextBillYm.isNotBlank()) {
                val mNum = bill.nextBillYm.takeLast(2).toIntOrNull() ?: bill.nextBillYm
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(40.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(sem.selectedBg)
                        .clickable(onClick = onPayClick),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = "标记 ${mNum} 月已还 (${displayMoneyYuan(bill.nextBillAmountCents)})",
                        style = PulseType.button,
                        color = sem.onAccentContainer,
                        maxLines = 1,
                        softWrap = false
                    )
                }
            } else {
                Text("当前账单已全部结清", style = PulseType.label, color = sem.successText)
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun CreditBillPayDialog(
    bill: CreditBillItem,
    initialYm: String? = null,
    onDismiss: () -> Unit,
    onConfirm: (ym: String, amountCents: Long, recordExpense: Boolean) -> Unit
) {
    val sem = LocalLedgerColors.current
    val unpaid = remember(bill.monthlyBills) { bill.monthlyBills.filter { !it.paid && it.amountCents > 0L } }
    val preferredYm = remember(unpaid, initialYm, bill.nextBillYm) {
        if (!initialYm.isNullOrBlank() && unpaid.any { it.ym == initialYm }) initialYm
        else unpaid.firstOrNull()?.ym ?: bill.nextBillYm
    }
    var selectedYm by remember(preferredYm) { mutableStateOf(preferredYm) }
    val selectedMonth = unpaid.firstOrNull { it.ym == selectedYm } ?: unpaid.firstOrNull()
    var amountText by remember(selectedYm) {
        mutableStateOf(fmtCreditYuan(selectedMonth?.amountCents ?: bill.nextBillAmountCents))
    }
    var recordExpense by remember { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("标记还款 · ${bill.name}", fontSize = 16.sp, fontWeight = FontWeight.Bold) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (unpaid.size > 1) {
                    Text("选择还款期次：", fontSize = 11.sp, color = sem.textMuted)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        unpaid.forEach { m ->
                            FilterChip(
                                selected = selectedYm == m.ym,
                                onClick = { selectedYm = m.ym },
                                label = { Text("${m.ym} (¥${fmtCreditYuan(m.amountCents)})", fontSize = 11.sp) }
                            )
                        }
                    }
                } else {
                    Text(
                        text = "还款期次：$selectedYm（还款日 ${selectedMonth?.repayDate ?: bill.nextRepayDate}）",
                        fontSize = 12.sp,
                        color = sem.textMuted
                    )
                }
                OutlinedTextField(
                    value = amountText,
                    onValueChange = { amountText = it },
                    label = { Text("本次还款金额（元，支持部分还款）") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    modifier = Modifier.fillMaxWidth()
                )
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Checkbox(checked = recordExpense, onCheckedChange = { recordExpense = it })
                    Text(
                        text = "同时记入消费账单（若银行扣款短信/支付已自动记账，请保持不勾选防重复）",
                        fontSize = 11.sp,
                        color = sem.textSecondary,
                        lineHeight = 15.sp
                    )
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val cents = ((amountText.toDoubleOrNull() ?: 0.0) * 100.0).roundToLong()
                    if (selectedYm.isNotBlank() && cents > 0L) {
                        onConfirm(selectedYm, cents, recordExpense)
                    }
                }
            ) { Text("确认已还") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        }
    )
}

private data class EditableMonthRow(
    val id: Int,
    var ym: String,
    var amountStr: String,
    var note: String
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun CreditBillEditorDialog(
    initial: CreditBillDraft,
    custodyName: String,
    onDismiss: () -> Unit,
    onSave: (CreditBillDraft) -> Unit
) {
    val sem = LocalLedgerColors.current
    var name by remember { mutableStateOf(initial.name) }
    var provider by remember { mutableStateOf(initial.provider) }
    var repayDayStr by remember { mutableStateOf(initial.repayDay.toString()) }
    var autoRepay by remember { mutableStateOf(initial.autoRepay) }
    var repayAccount by remember { mutableStateOf(initial.repayAccount) }
    var limitStr by remember {
        mutableStateOf(if (initial.creditLimitCents > 0L) fmtCreditYuan(initial.creditLimitCents) else "")
    }
    var remindDaysStr by remember { mutableStateOf(initial.remindDaysBefore.toString()) }
    var owner by remember { mutableStateOf(initial.owner) }
    var errorTip by remember { mutableStateOf("") }

    var rowIdSeq by remember { mutableStateOf(100) }
    val monthRows = remember {
        mutableStateListOf<EditableMonthRow>().apply {
            val baseList = initial.monthlyBills.filter { !it.paid || it.amountCents > 0L }
            if (baseList.isEmpty()) {
                add(EditableMonthRow(1, OverviewParser.shiftYm(OverviewParser.currentYm(), 1), "", ""))
            } else {
                baseList.forEachIndexed { idx, m ->
                    add(
                        EditableMonthRow(
                            id = idx + 1,
                            ym = m.ym,
                            amountStr = if (m.amountCents > 0L) fmtCreditYuan(m.amountCents) else "",
                            note = m.note
                        )
                    )
                }
            }
        }
    }

    val totalPreviewCents = monthRows.sumOf { ((it.amountStr.toDoubleOrNull() ?: 0.0) * 100.0).roundToLong().coerceAtLeast(0L) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                if (initial.editingId == null) "添加白条 / 月付账单" else "编辑账单 · ${initial.name}",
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
                Text("快速预设", fontSize = 11.sp, color = sem.textMuted)
                val hotPresets = remember { com.autoledger.data.HotConfigStore.current().creditBillPresets }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    hotPresets.forEach { preset ->
                        FilterChip(
                            selected = provider == preset.provider,
                            onClick = {
                                provider = preset.provider
                                name = preset.name
                                repayDayStr = preset.repayDay.toString()
                                autoRepay = preset.autoRepay
                            },
                            label = { Text(preset.name, fontSize = 11.sp) }
                        )
                    }
                }

                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("账户名称（如：京东白条 / 抖音月付）") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = repayDayStr,
                        onValueChange = { repayDayStr = it.filter { ch -> ch.isDigit() }.take(2) },
                        label = { Text("每月还款日(1-28)") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.weight(1f)
                    )
                    OutlinedTextField(
                        value = limitStr,
                        onValueChange = { limitStr = it },
                        label = { Text("总额度(¥, 选填)") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        modifier = Modifier.weight(1f)
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("自动扣款", fontSize = 12.sp, color = sem.textPrimary)
                    Switch(checked = autoRepay, onCheckedChange = { autoRepay = it })
                }

                OutlinedTextField(
                    value = repayAccount,
                    onValueChange = { repayAccount = it },
                    label = { Text("扣款银行卡/备注（如：示例银行(0000)）") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                HorizontalDivider(thickness = 0.75.dp, color = sem.divider)

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "各月待还明细（合计 ¥${fmtCreditYuan(totalPreviewCents)}）",
                        style = TabularNumStyle,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                        color = sem.textPrimary
                    )
                    Text(
                        text = "+ 加一个月",
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        color = sem.accent,
                        modifier = Modifier.clickable {
                            val lastYm = monthRows.lastOrNull()?.ym?.takeIf { Regex("^\\d{4}-\\d{2}$").matches(it) }
                                ?: OverviewParser.currentYm()
                            val nextYm = OverviewParser.shiftYm(lastYm, 1)
                            rowIdSeq++
                            monthRows.add(EditableMonthRow(rowIdSeq, nextYm, "", ""))
                        }
                    )
                }

                monthRows.forEachIndexed { idx, row ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        OutlinedTextField(
                            value = row.ym,
                            onValueChange = { v -> monthRows[idx] = row.copy(ym = v) },
                            label = { Text("月份(YYYY-MM)", fontSize = 10.sp) },
                            singleLine = true,
                            modifier = Modifier.weight(1f)
                        )
                        OutlinedTextField(
                            value = row.amountStr,
                            onValueChange = { v -> monthRows[idx] = row.copy(amountStr = v) },
                            label = { Text("待还(¥)", fontSize = 10.sp) },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                            modifier = Modifier.weight(1f)
                        )
                        if (monthRows.size > 1) {
                            Text(
                                text = "删",
                                fontSize = 11.sp,
                                color = sem.dangerText,
                                modifier = Modifier
                                    .clickable { monthRows.removeAt(idx) }
                                    .padding(horizontal = 4.dp, vertical = 8.dp)
                            )
                        }
                    }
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
                        FilterChip(selected = owner == "me", onClick = { owner = "me" }, label = { Text("我的", fontSize = 11.sp) })
                        FilterChip(selected = owner == "custody", onClick = { owner = "custody" }, label = { Text(custodyName.take(4), fontSize = 11.sp) })
                    }
                }

                if (errorTip.isNotBlank()) {
                    Text(errorTip, fontSize = 11.sp, color = sem.dangerText)
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val cleanName = name.trim()
                    if (cleanName.isBlank()) {
                        errorTip = "请填写账户名称"
                        return@Button
                    }
                    val rDay = (repayDayStr.toIntOrNull() ?: 10).coerceIn(1, 28)
                    val limitCents = ((limitStr.toDoubleOrNull() ?: 0.0) * 100.0).roundToLong().coerceAtLeast(0L)
                    val remDays = (remindDaysStr.toIntOrNull() ?: 5).coerceIn(1, 60)

                    val parsedMonths = mutableListOf<CreditBillMonthItem>()
                    for (r in monthRows) {
                        val ymTrim = r.ym.trim()
                        if (!Regex("^\\d{4}-\\d{2}$").matches(ymTrim)) {
                            errorTip = "月份格式须为 YYYY-MM（如 2026-12）"
                            return@Button
                        }
                        val cents = ((r.amountStr.toDoubleOrNull() ?: 0.0) * 100.0).roundToLong().coerceAtLeast(0L)
                        parsedMonths.add(
                            CreditBillMonthItem(
                                ym = ymTrim,
                                amountCents = cents,
                                paid = cents == 0L,
                                repayDate = "",
                                note = r.note.trim()
                            )
                        )
                    }

                    onSave(
                        initial.copy(
                            name = cleanName,
                            provider = provider.trim(),
                            repayDay = rDay,
                            autoRepay = autoRepay,
                            repayAccount = repayAccount.trim(),
                            creditLimitCents = limitCents,
                            availableLimitCents = if (limitCents > 0L) (limitCents - totalPreviewCents).coerceAtLeast(0L) else 0L,
                            monthlyBills = parsedMonths,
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
