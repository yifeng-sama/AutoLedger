package com.autoledger.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.autoledger.data.PickupCodeItem
import com.autoledger.parser.PickupCodeParser
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

private fun copyPickupCode(context: Context, code: String) {
    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
    cm.setPrimaryClip(ClipData.newPlainText("取件码", code))
    Toast.makeText(context, "已复制取件码：$code", Toast.LENGTH_SHORT).show()
}

private fun fmtPickupTime(tsMs: Long): String {
    if (tsMs <= 0L) return ""
    val now = Calendar.getInstance()
    val cal = Calendar.getInstance().apply { timeInMillis = tsMs }
    val sameYear = now.get(Calendar.YEAR) == cal.get(Calendar.YEAR)
    val sameDay = sameYear && now.get(Calendar.DAY_OF_YEAR) == cal.get(Calendar.DAY_OF_YEAR)
    val yesterday = Calendar.getInstance().apply { add(Calendar.DAY_OF_YEAR, -1) }
    val isYesterday = yesterday.get(Calendar.YEAR) == cal.get(Calendar.YEAR) &&
        yesterday.get(Calendar.DAY_OF_YEAR) == cal.get(Calendar.DAY_OF_YEAR)
    val hm = SimpleDateFormat("HH:mm", Locale.US).format(Date(tsMs))
    return when {
        sameDay -> "今天 $hm"
        isYesterday -> "昨天 $hm"
        sameYear -> SimpleDateFormat("MM-dd HH:mm", Locale.US).format(Date(tsMs))
        else -> SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date(tsMs))
    }
}

/**
 * 首页置顶「快递取件码」卡片：
 * - 有未取快递时直接展开在首页最上方，一打开 App 即可看到大号取件码、驿站位置与「未取 | 已取」双向开关；
 * - 点击取件码即可一键复制；点击卡片左侧详情可查看短信原文或删除；
 * - 全部取完时自动收拢为单行轻量状态条，随时可展开「已取」撤回误点或手动补录/粘贴短信识别。
 */
@Composable
fun HomePickupCodesCard(
    items: List<PickupCodeItem>,
    onTogglePicked: (PickupCodeItem, Boolean) -> Unit,
    onClickAdd: () -> Unit,
    onClickDetail: (PickupCodeItem) -> Unit,
    onClearPicked: () -> Unit
) {
    val context = LocalContext.current
    val sem = LocalLedgerColors.current
    val unpicked = remember(items) { items.filter { !it.isPicked } }
    val picked = remember(items) { items.filter { it.isPicked } }
    var showPickedList by remember { mutableStateOf(false) }

    PulseGroupedSurface {
        Column(modifier = Modifier.fillMaxWidth()) {
            // 顶部栏
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = if (unpicked.isEmpty()) 11.dp else 12.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    SeverityGlyph(
                        level = if (unpicked.isNotEmpty()) LedgerSeverity.Watch else LedgerSeverity.Ok,
                        glyphSize = 8.dp
                    )
                    Text(
                        text = if (unpicked.isNotEmpty()) "待取快递" else "快递取件码",
                        style = if (unpicked.isNotEmpty()) PulseType.titleSmall else PulseType.label,
                        color = if (unpicked.isNotEmpty()) sem.textPrimary else sem.textSecondary,
                        maxLines = 1,
                        softWrap = false
                    )
                    if (unpicked.isNotEmpty()) {
                        PulseStatusPill(
                            text = "${unpicked.size} 件未取",
                            tone = PulsePillTone.Warn
                        )
                    } else {
                        Text(
                            text = "暂无待取",
                            style = PulseType.meta,
                            color = sem.textMuted,
                            maxLines = 1,
                            softWrap = false
                        )
                    }
                }

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    if (picked.isNotEmpty()) {
                        Text(
                            text = if (showPickedList) "收起已取 (${picked.size})" else "已取 ${picked.size}",
                            style = PulseType.label,
                            color = sem.textMuted,
                            modifier = Modifier
                                .clip(RoundedCornerShape(6.dp))
                                .clickable { showPickedList = !showPickedList }
                                .padding(horizontal = 4.dp, vertical = 2.dp),
                            maxLines = 1,
                            softWrap = false
                        )
                    }
                    Text(
                        text = "+ 记取件码",
                        style = PulseType.label,
                        color = sem.accent,
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .clickable(onClick = onClickAdd)
                            .padding(horizontal = 4.dp, vertical = 2.dp),
                        maxLines = 1,
                        softWrap = false
                    )
                }
            }

            // 未取件列表（直接展示，一打开 App 就能看到！）
            unpicked.forEachIndexed { idx, item ->
                if (idx == 0) {
                    PulseInsetDivider(start = 14.dp)
                } else {
                    PulseInsetDivider(start = 14.dp)
                }
                PickupCodeRow(
                    item = item,
                    onCopyCode = { copyPickupCode(context, item.code) },
                    onOpenDetail = { onClickDetail(item) },
                    onTogglePicked = { nextPicked -> onTogglePicked(item, nextPicked) }
                )
            }

            // 展开后的「已取」记录（苹果临界弹簧展开，支持随时切回「未取」防误点，也可一键清空）
            PulseExpandableContent(visible = showPickedList && picked.isNotEmpty()) {
                PulseInsetDivider(start = 14.dp)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(sem.subCardBg.copy(alpha = 0.55f))
                        .padding(horizontal = 14.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "最近已取（点「未取」可撤销）",
                        style = PulseType.meta,
                        color = sem.textMuted
                    )
                    Text(
                        text = "清空已取",
                        style = PulseType.meta,
                        color = sem.dangerText,
                        modifier = Modifier
                            .clip(RoundedCornerShape(4.dp))
                            .clickable(onClick = onClearPicked)
                            .padding(horizontal = 4.dp, vertical = 2.dp)
                    )
                }
                picked.take(12).forEachIndexed { idx, item ->
                    if (idx > 0) PulseInsetDivider(start = 14.dp)
                    PickupCodeRow(
                        item = item,
                        onCopyCode = { copyPickupCode(context, item.code) },
                        onOpenDetail = { onClickDetail(item) },
                        onTogglePicked = { nextPicked -> onTogglePicked(item, nextPicked) }
                    )
                }
            }
        }
    }
}

@Composable
private fun PickupCodeRow(
    item: PickupCodeItem,
    onCopyCode: () -> Unit,
    onOpenDetail: () -> Unit,
    onTogglePicked: (Boolean) -> Unit
) {
    val sem = LocalLedgerColors.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onOpenDetail)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(end = 10.dp),
            verticalArrangement = Arrangement.spacedBy(3.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text(
                    text = item.code,
                    style = PulseType.amountLarge.copy(
                        fontSize = if (item.isPicked) 17.sp else 21.sp,
                        fontWeight = FontWeight.Bold,
                        textDecoration = if (item.isPicked) TextDecoration.LineThrough else TextDecoration.None
                    ),
                    color = if (item.isPicked) sem.textMuted else sem.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .clickable(onClick = onCopyCode)
                )
                if (!item.isPicked && item.carrier.isNotBlank()) {
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(5.dp))
                            .background(sem.subCardBg)
                            .padding(horizontal = 6.dp, vertical = 2.dp)
                    ) {
                        Text(
                            text = item.carrier.take(6),
                            style = PulseType.label,
                            color = sem.textSecondary,
                            maxLines = 1,
                            softWrap = false
                        )
                    }
                }
            }
            val meta = buildList {
                val loc = item.station.ifBlank { item.carrier }.ifBlank { "快递驿站" }
                add(loc)
                val t = fmtPickupTime(item.receivedAt)
                if (t.isNotBlank()) add(t)
                if (item.note.isNotBlank()) add(item.note)
                if (item.pendingSync) add("本机暂存")
            }.joinToString(" · ")
            Text(
                text = meta,
                style = PulseType.meta,
                color = sem.textMuted,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        }

        // 用户指定的直观双按钮：「未取 | 已取」
        PulseSegmentedToggle(
            options = listOf("未取", "已取"),
            selected = if (item.isPicked) 1 else 0,
            onSelect = { idx ->
                val nextPicked = idx == 1
                if (nextPicked != item.isPicked) {
                    onTogglePicked(nextPicked)
                }
            },
            selectedColors = listOf(sem.textPrimary, sem.successText)
        )
    }
}

@Composable
fun PickupCodeDetailDialog(
    item: PickupCodeItem,
    onDismiss: () -> Unit,
    onTogglePicked: (Boolean) -> Unit,
    onDelete: () -> Unit
) {
    val context = LocalContext.current
    val sem = LocalLedgerColors.current
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = item.code,
                    style = PulseType.amountLarge,
                    color = sem.textPrimary
                )
                PulseStatusPill(
                    text = if (item.isPicked) "已取" else "未取",
                    tone = if (item.isPicked) PulsePillTone.Ok else PulsePillTone.Warn
                )
            }
        },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (item.carrier.isNotBlank()) {
                    Text("快递/驿站品牌：${item.carrier}", style = PulseType.body, color = sem.textSecondary)
                }
                if (item.station.isNotBlank()) {
                    Text("取件地点：${item.station}", style = PulseType.body, color = sem.textPrimary)
                }
                if (item.receivedAt > 0L) {
                    Text("到达时间：${fmtPickupTime(item.receivedAt)}", style = PulseType.meta, color = sem.textMuted)
                }
                if (item.isPicked && item.pickedAt > 0L) {
                    Text("已取时间：${fmtPickupTime(item.pickedAt)}", style = PulseType.meta, color = sem.successText)
                }
                if (item.sourceDevice.isNotBlank()) {
                    Text("捕获设备：${item.sourceDevice}", style = PulseType.meta, color = sem.textMuted)
                }
                if (item.note.isNotBlank()) {
                    Text("备注：${item.note}", style = PulseType.body, color = sem.textSecondary)
                }
                if (item.rawText.isNotBlank()) {
                    Spacer(Modifier.height(2.dp))
                    Text("短信原文", style = PulseType.label, color = sem.textMuted)
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(sem.subCardBg)
                            .padding(10.dp)
                    ) {
                        Text(item.rawText, style = PulseType.meta, color = sem.textSecondary)
                    }
                }
                Spacer(Modifier.height(4.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedButton(
                        onClick = { copyPickupCode(context, item.code) },
                        modifier = Modifier.weight(1f)
                    ) {
                        Text("复制取件码")
                    }
                    Button(
                        onClick = {
                            onTogglePicked(!item.isPicked)
                            onDismiss()
                        },
                        modifier = Modifier.weight(1f)
                    ) {
                        Text(if (item.isPicked) "切回未取" else "标记已取")
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("关闭") }
        },
        dismissButton = {
            TextButton(onClick = {
                onDelete()
                onDismiss()
            }) {
                Text("删除", color = sem.dangerText)
            }
        }
    )
}

@Composable
fun PickupCodeAddDialog(
    initialCode: String = "",
    initialStation: String = "",
    initialCarrier: String = "",
    initialRawText: String = "",
    headerBanner: (@Composable () -> Unit)? = null,
    onDismiss: () -> Unit,
    onConfirm: (code: String, station: String, carrier: String, rawText: String, note: String) -> Unit
) {
    val context = LocalContext.current
    val sem = LocalLedgerColors.current
    var smsPaste by remember(initialRawText) { mutableStateOf(initialRawText) }
    var code by remember(initialCode) { mutableStateOf(initialCode) }
    var station by remember(initialStation) { mutableStateOf(initialStation) }
    var carrier by remember(initialCarrier) { mutableStateOf(initialCarrier) }
    var note by remember { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (initialCode.isNotBlank()) "确认截图取件码" else "手动记录取件码", style = PulseType.titleSmall) },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                headerBanner?.invoke()
                OutlinedTextField(
                    value = smsPaste,
                    onValueChange = { smsPaste = it },
                    label = { Text("粘贴取件短信自动提取（选填）") },
                    placeholder = { Text("如：【菜鸟驿站】凭取件码12-3-4567到XX驿站领取") },
                    minLines = 2,
                    maxLines = 4,
                    modifier = Modifier.fillMaxWidth()
                )
                if (smsPaste.isNotBlank()) {
                    OutlinedButton(
                        onClick = {
                            val parsed = PickupCodeParser.parse("", smsPaste)
                            if (parsed != null) {
                                code = parsed.code
                                station = parsed.station
                                carrier = parsed.carrier
                                Toast.makeText(context, "已识别取件码：${parsed.code}", Toast.LENGTH_SHORT).show()
                            } else {
                                Toast.makeText(context, "未从文本中识别出标准取件码，请直接手动填写下方取件码", Toast.LENGTH_SHORT).show()
                            }
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("智能提取取件码与驿站")
                    }
                }
                OutlinedTextField(
                    value = code,
                    onValueChange = { code = it },
                    label = { Text("取件码（必填）") },
                    placeholder = { Text("如：12-3-4567 / 839201") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = station,
                    onValueChange = { station = it },
                    label = { Text("驿站 / 快递柜地点") },
                    placeholder = { Text("如：东门菜鸟驿站 / 丰巢快递柜") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = carrier,
                    onValueChange = { carrier = it },
                    label = { Text("快递品牌（选填）") },
                    placeholder = { Text("如：菜鸟驿站 / 丰巢 / 顺丰 / 京东") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = note,
                    onValueChange = { note = it },
                    label = { Text("备注（选填）") },
                    placeholder = { Text("如：大件 / 生鲜及时取") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Text(
                    text = "提示：手机收到含取件码的短信时也会自动记住并置顶显示在首页。",
                    style = PulseType.meta,
                    color = sem.textMuted
                )
            }
        },
        confirmButton = {
            Button(
                enabled = code.trim().isNotBlank(),
                onClick = {
                    onConfirm(
                        code.trim(),
                        station.trim(),
                        carrier.trim(),
                        smsPaste.trim(),
                        note.trim()
                    )
                }
            ) {
                Text("保存")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        }
    )
}
