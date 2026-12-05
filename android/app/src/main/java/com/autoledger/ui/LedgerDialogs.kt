package com.autoledger.ui

import android.app.DatePickerDialog
import android.app.TimePickerDialog
import android.content.Context
import android.widget.Toast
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.autoledger.data.BackendClient
import com.autoledger.data.LedgerDbHelper
import com.autoledger.data.MerchantMemoryItem
import com.autoledger.data.Prefs
import com.autoledger.data.ServerTransactionItem
import com.autoledger.parser.LocalClassifier
import com.autoledger.parser.SmartTransactionDraft
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import kotlin.math.roundToLong

internal fun halfCentsForAa(totalCents: Long): Long {
    if (totalCents <= 0L) return 0L
    return (totalCents / 2.0).roundToLong()
}

internal fun formatYuanInput(cents: Long): String {
    if (cents <= 0L) return ""
    return String.format(Locale.US, "%.2f", cents / 100.0)
}

internal fun fmtFullDateTime(ms: Long): String =
    SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.CHINA).format(Date(ms))

private fun openNativeDatePicker(context: Context, initialMs: Long, onPicked: (Long) -> Unit) {
    val cal = Calendar.getInstance().apply { timeInMillis = initialMs }
    DatePickerDialog(
        context,
        { _, year, month, dayOfMonth ->
            val next = Calendar.getInstance().apply {
                timeInMillis = initialMs
                set(Calendar.YEAR, year)
                set(Calendar.MONTH, month)
                set(Calendar.DAY_OF_MONTH, dayOfMonth)
            }
            onPicked(next.timeInMillis)
        },
        cal.get(Calendar.YEAR),
        cal.get(Calendar.MONTH),
        cal.get(Calendar.DAY_OF_MONTH)
    ).show()
}

private fun openNativeTimePicker(context: Context, initialMs: Long, onPicked: (Long) -> Unit) {
    val cal = Calendar.getInstance().apply { timeInMillis = initialMs }
    TimePickerDialog(
        context,
        { _, hour, minute ->
            val next = Calendar.getInstance().apply {
                timeInMillis = initialMs
                set(Calendar.HOUR_OF_DAY, hour)
                set(Calendar.MINUTE, minute)
                set(Calendar.SECOND, 0)
            }
            onPicked(next.timeInMillis)
        },
        cal.get(Calendar.HOUR_OF_DAY),
        cal.get(Calendar.MINUTE),
        true
    ).show()
}

data class EditTransactionPatch(
    val purpose: String,
    val category: String,
    val owner: String,
    val reimburseStatus: String,
    val reimburseAmountCents: Long,
    val reimburseNote: String,
    val amountCents: Long,
    val merchant: String,
    val occurredAt: Long
)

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
    val context = LocalContext.current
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
    var reimburseAmtManuallyEdited by remember { mutableStateOf(false) }
    var reimburseNote by remember { mutableStateOf("") }
    var customTimeMode by remember(prefill) {
        mutableStateOf(if ((prefill?.occurredAtMs ?: 0L) > 0L) "custom" else "now")
    } // now | yesterday | custom
    var occurredAtMs by remember(prefill) {
        mutableLongStateOf(prefill?.occurredAtMs?.takeIf { it > 0L } ?: System.currentTimeMillis())
    }

    fun parsedTotalCents(): Long {
        val y = amountText.trim().toDoubleOrNull() ?: return 0L
        return if (y > 0.0) (y * 100.0).roundToLong() else 0L
    }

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
                    onValueChange = { next ->
                        amountText = next
                        if (markReimburse && !reimburseAmtManuallyEdited) {
                            val c = next.trim().toDoubleOrNull()?.takeIf { it > 0.0 }?.let { (it * 100.0).roundToLong() } ?: 0L
                            reimburseAmtText = formatYuanInput(halfCentsForAa(c))
                        }
                    },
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

                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("记账时间：", fontSize = 12.sp, color = sem.textMuted)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        FilterChip(
                            selected = customTimeMode == "now",
                            onClick = {
                                customTimeMode = "now"
                                occurredAtMs = System.currentTimeMillis()
                            },
                            label = { Text("此刻", fontSize = 11.sp, maxLines = 1, softWrap = false) }
                        )
                        FilterChip(
                            selected = customTimeMode == "yesterday",
                            onClick = {
                                customTimeMode = "yesterday"
                                occurredAtMs = Calendar.getInstance().apply {
                                    add(Calendar.DAY_OF_MONTH, -1)
                                }.timeInMillis
                            },
                            label = { Text("昨天", fontSize = 11.sp, maxLines = 1, softWrap = false) }
                        )
                        FilterChip(
                            selected = customTimeMode == "custom",
                            onClick = {
                                openNativeDatePicker(context, occurredAtMs) { pickedDate ->
                                    occurredAtMs = pickedDate
                                    customTimeMode = "custom"
                                }
                            },
                            label = {
                                val lbl = if (customTimeMode == "custom") fmtShortDate(occurredAtMs) else "选历史日期"
                                Text(lbl, fontSize = 11.sp, maxLines = 1, softWrap = false)
                            }
                        )
                        if (customTimeMode != "now") {
                            FilterChip(
                                selected = false,
                                onClick = {
                                    openNativeTimePicker(context, occurredAtMs) { pickedTime ->
                                        occurredAtMs = pickedTime
                                        if (customTimeMode == "now") customTimeMode = "custom"
                                    }
                                },
                                label = { Text("调时分", fontSize = 11.sp, maxLines = 1, softWrap = false) }
                            )
                        }
                    }
                }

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
                        Checkbox(
                            checked = markReimburse,
                            onCheckedChange = { checked ->
                                markReimburse = checked
                                if (checked) {
                                    reimburseAmtManuallyEdited = false
                                    val half = halfCentsForAa(parsedTotalCents())
                                    if (half > 0L) {
                                        reimburseAmtText = formatYuanInput(half)
                                    }
                                } else {
                                    reimburseAmtManuallyEdited = false
                                }
                            }
                        )
                        Text(
                            "标记为「待报销 / AA」",
                            fontSize = 13.sp,
                            color = sem.textPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    PulseExpandableContent(visible = markReimburse) {
                        val totalCentsNow = parsedTotalCents()
                        val halfCentsNow = halfCentsForAa(totalCentsNow)
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedTextField(
                                value = reimburseAmtText,
                                onValueChange = {
                                    reimburseAmtText = it
                                    reimburseAmtManuallyEdited = true
                                },
                                label = {
                                    Text(
                                        "核销应收金额（AA 默认已 ÷2）",
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                },
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth()
                            )
                            if (totalCentsNow > 0L) {
                                val halfStr = formatYuanInput(halfCentsNow)
                                val fullStr = formatYuanInput(totalCentsNow)
                                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    FilterChip(
                                        selected = reimburseAmtText.trim() == halfStr,
                                        onClick = {
                                            reimburseAmtText = halfStr
                                            reimburseAmtManuallyEdited = false
                                        },
                                        label = {
                                            Text("AA 一半 ¥$halfStr", fontSize = 11.sp, maxLines = 1, softWrap = false)
                                        }
                                    )
                                    FilterChip(
                                        selected = reimburseAmtText.trim() == fullStr,
                                        onClick = {
                                            reimburseAmtText = fullStr
                                            reimburseAmtManuallyEdited = true
                                        },
                                        label = {
                                            Text("全额报销 ¥$fullStr", fontSize = 11.sp, maxLines = 1, softWrap = false)
                                        }
                                    )
                                }
                            }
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
                    reimburseAmtText.trim().toDoubleOrNull()?.takeIf { it > 0 }?.let { (it * 100.0).roundToLong() }
                        ?: halfCentsForAa(cents)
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
                        occurredAtMs = if (customTimeMode == "now") (prefill?.occurredAtMs ?: 0L) else occurredAtMs,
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
    onSave: (EditTransactionPatch) -> Unit
) {
    val sem = LocalLedgerColors.current
    val context = LocalContext.current
    var amountText by remember(tx.clientEventId, tx.serverId) {
        mutableStateOf(formatYuanInput(tx.amountCents))
    }
    var merchantText by remember(tx.clientEventId, tx.serverId) {
        mutableStateOf(tx.merchant)
    }
    var occurredAtMs by remember(tx.clientEventId, tx.serverId) {
        mutableLongStateOf(tx.occurredAt)
    }
    var purpose by remember(tx.clientEventId, tx.serverId) { mutableStateOf(tx.purpose) }
    var category by remember(tx.clientEventId, tx.serverId) { mutableStateOf(tx.category) }
    var owner by remember(tx.clientEventId, tx.serverId) { mutableStateOf(tx.owner) }
    var reimburseStatus by remember(tx.clientEventId, tx.serverId) { mutableStateOf(tx.reimburseStatus) }
    var reimburseAmtText by remember(tx.clientEventId, tx.serverId) {
        mutableStateOf(
            if (tx.reimburseAmountCents > 0L) String.format(Locale.US, "%.2f", tx.reimburseAmountCents / 100.0) else ""
        )
    }
    var reimburseNote by remember(tx.clientEventId, tx.serverId) { mutableStateOf(tx.reimburseNote) }

    val isPendingConfirm = tx.isPendingConfirm

    fun resolvedAmountCents(): Long {
        val parsed = amountText.trim().toDoubleOrNull()?.takeIf { it > 0.0 }?.let { (it * 100.0).roundToLong() }
        return parsed ?: tx.amountCents
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    "${if (isPendingConfirm) "确认账单" else "编辑账单"} · ¥${formatYuanInput(resolvedAmountCents())}",
                    fontSize = 17.sp,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false)
                )
                if (isPendingConfirm) {
                    PulseStatusPill("待确认", PulsePillTone.Warn)
                }
            }
        },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    "${tx.paymentMethod.ifBlank { tx.channel }}${if (tx.deviceName.isNotBlank()) "（${tx.deviceName}）" else ""}",
                    fontSize = 12.sp,
                    color = sem.textMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedTextField(
                        value = amountText,
                        onValueChange = { amountText = it },
                        label = { Text("金额（元）", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        singleLine = true,
                        modifier = Modifier.weight(0.95f)
                    )
                    OutlinedTextField(
                        value = merchantText,
                        onValueChange = { merchantText = it },
                        label = { Text("商户", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                        singleLine = true,
                        modifier = Modifier.weight(1.25f)
                    )
                }

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(sem.subCardBg)
                        .padding(horizontal = 10.dp, vertical = 7.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = fmtFullDateTime(occurredAtMs),
                        style = PulseType.label,
                        color = sem.textPrimary,
                        maxLines = 1,
                        softWrap = false
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            text = "改日期",
                            style = PulseType.caption,
                            color = sem.accent,
                            maxLines = 1,
                            softWrap = false,
                            modifier = Modifier
                                .clip(RoundedCornerShape(6.dp))
                                .clickable {
                                    openNativeDatePicker(context, occurredAtMs) { occurredAtMs = it }
                                }
                                .padding(horizontal = 4.dp, vertical = 2.dp)
                        )
                        Text(
                            text = "改时分",
                            style = PulseType.caption,
                            color = sem.accent,
                            maxLines = 1,
                            softWrap = false,
                            modifier = Modifier
                                .clip(RoundedCornerShape(6.dp))
                                .clickable {
                                    openNativeTimePicker(context, occurredAtMs) { occurredAtMs = it }
                                }
                                .padding(horizontal = 4.dp, vertical = 2.dp)
                        )
                    }
                }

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
                        val curAmtCents = resolvedAmountCents()
                        val halfCents = halfCentsForAa(curAmtCents)
                        val halfStr = formatYuanInput(halfCents)
                        val fullStr = formatYuanInput(curAmtCents)
                        Text("报销 / AA 状态：", fontSize = 12.sp, color = sem.textMuted)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            listOf("none" to "无", "pending" to "待报销/AA", "settled" to "已核销").forEach { (k, lbl) ->
                                FilterChip(
                                    selected = reimburseStatus == k,
                                    onClick = {
                                        val wasNone = reimburseStatus == "none"
                                        reimburseStatus = k
                                        if (k != "none" && (wasNone || reimburseAmtText.isBlank()) && halfCents > 0L) {
                                            reimburseAmtText = halfStr
                                        }
                                    },
                                    label = { Text(lbl, fontSize = 11.sp, maxLines = 1, softWrap = false) }
                                )
                            }
                        }
                        PulseExpandableContent(visible = reimburseStatus != "none") {
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                OutlinedTextField(
                                    value = reimburseAmtText,
                                    onValueChange = { reimburseAmtText = it },
                                    label = {
                                        Text(
                                            "核销应收金额（AA 默认 ÷2，可微调）",
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    },
                                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                                    singleLine = true,
                                    modifier = Modifier.fillMaxWidth()
                                )
                                if (tx.amountCents > 0L) {
                                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                        FilterChip(
                                            selected = reimburseAmtText.trim() == halfStr,
                                            onClick = { reimburseAmtText = halfStr },
                                            label = {
                                                Text("AA 一半 ¥$halfStr", fontSize = 11.sp, maxLines = 1, softWrap = false)
                                            }
                                        )
                                        FilterChip(
                                            selected = reimburseAmtText.trim() == fullStr,
                                            onClick = { reimburseAmtText = fullStr },
                                            label = {
                                                Text("全额报销 ¥$fullStr", fontSize = 11.sp, maxLines = 1, softWrap = false)
                                            }
                                        )
                                    }
                                }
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
                    val finalAmtCents = resolvedAmountCents()
                    val rCents = if (reimburseStatus == "none") 0L else {
                        reimburseAmtText.trim().toDoubleOrNull()?.takeIf { it > 0 }?.let { (it * 100.0).roundToLong() }
                            ?: halfCentsForAa(finalAmtCents)
                    }
                    val saveCat = if (tx.direction == "income" && tx.txKind == "normal") "收入" else category
                    onSave(
                        EditTransactionPatch(
                            purpose = purpose.trim(),
                            category = saveCat,
                            owner = owner,
                            reimburseStatus = reimburseStatus,
                            reimburseAmountCents = rCents,
                            reimburseNote = reimburseNote.trim(),
                            amountCents = finalAmtCents,
                            merchant = merchantText.trim(),
                            occurredAt = occurredAtMs
                        )
                    )
                }) { Text(if (isPendingConfirm) "确认入账" else "保存", maxLines = 1, softWrap = false) }
            }
        },
        dismissButton = {
            Row {
                TextButton(onClick = onDelete) {
                    Text(if (isPendingConfirm) "忽略撤销" else "删除", color = sem.dangerText, maxLines = 1, softWrap = false)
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

/**
 * 跨月全局账单搜索弹窗（调用云端 /api/transactions，支持关键词、渠道与账本范围筛选）
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun GlobalTransactionSearchDialog(
    prefs: Prefs,
    defaultOwner: String,
    custodyName: String,
    onDismiss: () -> Unit,
    onSelectTransaction: (ServerTransactionItem) -> Unit
) {
    val sem = LocalLedgerColors.current
    var keyword by remember { mutableStateOf("") }
    var scopeOwner by remember { mutableStateOf<String?>(defaultOwner) } // defaultOwner | null(全部)
    var selectedChannel by remember { mutableStateOf<String?>(null) }
    var isSearching by remember { mutableStateOf(false) }
    var errorMsg by remember { mutableStateOf<String?>(null) }
    var totalCount by remember { mutableStateOf(0) }
    var results by remember { mutableStateOf<List<ServerTransactionItem>>(emptyList()) }
    var hasQueried by remember { mutableStateOf(false) }
    val focusRequester = remember { FocusRequester() }

    LaunchedEffect(Unit) {
        runCatching { focusRequester.requestFocus() }
    }

    LaunchedEffect(keyword, scopeOwner, selectedChannel) {
        val kw = keyword.trim()
        if (kw.isEmpty() && selectedChannel == null) {
            results = emptyList()
            totalCount = 0
            errorMsg = null
            hasQueried = false
            return@LaunchedEffect
        }
        delay(260L)
        isSearching = true
        val (items, total, err) = withContext(Dispatchers.IO) {
            BackendClient(prefs).searchTransactions(
                keyword = kw,
                owner = scopeOwner,
                channel = selectedChannel,
                limit = 120
            )
        }
        isSearching = false
        hasQueried = true
        if (items != null) {
            results = items
            totalCount = total
            errorMsg = null
        } else {
            errorMsg = err ?: "搜索失败"
        }
    }

    val sumExpenseCents = remember(results) {
        results.filter { it.txKind == "normal" && it.direction == "expense" }.sumOf { it.effectiveExpenseCents() }
    }
    val sumIncomeCents = remember(results) {
        results.filter { it.txKind == "custody_deposit" || it.direction == "income" }.sumOf { it.amountCents }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        PulseGroupedSurface(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 24.dp)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "全局账单搜索",
                        style = PulseType.titleSmall,
                        color = sem.textPrimary,
                        maxLines = 1,
                        softWrap = false
                    )
                    Text(
                        text = "关闭",
                        style = PulseType.tab,
                        color = sem.accent,
                        maxLines = 1,
                        softWrap = false,
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .clickable(onClick = onDismiss)
                            .padding(horizontal = 6.dp, vertical = 4.dp)
                    )
                }

                OutlinedTextField(
                    value = keyword,
                    onValueChange = { keyword = it },
                    placeholder = { Text("搜商户、目的、支付方式、备注（支持跨月）", style = PulseType.meta, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .focusRequester(focusRequester)
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    PulseSegmentedToggle(
                        options = listOf(
                            if (defaultOwner == "custody") custodyName.take(4) else "我的",
                            "全部账本"
                        ),
                        selected = if (scopeOwner == null) 1 else 0,
                        onSelect = { idx -> scopeOwner = if (idx == 0) defaultOwner else null }
                    )
                    if (keyword.isNotBlank() || selectedChannel != null) {
                        Text(
                            text = "清空",
                            style = PulseType.caption,
                            color = sem.textMuted,
                            modifier = Modifier
                                .clip(RoundedCornerShape(6.dp))
                                .clickable {
                                    keyword = ""
                                    selectedChannel = null
                                }
                                .padding(horizontal = 6.dp, vertical = 4.dp)
                        )
                    }
                }

                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf(
                        null to "全渠道",
                        "wechat" to "微信",
                        "alipay" to "支付宝",
                        "sms_icbc" to "工行",
                        "sms_cmb" to "招行",
                        "manual" to "手动"
                    ).forEach { (chKey, label) ->
                        FilterChip(
                            selected = selectedChannel == chKey,
                            onClick = { selectedChannel = chKey },
                            label = { Text(label, fontSize = 11.sp, maxLines = 1, softWrap = false) }
                        )
                    }
                }

                if (hasQueried && errorMsg == null) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(sem.subCardBg)
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "命中 $totalCount 笔${if (totalCount > results.size) "（显示前 ${results.size} 笔）" else ""}",
                            style = PulseType.caption,
                            color = sem.textSecondary,
                            maxLines = 1,
                            softWrap = false
                        )
                        Text(
                            text = buildString {
                                append("净支 ${displayMoneyYuan(sumExpenseCents)}")
                                if (sumIncomeCents > 0L) append(" · 收 ${displayMoneyYuan(sumIncomeCents)}")
                            },
                            style = PulseType.caption,
                            fontWeight = FontWeight.SemiBold,
                            color = sem.textPrimary,
                            maxLines = 1,
                            softWrap = false
                        )
                    }
                }

                when {
                    isSearching -> {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(120.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            CircularProgressIndicator(strokeWidth = 2.dp)
                        }
                    }
                    errorMsg != null -> {
                        Text(errorMsg!!, style = PulseType.meta, color = sem.dangerText)
                    }
                    !hasQueried -> {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 24.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text("输入关键词或选择渠道，检索云端历史全部已入账账单", style = PulseType.meta, color = sem.textMuted)
                        }
                    }
                    results.isEmpty() -> {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 24.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text("未找到匹配的账单记录", style = PulseType.meta, color = sem.textMuted)
                        }
                    }
                    else -> {
                        LazyColumn(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(max = 380.dp)
                        ) {
                            itemsIndexed(results, key = { idx, it -> "${it.serverId ?: idx}_${it.clientEventId}" }) { idx, tx ->
                                if (idx > 0) PulseInsetDivider(start = 52.dp)
                                SearchResultRow(tx = tx, onClick = { onSelectTransaction(tx) })
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SearchResultRow(tx: ServerTransactionItem, onClick: () -> Unit) {
    val sem = LocalLedgerColors.current
    val dateStr = remember(tx.occurredAt) { fmtFullDateTime(tx.occurredAt) }
    val isDeposit = tx.txKind == "custody_deposit"
    val isIncome = isDeposit || tx.direction == "income"
    val signedCents = if (isIncome) tx.amountCents else -tx.amountCents
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        PulseCategoryTile(category = tx.category, isIncome = isIncome)
        Spacer(Modifier.width(10.dp))
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                Text(
                    text = tx.purpose.ifBlank { tx.merchant.ifBlank { tx.category } },
                    style = PulseType.rowTitle,
                    color = sem.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false)
                )
                if (tx.owner == "custody") {
                    KindGlyph(LedgerKind.Shared, color = sem.custodyText, glyphSize = 11.dp)
                }
            }
            Text(
                text = "$dateStr · ${tx.paymentMethod.ifBlank { tx.channel }}",
                style = PulseType.caption,
                color = sem.textMuted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        Spacer(Modifier.width(8.dp))
        PulseAmountText(
            cents = signedCents,
            style = PulseType.rowAmount,
            color = if (isIncome) sem.successText else sem.textPrimary,
            signed = true
        )
    }
}

/** 商户自动分类记忆管理弹窗：支持检索、新增、修改与删除（云端与本机 SQLite 同步生效） */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun MerchantMemoryManagerDialog(
    prefs: Prefs,
    onDismiss: () -> Unit
) {
    val sem = LocalLedgerColors.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val db = remember { LedgerDbHelper.getInstance(context) }

    var items by remember { mutableStateOf<List<MerchantMemoryItem>>(emptyList()) }
    var isLoading by remember { mutableStateOf(true) }
    var errorMsg by remember { mutableStateOf<String?>(null) }
    var query by remember { mutableStateOf("") }
    var reloadKey by remember { mutableLongStateOf(0L) }

    var editingItem by remember { mutableStateOf<MerchantMemoryItem?>(null) }
    var isCreatingNew by remember { mutableStateOf(false) }

    LaunchedEffect(reloadKey) {
        isLoading = true
        errorMsg = null
        val (list, err) = withContext(Dispatchers.IO) {
            BackendClient(prefs).fetchMerchantMemories()
        }
        isLoading = false
        if (err != null) {
            errorMsg = err
        } else {
            items = list.orEmpty()
        }
    }

    val visibleItems = remember(items, query) {
        val kw = query.trim().lowercase()
        if (kw.isEmpty()) items else items.filter {
            it.merchantKey.lowercase().contains(kw) ||
                it.category.lowercase().contains(kw) ||
                it.purpose.lowercase().contains(kw)
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth(0.94f)
                .clip(RoundedCornerShape(18.dp))
                .background(sem.raisedBg)
                .padding(16.dp)
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text("商户自动分类记忆", style = PulseType.titleSmall, color = sem.textPrimary)
                        Text(
                            text = "下次自动记账命中商户关键词时将直接套用分类与默认用途",
                            style = PulseType.caption,
                            color = sem.textMuted,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Spacer(Modifier.width(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            modifier = Modifier
                                .height(30.dp)
                                .clip(RoundedCornerShape(8.dp))
                                .background(sem.selectedBg)
                                .clickable {
                                    isCreatingNew = true
                                    editingItem = MerchantMemoryItem(merchantKey = "", category = "餐饮", purpose = "")
                                }
                                .padding(horizontal = 10.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text("+ 新增", style = PulseType.caption, color = sem.onAccentContainer, fontWeight = FontWeight.SemiBold)
                        }
                        Text(
                            text = "关闭",
                            style = PulseType.tab,
                            color = sem.textMuted,
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .clickable(onClick = onDismiss)
                                .padding(horizontal = 6.dp, vertical = 4.dp)
                        )
                    }
                }

                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    placeholder = { Text("筛选商户名、分类或默认用途...", style = PulseType.meta) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                if (!isLoading && errorMsg == null) {
                    Text(
                        text = "共 ${items.size} 条记忆${if (query.isNotBlank()) " · 筛选命中 ${visibleItems.size} 条" else ""}",
                        style = PulseType.caption,
                        color = sem.textMuted
                    )
                }

                when {
                    isLoading -> {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(140.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            CircularProgressIndicator(strokeWidth = 2.dp)
                        }
                    }
                    errorMsg != null -> {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 18.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text("加载失败：$errorMsg", style = PulseType.meta, color = sem.dangerText)
                            TextButton(onClick = { reloadKey++ }) {
                                Text("重试")
                            }
                        }
                    }
                    visibleItems.isEmpty() -> {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 28.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = if (items.isEmpty()) "暂无自动分类记忆，编辑账单分类后会自动学习" else "没有匹配的商户记忆",
                                style = PulseType.meta,
                                color = sem.textMuted
                            )
                        }
                    }
                    else -> {
                        LazyColumn(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(max = 400.dp)
                        ) {
                            itemsIndexed(visibleItems, key = { _, it -> it.merchantKey }) { idx, mem ->
                                if (idx > 0) PulseInsetDivider(start = 0.dp)
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable {
                                            isCreatingNew = false
                                            editingItem = mem
                                        }
                                        .padding(vertical = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    PulseCategoryTile(category = mem.category, isIncome = false)
                                    Spacer(Modifier.width(10.dp))
                                    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                                        ) {
                                            Text(
                                                text = mem.merchantKey,
                                                style = PulseType.rowTitle,
                                                color = sem.textPrimary,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                                modifier = Modifier.weight(1f, fill = false)
                                            )
                                            PulseStatusPill(text = "命中 ${mem.hitCount} 次", tone = PulsePillTone.Neutral)
                                        }
                                        val subText = if (mem.purpose.isNotBlank()) {
                                            "${mem.category} · 默认用途：${mem.purpose}"
                                        } else {
                                            "${mem.category} · 未设默认用途"
                                        }
                                        Text(
                                            text = subText,
                                            style = PulseType.caption,
                                            color = sem.textMuted,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                    Spacer(Modifier.width(6.dp))
                                    Text(
                                        text = "删除",
                                        style = PulseType.caption,
                                        color = sem.dangerText,
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(8.dp))
                                            .border(BorderStroke(0.75.dp, sem.dangerText.copy(alpha = 0.3f)), RoundedCornerShape(8.dp))
                                            .clickable {
                                                scope.launch(Dispatchers.IO) {
                                                    val ok = BackendClient(prefs).deleteMerchantMemory(mem.merchantKey)
                                                    db.deleteMerchantMemory(mem.merchantKey)
                                                    withContext(Dispatchers.Main) {
                                                        if (ok) {
                                                            items = items.filterNot { it.merchantKey == mem.merchantKey }
                                                            Toast.makeText(context, "已删除「${mem.merchantKey}」记忆", Toast.LENGTH_SHORT).show()
                                                        } else {
                                                            Toast.makeText(context, "云端删除失败，请检查网络", Toast.LENGTH_SHORT).show()
                                                        }
                                                    }
                                                }
                                            }
                                            .padding(horizontal = 8.dp, vertical = 5.dp)
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    editingItem?.let { current ->
        var keyInput by remember(current) { mutableStateOf(current.merchantKey) }
        var catInput by remember(current) { mutableStateOf(current.category.ifBlank { "其他" }) }
        var purposeInput by remember(current) { mutableStateOf(current.purpose) }
        var saving by remember(current) { mutableStateOf(false) }

        AlertDialog(
            onDismissRequest = { if (!saving) editingItem = null },
            title = { Text(if (isCreatingNew) "新增商户分类记忆" else "编辑商户分类记忆") },
            text = {
                Column(
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    OutlinedTextField(
                        value = keyInput,
                        onValueChange = { if (isCreatingNew) keyInput = it },
                        enabled = isCreatingNew,
                        label = { Text("商户关键词（至少 2 字）") },
                        placeholder = { Text("如：瑞幸咖啡 / 京东超市") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Text("自动归入分类", style = PulseType.label, color = sem.textMuted)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        LocalClassifier.CATEGORIES.forEach { cat ->
                            FilterChip(
                                selected = catInput == cat,
                                onClick = { catInput = cat },
                                label = { Text(cat, fontSize = 12.sp) }
                            )
                        }
                    }
                    OutlinedTextField(
                        value = purposeInput,
                        onValueChange = { purposeInput = it },
                        label = { Text("默认消费用途（可选）") },
                        placeholder = { Text("留空则保留原商户名作为用途") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                Button(
                    enabled = !saving && keyInput.trim().length >= 2,
                    onClick = {
                        val k = keyInput.trim().lowercase()
                        val c = catInput.trim().ifEmpty { "其他" }
                        val p = purposeInput.trim()
                        saving = true
                        scope.launch(Dispatchers.IO) {
                            val ok = BackendClient(prefs).upsertMerchantMemory(k, c, p)
                            if (ok) {
                                db.setMerchantMemory(k, c, p)
                            }
                            withContext(Dispatchers.Main) {
                                saving = false
                                if (ok) {
                                    editingItem = null
                                    Toast.makeText(context, "已同步商户记忆：$k -> $c", Toast.LENGTH_SHORT).show()
                                    reloadKey++
                                } else {
                                    Toast.makeText(context, "保存失败，请检查网络连接", Toast.LENGTH_SHORT).show()
                                }
                            }
                        }
                    }
                ) {
                    Text(if (saving) "保存中..." else "保存")
                }
            },
            dismissButton = {
                TextButton(enabled = !saving, onClick = { editingItem = null }) {
                    Text("取消")
                }
            }
        )
    }
}
