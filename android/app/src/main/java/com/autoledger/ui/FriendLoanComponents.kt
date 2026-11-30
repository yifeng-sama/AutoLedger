package com.autoledger.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.autoledger.data.FriendLoanItem
import com.autoledger.data.OverviewParser
import java.util.Locale
import kotlin.math.roundToLong

data class FriendLoanDraft(
    val editingId: Long? = null,
    val friendName: String = "",
    val title: String = "",
    val amountCents: Long = 0L,
    val dueYm: String = "",
    val dueDate: String = "",
    val isPaid: Boolean = false,
    val remindDaysBefore: Int = 5,
    val category: String = "其他",
    val owner: String = "me",
    val note: String = ""
)

private fun fmtLoanYuan(cents: Long): String = String.format(Locale.US, "%.2f", cents / 100.0)

private fun formatLoanDueSummary(loan: FriendLoanItem): String = when {
    loan.dueDate.isNotBlank() -> "预计 ${loan.dueDate} 归还"
    loan.dueYm.isNotBlank() -> {
        val parts = loan.dueYm.split("-")
        val mNum = parts.getOrNull(1)?.toIntOrNull() ?: parts.getOrNull(1).orEmpty()
        "预计 ${parts.getOrNull(0)}年${mNum}月归还"
    }
    else -> "暂未约定还款日期"
}

@Composable
fun FriendLoanCard(
    loan: FriendLoanItem,
    onRequestMarkPaid: () -> Unit,
    onRevertUnpaid: () -> Unit,
    onEditClick: () -> Unit,
    onDeleteClick: () -> Unit
) {
    val sem = LocalLedgerColors.current
    var menuExpanded by remember { mutableStateOf(false) }

    PulseGroupedSurface {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // 1. 头部：■ 欠款图腾 + 朋友姓名 + 状态/倒计时徽标 + 溢出菜单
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
                        KindGlyph(
                            kind = LedgerKind.Owed,
                            color = if (loan.isPaid) sem.faint else sem.textSecondary,
                            glyphSize = 12.dp
                        )
                        Text(
                            text = loan.friendName,
                            style = PulseType.titleSmall,
                            color = if (loan.isPaid) sem.textMuted else sem.textPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        val (badgeTxt, badgeTone) = when {
                            loan.isPaid -> "已还" to PulsePillTone.Ok
                            loan.isOverdue -> "逾期 ${-loan.daysUntilDue} 天" to PulsePillTone.Crit
                            loan.dueDate.isNotBlank() && loan.daysUntilDue == 0 -> "今日归还" to PulsePillTone.Crit
                            loan.dueDate.isNotBlank() && loan.daysUntilDue <= 3 -> "${loan.daysUntilDue} 天后还" to PulsePillTone.Crit
                            loan.dueDate.isNotBlank() && loan.daysUntilDue <= 7 -> "${loan.daysUntilDue} 天后还" to PulsePillTone.Warn
                            loan.dueDate.isNotBlank() -> "${loan.dueDate.takeLast(5)} 还" to PulsePillTone.Neutral
                            loan.dueYm.isNotBlank() -> {
                                val mNum = loan.dueYm.takeLast(2).toIntOrNull() ?: loan.dueYm
                                "${mNum}月内还" to PulsePillTone.Neutral
                            }
                            else -> "未还" to PulsePillTone.Neutral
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
                                    text = { Text("编辑借账", style = PulseType.body) },
                                    onClick = { menuExpanded = false; onEditClick() }
                                )
                                DropdownMenuItem(
                                    text = { Text("删除借账", style = PulseType.body, color = sem.dangerText) },
                                    onClick = { menuExpanded = false; onDeleteClick() }
                                )
                            }
                        }
                    }
                }

                val metaText = buildList {
                    if (loan.title.isNotBlank()) add(loan.title)
                    add(formatLoanDueSummary(loan))
                    if (loan.note.isNotBlank()) add(loan.note)
                }.joinToString(" · ")
                Text(
                    text = metaText,
                    style = PulseType.meta,
                    color = sem.textMuted,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }

            // 2. 单期金额 + 直观的「未还 / 已还」双向选项切换
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = if (loan.isPaid) "单期已结清" else "单期待还",
                        style = PulseType.label,
                        color = sem.textMuted
                    )
                    PulseAmountText(
                        cents = loan.amountCents,
                        style = PulseType.amountLarge,
                        color = when {
                            loan.isPaid -> sem.textMuted
                            loan.isOverdue -> sem.dangerText
                            else -> sem.textPrimary
                        }
                    )
                }

                PulseSegmentedToggle(
                    options = listOf("未还", "已还"),
                    selected = if (loan.isPaid) 1 else 0,
                    onSelect = { idx ->
                        if (idx == 1 && !loan.isPaid) {
                            onRequestMarkPaid()
                        } else if (idx == 0 && loan.isPaid) {
                            onRevertUnpaid()
                        }
                    },
                    selectedColors = listOf(sem.textPrimary, sem.successText)
                )
            }
        }
    }
}

@Composable
fun FriendLoanRepayDialog(
    loan: FriendLoanItem,
    onDismiss: () -> Unit,
    onConfirm: (recordExpense: Boolean) -> Unit
) {
    val sem = LocalLedgerColors.current
    var recordExpense by remember { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                text = "标记已还 · ${loan.friendName}",
                fontSize = 16.sp,
                fontWeight = FontWeight.Bold
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = "金额：${formatMoneyYuan(loan.amountCents)}" +
                        if (loan.title.isNotBlank()) "（${loan.title}）" else "",
                    style = PulseType.rowTitle,
                    color = sem.textPrimary
                )
                Text(
                    text = "标记为「已还」后将自动移出月度应付总计；如误操作，随时可在卡片上切回「未还」。",
                    style = PulseType.meta,
                    color = sem.textMuted
                )
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { recordExpense = !recordExpense }
                ) {
                    Checkbox(checked = recordExpense, onCheckedChange = { recordExpense = it })
                    Text(
                        text = "同时记入消费账单（若微信/支付宝转账已自动记账，请保持不勾选防重复）",
                        fontSize = 11.sp,
                        color = sem.textSecondary,
                        lineHeight = 15.sp
                    )
                }
            }
        },
        confirmButton = {
            Button(onClick = { onConfirm(recordExpense) }) {
                Text("确认已还")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        }
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun FriendLoanEditorDialog(
    initial: FriendLoanDraft,
    custodyName: String,
    onDismiss: () -> Unit,
    onSave: (FriendLoanDraft) -> Unit
) {
    val sem = LocalLedgerColors.current
    val curYm = remember { OverviewParser.currentYm() }
    val nextYm = remember { OverviewParser.shiftYm(curYm, 1) }

    var friendName by remember { mutableStateOf(initial.friendName) }
    var title by remember { mutableStateOf(initial.title) }
    var amountStr by remember {
        mutableStateOf(if (initial.amountCents > 0L) fmtLoanYuan(initial.amountCents) else "")
    }
    var isPaid by remember { mutableStateOf(initial.isPaid) }
    var dueInput by remember {
        mutableStateOf(initial.dueDate.ifBlank { initial.dueYm })
    }
    var note by remember { mutableStateOf(initial.note) }
    var owner by remember { mutableStateOf(initial.owner) }
    var errorTip by remember { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                text = if (initial.editingId == null) "记一笔朋友借账" else "编辑借账 · ${initial.friendName}",
                fontSize = 16.sp,
                fontWeight = FontWeight.Bold
            )
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                OutlinedTextField(
                    value = friendName,
                    onValueChange = { friendName = it; errorTip = "" },
                    label = { Text("朋友姓名 / 称呼（如：老王）") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                OutlinedTextField(
                    value = amountStr,
                    onValueChange = { amountStr = it; errorTip = "" },
                    label = { Text("借款金额（¥，单期）") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    modifier = Modifier.fillMaxWidth()
                )

                OutlinedTextField(
                    value = title,
                    onValueChange = { title = it },
                    label = { Text("事由（选填，如：聚餐代付 / 临时周转）") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("当前还款状态", style = PulseType.body, color = sem.textPrimary)
                    PulseSegmentedToggle(
                        options = listOf("未还", "已还"),
                        selected = if (isPaid) 1 else 0,
                        onSelect = { idx -> isPaid = (idx == 1) },
                        selectedColors = listOf(sem.textPrimary, sem.successText)
                    )
                }

                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = "预计还款时间（选填；填了月份且未还时计入月度应付总计）",
                        style = PulseType.caption,
                        color = sem.textMuted
                    )
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        FilterChip(
                            selected = dueInput.isBlank(),
                            onClick = { dueInput = ""; errorTip = "" },
                            label = { Text("不设日期", fontSize = 11.sp) }
                        )
                        FilterChip(
                            selected = dueInput == curYm,
                            onClick = { dueInput = curYm; errorTip = "" },
                            label = { Text("本月 ($curYm)", fontSize = 11.sp) }
                        )
                        FilterChip(
                            selected = dueInput == nextYm,
                            onClick = { dueInput = nextYm; errorTip = "" },
                            label = { Text("下月 ($nextYm)", fontSize = 11.sp) }
                        )
                    }
                    OutlinedTextField(
                        value = dueInput,
                        onValueChange = { dueInput = it; errorTip = "" },
                        label = { Text("月份或具体日期（YYYY-MM 或 YYYY-MM-DD）") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }

                OutlinedTextField(
                    value = note,
                    onValueChange = { note = it },
                    label = { Text("备注（选填）") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("归属账本", style = PulseType.body, color = sem.textPrimary)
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
                    val cleanFriend = friendName.trim()
                    if (cleanFriend.isBlank()) {
                        errorTip = "请填写朋友姓名或称呼"
                        return@Button
                    }
                    val cents = ((amountStr.toDoubleOrNull() ?: 0.0) * 100.0).roundToLong()
                    if (cents <= 0L) {
                        errorTip = "请填写大于 0 的借款金额"
                        return@Button
                    }
                    val rawDue = dueInput.trim()
                    val (parsedYm, parsedDate) = when {
                        rawDue.isBlank() -> "" to ""
                        Regex("^\\d{4}-\\d{2}-\\d{2}$").matches(rawDue) -> rawDue.take(7) to rawDue
                        Regex("^\\d{4}-\\d{2}$").matches(rawDue) -> rawDue to ""
                        else -> {
                            errorTip = "日期格式须为 YYYY-MM 或 YYYY-MM-DD，或留空"
                            return@Button
                        }
                    }
                    onSave(
                        initial.copy(
                            friendName = cleanFriend,
                            title = title.trim(),
                            amountCents = cents,
                            dueYm = parsedYm,
                            dueDate = parsedDate,
                            isPaid = isPaid,
                            owner = owner,
                            note = note.trim()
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
