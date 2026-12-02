package com.autoledger.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.autoledger.data.ServerTransactionItem
import com.autoledger.parser.LocalClassifier
import com.autoledger.parser.SmartTransactionDraft
import java.util.Locale
import kotlin.math.roundToLong

data class ManualEntryResult(
    val amountCents: Long,
    val direction: String,
    val owner: String,
    val txKind: String,
    val category: String,
    val purpose: String,
    val paymentMethod: String,
    val reimburseStatus: String,
    val reimburseAmountCents: Long,
    val reimburseNote: String,
    val occurredAtMs: Long = 0L,
    val channel: String = "manual",
    val merchant: String = ""
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ManualAddDialog(
    defaultMode: String = "me_expense", // me_expense | me_income | custody_expense | custody_deposit | custody_withdraw
    custodyName: String = "亲属卡/代管",
    prefill: SmartTransactionDraft? = null,
    headerBanner: (@Composable () -> Unit)? = null,
    onOpenHistoryImport: (() -> Unit)? = null,
    onDismiss: () -> Unit,
    onSubmit: (ManualEntryResult) -> Unit
) {
    val sem = LocalLedgerColors.current
    var mode by remember(prefill, defaultMode) {
        mutableStateOf(
            when {
                prefill != null && prefill.direction == "income" -> "me_income"
                prefill != null -> "me_expense"
                else -> defaultMode
            }
        )
    }
    var amountText by remember(prefill) {
        mutableStateOf(
            if (prefill != null && prefill.amountCents > 0L) {
                String.format(Locale.US, "%.2f", prefill.amountCents / 100.0)
            } else {
                ""
            }
        )
    }
    var purpose by remember(prefill, defaultMode) {
        mutableStateOf(
            when {
                prefill != null -> prefill.purpose.ifBlank { prefill.merchant }
                defaultMode == "custody_deposit" -> "存入代管小金库"
                else -> ""
            }
        )
    }
    var category by remember(prefill) {
        mutableStateOf(
            prefill?.category?.takeIf { it.isNotBlank() && it != "收入" } ?: "餐饮"
        )
    }
    var markReimburse by remember { mutableStateOf(false) }
    var reimburseAmtText by remember { mutableStateOf("") }
    var reimburseNote by remember { mutableStateOf("") }

    val shortCustody = custodyName.take(6)
    val modes = listOf(
        "me_expense" to "我的支出",
        "me_income" to "我的收入",
        "custody_expense" to "${shortCustody}花销",
        "custody_deposit" to "对方存钱",
        "custody_withdraw" to "对方取回"
    )

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                if (prefill != null) "确认截图识别账单" else "手动记一笔",
                fontSize = 17.sp,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis
            )
        },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                headerBanner?.invoke()
                if (prefill != null && (prefill.paymentMethod.isNotBlank() || prefill.occurredTime.isNotBlank())) {
                    val infoLine = buildList {
                        if (prefill.paymentMethod.isNotBlank()) add("支付方式：${prefill.paymentMethod}")
                        if (prefill.occurredTime.isNotBlank()) add("时间：${prefill.occurredTime}")
                    }.joinToString(" · ")
                    Text(infoLine, style = PulseType.caption, color = sem.textMuted)
                }
                if (onOpenHistoryImport != null) {
                    OutlinedButton(
                        onClick = onOpenHistoryImport,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("多截图导入历史账本 / 撤回导入", fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    modes.forEach { (k, label) ->
                        FilterChip(
                            selected = mode == k,
                            onClick = {
                                mode = k
                                if (k == "custody_deposit" && purpose.isBlank()) purpose = "存入代管小金库"
                                if (k == "custody_withdraw" && purpose.isBlank()) purpose = "取回代管资金"
                            },
                            label = {
                                Text(
                                    label,
                                    fontSize = 11.sp,
                                    maxLines = 1,
                                    softWrap = false,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        )
                    }
                }

                OutlinedTextField(
                    value = amountText,
                    onValueChange = { amountText = it },
                    label = { Text("金额（元）", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                OutlinedTextField(
                    value = purpose,
                    onValueChange = { purpose = it },
                    label = {
                        Text(
                            if (mode == "me_income") "收入备注（如：生活费、兼职、红包）" else "花销目的 / 备注",
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                if (mode == "me_income") {
                    Text("常用收入备注（点选或自由输入，无需分类）：", fontSize = 12.sp, color = sem.textMuted)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf("生活费", "工资", "兼职", "奖学金", "红包", "退款", "报销").forEach { tag ->
                            FilterChip(
                                selected = purpose == tag,
                                onClick = { purpose = tag },
                                label = { Text(tag, fontSize = 11.sp, maxLines = 1, softWrap = false) }
                            )
                        }
                    }
                } else if (mode != "custody_deposit" && mode != "custody_withdraw") {
                    Text("分类：", fontSize = 12.sp, color = sem.textMuted)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        LocalClassifier.CATEGORIES.take(12).forEach { cat ->
                            FilterChip(
                                selected = category == cat,
                                onClick = { category = cat },
                                label = { Text(cat, fontSize = 11.sp, maxLines = 1, softWrap = false) }
                            )
                        }
                    }
                }

                if (mode == "me_expense") {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = markReimburse, onCheckedChange = { markReimburse = it })
                        Text(
                            "标记为「待报销 / AA」",
                            fontSize = 13.sp,
                            color = sem.textPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    if (markReimburse) {
                        OutlinedTextField(
                            value = reimburseAmtText,
                            onValueChange = { reimburseAmtText = it },
                            label = { Text("应收金额（留空默认全额）", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        OutlinedTextField(
                            value = reimburseNote,
                            onValueChange = { reimburseNote = it },
                            label = { Text("报销/AA 备注", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }
            }
        },
        confirmButton = {
            Button(onClick = {
                val yuan = amountText.trim().toDoubleOrNull() ?: return@Button
                if (yuan <= 0.0) return@Button
                val cents = (yuan * 100.0).roundToLong()
                val owner = if (mode.startsWith("custody")) "custody" else "me"
                val txKind = when (mode) {
                    "custody_deposit" -> "custody_deposit"
                    "custody_withdraw" -> "custody_withdraw"
                    else -> "normal"
                }
                val direction = if (mode == "me_income" || mode == "custody_deposit") "income" else "expense"
                val pm = when (mode) {
                    "custody_deposit" -> "代管存入"
                    "custody_withdraw" -> "代管取回"
                    "custody_expense" -> "$custodyName · 手动"
                    else -> prefill?.paymentMethod?.takeIf { it.isNotBlank() } ?: "手机手动记账"
                }
                val rStatus = if (mode == "me_expense" && markReimburse) "pending" else "none"
                val rCents = if (rStatus == "pending") {
                    reimburseAmtText.trim().toDoubleOrNull()?.takeIf { it > 0 }?.let { (it * 100.0).roundToLong() } ?: cents
                } else 0L

                val finalCategory = when {
                    txKind == "custody_deposit" -> "存钱"
                    txKind == "custody_withdraw" -> "取款"
                    mode == "me_income" -> "收入"
                    else -> category
                }
                val defaultPurpose = if (mode == "me_income") "收入" else finalCategory
                val finalPurpose = purpose.trim().ifBlank { defaultPurpose }
                onSubmit(
                    ManualEntryResult(
                        amountCents = cents,
                        direction = direction,
                        owner = owner,
                        txKind = txKind,
                        category = finalCategory,
                        purpose = finalPurpose,
                        paymentMethod = pm,
                        reimburseStatus = rStatus,
                        reimburseAmountCents = rCents,
                        reimburseNote = reimburseNote.trim(),
                        occurredAtMs = prefill?.occurredAtMs ?: 0L,
                        channel = prefill?.channel?.takeIf { it.isNotBlank() } ?: "manual",
                        merchant = prefill?.merchant?.takeIf { it.isNotBlank() } ?: finalPurpose
                    )
                )
            }) { Text("保存", maxLines = 1, softWrap = false) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消", maxLines = 1, softWrap = false) }
        }
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun EditTransactionFullDialog(
    tx: ServerTransactionItem,
    custodyName: String,
    onDismiss: () -> Unit,
    onDelete: () -> Unit,
    onSettleReimburse: (() -> Unit)? = null,
    onSave: (purpose: String, category: String, owner: String, reimburseStatus: String, reimburseAmountCents: Long, reimburseNote: String) -> Unit
) {
    val sem = LocalLedgerColors.current
    var purpose by remember { mutableStateOf(tx.purpose) }
    var category by remember { mutableStateOf(tx.category) }
    var owner by remember { mutableStateOf(tx.owner) }
    var reimburseStatus by remember { mutableStateOf(tx.reimburseStatus) }
    var reimburseAmtText by remember {
        mutableStateOf(
            if (tx.reimburseAmountCents > 0L) String.format(Locale.US, "%.2f", tx.reimburseAmountCents / 100.0) else ""
        )
    }
    var reimburseNote by remember { mutableStateOf(tx.reimburseNote) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                "编辑账单 · ¥${tx.formattedAmount()}",
                fontSize = 17.sp,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis
            )
        },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    buildString {
                        if (tx.merchant.isNotBlank()) append("商户：${tx.merchant} · ")
                        append("${tx.paymentMethod}（${tx.deviceName}）")
                    },
                    fontSize = 12.sp,
                    color = sem.textMuted
                )

                OutlinedTextField(
                    value = purpose,
                    onValueChange = { purpose = it },
                    label = {
                        Text(
                            if (tx.direction == "income") "收入备注（如：生活费、红包、退款）" else "花销目的 / 备注",
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                if (tx.txKind == "normal") {
                    Text("归属账本：", fontSize = 12.sp, color = sem.textMuted)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(
                            selected = owner == "me",
                            onClick = { owner = "me" },
                            label = { Text("我的账单", fontSize = 12.sp, maxLines = 1, softWrap = false) }
                        )
                        FilterChip(
                            selected = owner == "custody",
                            onClick = { owner = "custody" },
                            label = {
                                Text(
                                    custodyName.take(8),
                                    fontSize = 12.sp,
                                    maxLines = 1,
                                    softWrap = false,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        )
                    }

                    if (tx.direction == "income") {
                        Text("常用收入备注（点选或自由修改，不设分类）：", fontSize = 12.sp, color = sem.textMuted)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            listOf("生活费", "工资", "兼职", "奖学金", "红包", "退款", "报销").forEach { tag ->
                                FilterChip(
                                    selected = purpose == tag,
                                    onClick = { purpose = tag },
                                    label = { Text(tag, fontSize = 11.sp, maxLines = 1, softWrap = false) }
                                )
                            }
                        }
                    } else {
                        Text("分类：", fontSize = 12.sp, color = sem.textMuted)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            LocalClassifier.CATEGORIES.take(12).forEach { cat ->
                                FilterChip(
                                    selected = category == cat,
                                    onClick = { category = cat },
                                    label = { Text(cat, fontSize = 11.sp, maxLines = 1, softWrap = false) }
                                )
                            }
                        }
                    }

                    if (tx.direction == "expense" && owner == "me") {
                        Text("报销 / AA 状态：", fontSize = 12.sp, color = sem.textMuted)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            listOf("none" to "无", "pending" to "待报销/AA", "settled" to "已核销").forEach { (k, lbl) ->
                                FilterChip(
                                    selected = reimburseStatus == k,
                                    onClick = { reimburseStatus = k },
                                    label = { Text(lbl, fontSize = 11.sp, maxLines = 1, softWrap = false) }
                                )
                            }
                        }
                        if (reimburseStatus != "none") {
                            OutlinedTextField(
                                value = reimburseAmtText,
                                onValueChange = { reimburseAmtText = it },
                                label = { Text("应收金额（留空全额 ¥${tx.formattedAmount()}）", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth()
                            )
                            OutlinedTextField(
                                value = reimburseNote,
                                onValueChange = { reimburseNote = it },
                                label = { Text("报销/AA 说明", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth()
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                if (tx.reimburseStatus == "pending" && onSettleReimburse != null) {
                    TextButton(onClick = onSettleReimburse) {
                        Text("核销", color = sem.successText, maxLines = 1, softWrap = false)
                    }
                }
                Button(onClick = {
                    val rCents = if (reimburseStatus == "none") 0L else {
                        reimburseAmtText.trim().toDoubleOrNull()?.takeIf { it > 0 }?.let { (it * 100.0).roundToLong() }
                            ?: tx.amountCents
                    }
                    val saveCat = if (tx.direction == "income" && tx.txKind == "normal") "收入" else category
                    onSave(purpose.trim(), saveCat, owner, reimburseStatus, rCents, reimburseNote.trim())
                }) { Text("保存", maxLines = 1, softWrap = false) }
            }
        },
        dismissButton = {
            Row {
                TextButton(onClick = onDelete) {
                    Text("删除", color = sem.dangerText, maxLines = 1, softWrap = false)
                }
                TextButton(onClick = onDismiss) {
                    Text("取消", maxLines = 1, softWrap = false)
                }
            }
        }
    )
}

@Composable
fun BudgetAndCustodyDialog(
    currentBudgetCents: Long,
    currentCustodyName: String,
    onDismiss: () -> Unit,
    onSave: (budgetCents: Long, custodyName: String) -> Unit
) {
    var budgetText by remember {
        mutableStateOf(if (currentBudgetCents > 0L) String.format(Locale.US, "%.0f", currentBudgetCents / 100.0) else "")
    }
    var custodyName by remember { mutableStateOf(currentCustodyName) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                "预算 & 亲属卡设置",
                fontSize = 17.sp,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = budgetText,
                    onValueChange = { budgetText = it },
                    label = { Text("每月预算上限（元，0为关闭）", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = custodyName,
                    onValueChange = { custodyName = it },
                    label = { Text("亲属卡 / 代管人昵称", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = {
            Button(onClick = {
                val cents = budgetText.trim().toDoubleOrNull()?.takeIf { it > 0 }?.let { (it * 100.0).roundToLong() } ?: 0L
                onSave(cents, custodyName.trim().ifBlank { "亲属卡/代管" })
            }) { Text("保存同步", maxLines = 1, softWrap = false) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消", maxLines = 1, softWrap = false) }
        }
    )
}

@Composable
fun PersonalBalanceDialog(
    calibrated: Boolean,
    currentBalanceCents: Long,
    onDismiss: () -> Unit,
    onResetToAuto: () -> Unit,
    onSave: (balanceCents: Long) -> Unit
) {
    val sem = LocalLedgerColors.current
    var balanceText by remember {
        mutableStateOf(String.format(Locale.US, "%.2f", currentBalanceCents / 100.0))
    }
    var errorTip by remember { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                text = "手动校准我的余额",
                fontSize = 17.sp,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = if (calibrated) {
                        "当前已启用校准基线，并在每笔个人收支入账后自动扣减与累加。输入最新真实余额可立即重新校准，不影响账单统计。"
                    } else {
                        "当前按历史全部个人收支自动核算（总收入 − 净支出）。若与手头实际余额有差额，在此填入当前真实余额即可一键校准，后续仍会随收支自动变动。"
                    },
                    style = PulseType.meta,
                    color = sem.textMuted
                )
                OutlinedTextField(
                    value = balanceText,
                    onValueChange = { balanceText = it; errorTip = "" },
                    label = { Text("当前真实余额（元）", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                if (calibrated) {
                    TextButton(
                        onClick = onResetToAuto,
                        modifier = Modifier.align(Alignment.End)
                    ) {
                        Text("清除校准，恢复按全部账单自动核算", fontSize = 12.sp, color = sem.textSecondary)
                    }
                }
                if (errorTip.isNotBlank()) {
                    Text(errorTip, style = PulseType.caption, color = sem.dangerText)
                }
            }
        },
        confirmButton = {
            Button(onClick = {
                val parsed = balanceText.trim().toDoubleOrNull()
                if (parsed == null) {
                    errorTip = "请输入有效金额"
                    return@Button
                }
                onSave((parsed * 100.0).roundToLong())
            }) { Text("保存校准", maxLines = 1, softWrap = false) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消", maxLines = 1, softWrap = false) }
        }
    )
}
