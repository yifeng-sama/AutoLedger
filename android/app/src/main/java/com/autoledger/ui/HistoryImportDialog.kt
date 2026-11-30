package com.autoledger.ui

import android.content.Context
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.autoledger.data.BackendClient
import com.autoledger.data.HistoryImportBatchItem
import com.autoledger.data.HistoryImportCommitDecision
import com.autoledger.data.HistoryImportPreviewItem
import com.autoledger.data.HistoryImportPreviewResult
import com.autoledger.data.Prefs
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.chinese.ChineseTextRecognizerOptions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.coroutines.resume
import kotlin.math.abs

private fun fmtImportTime(tsMs: Long, precision: String = "minute"): String {
    if (tsMs <= 0L) return "未知时间"
    val pattern = if (precision == "day") "yyyy-MM-dd" else "yyyy-MM-dd HH:mm"
    return SimpleDateFormat(pattern, Locale.US).format(Date(tsMs))
}

private fun diffFieldLabel(key: String): String = when (key) {
    "merchant" -> "商户"
    "category" -> "分类"
    "direction" -> "收支方向"
    "payment_method" -> "支付方式"
    "occurred_at" -> "时间"
    "purpose" -> "用途"
    else -> key
}

/**
 * 针对账单列表截图优化的本地 ML Kit 中文 OCR：
 * 将同一视觉横行（Y 中心点相差 <= 28px）的左侧商户与右侧金额合并成一行并按从上到下排序，
 * 大幅提高微信账单、支付宝账单、银行明细与第三方记账 App 截图的识别准确率。
 */
private suspend fun recognizeBillScreenshotLines(context: Context, uri: Uri): List<String> =
    suspendCancellableCoroutine { cont ->
        try {
            val image = InputImage.fromFilePath(context, uri)
            val recognizer = TextRecognition.getClient(ChineseTextRecognizerOptions.Builder().build())
            recognizer.process(image)
                .addOnSuccessListener { visionText ->
                    data class BoxLine(val top: Int, val centerY: Int, val left: Int, val height: Int, val text: String)
                    val allLines = visionText.textBlocks.flatMap { block ->
                        block.lines.mapNotNull { line ->
                            val txt = line.text.trim()
                            val box = line.boundingBox
                            if (txt.isBlank()) null
                            else BoxLine(
                                top = box?.top ?: 0,
                                centerY = box?.centerY() ?: 0,
                                left = box?.left ?: 0,
                                height = (box?.height() ?: 28).coerceAtLeast(16),
                                text = txt
                            )
                        }
                    }.sortedWith(compareBy<BoxLine> { it.centerY }.thenBy { it.left })

                    val groupedRows = mutableListOf<MutableList<BoxLine>>()
                    for (ln in allLines) {
                        val lastRow = groupedRows.lastOrNull()
                        val ref = lastRow?.firstOrNull()
                        val threshold = if (ref != null) (maxOf(ref.height, ln.height) * 0.65f).toInt().coerceIn(18, 42) else 24
                        if (lastRow != null && ref != null && abs(ln.centerY - ref.centerY) <= threshold) {
                            lastRow.add(ln)
                        } else {
                            groupedRows.add(mutableListOf(ln))
                        }
                    }

                    val mergedLines = groupedRows.map { row ->
                        row.sortedBy { it.left }.joinToString(" ") { it.text }
                    }
                    if (cont.isActive) cont.resume(mergedLines)
                }
                .addOnFailureListener {
                    if (cont.isActive) cont.resume(emptyList())
                }
        } catch (_: Exception) {
            if (cont.isActive) cont.resume(emptyList())
        }
    }

@Composable
fun HistoryImportDialog(
    prefs: Prefs,
    defaultOwner: String = "me",
    custodyName: String = "亲属卡",
    onDismiss: () -> Unit,
    onImportCompleted: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val sem = LocalLedgerColors.current

    var dialogTab by remember { mutableIntStateOf(0) } // 0=导入新截图, 1=导入记录/撤回
    var selectedUris by remember { mutableStateOf<List<Uri>>(emptyList()) }
    var targetOwner by remember { mutableStateOf(defaultOwner) }
    var useLlm by remember { mutableStateOf(prefs.llmEnabled) }

    var isBusy by remember { mutableStateOf(false) }
    var progressText by remember { mutableStateOf("") }
    var errorMsg by remember { mutableStateOf<String?>(null) }

    var batches by remember { mutableStateOf<List<HistoryImportBatchItem>>(emptyList()) }
    var loadingBatches by remember { mutableStateOf(false) }
    var confirmRollbackBatch by remember { mutableStateOf<HistoryImportBatchItem?>(null) }

    var preview by remember { mutableStateOf<HistoryImportPreviewResult?>(null) }
    // itemKey -> "insert" | "overwrite" | "keep_existing" | "keep_both" | "skip"
    val decisionMap = remember { mutableStateMapOf<String, String>() }
    var filterTab by remember { mutableIntStateOf(0) } // 0=全部, 1=冲突待选, 2=新增, 3=已存在

    fun refreshBatches() {
        loadingBatches = true
        scope.launch(Dispatchers.IO) {
            val (list, err) = BackendClient(prefs).fetchHistoryImportBatches()
            withContext(Dispatchers.Main) {
                loadingBatches = false
                if (list != null) {
                    batches = list
                } else if (dialogTab == 1 && !err.isNullOrBlank()) {
                    errorMsg = err
                }
            }
        }
    }

    LaunchedEffect(Unit) {
        refreshBatches()
    }

    fun executeRollback(batch: HistoryImportBatchItem) {
        isBusy = true
        progressText = "正在撤回该批导入并还原账本..."
        errorMsg = null
        scope.launch(Dispatchers.IO) {
            val (res, err) = BackendClient(prefs).rollbackHistoryImportBatch(batch.batchKey)
            withContext(Dispatchers.Main) {
                isBusy = false
                progressText = ""
                if (res != null) {
                    val msg = buildString {
                        append("已撤回导入：删除新增 ${res.deletedInserted} 笔")
                        if (res.restoredOverwritten > 0) {
                            append("，还原被覆盖记录 ${res.restoredOverwritten} 笔")
                        }
                    }
                    Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
                    onImportCompleted()
                    refreshBatches()
                } else {
                    errorMsg = err ?: "撤回导入失败"
                }
            }
        }
    }

    val pickImagesLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.GetMultipleContents()
    ) { uris ->
        if (uris.isNotEmpty()) {
            val merged = (selectedUris + uris).distinct().take(25)
            selectedUris = merged
            errorMsg = null
        }
    }

    fun startRecognizeAndCompare() {
        if (selectedUris.isEmpty()) return
        isBusy = true
        errorMsg = null
        progressText = "准备识别 ${selectedUris.size} 张截图..."
        scope.launch(Dispatchers.IO) {
            val payloads = mutableListOf<Pair<Int, List<String>>>()
            selectedUris.forEachIndexed { idx, uri ->
                withContext(Dispatchers.Main) {
                    progressText = "正在本机离线 OCR 识别第 ${idx + 1} / ${selectedUris.size} 张截图..."
                }
                val lines = withTimeoutOrNull(12_000L) {
                    recognizeBillScreenshotLines(context, uri)
                } ?: emptyList()
                payloads.add((idx + 1) to lines)
            }
            withContext(Dispatchers.Main) {
                progressText = "正在云端跨图自动去重，并与软件内现有账本比对冲突..."
            }
            val (res, err) = BackendClient(prefs).previewHistoryImport(
                screenshots = payloads,
                owner = targetOwner,
                useLlm = useLlm
            )
            withContext(Dispatchers.Main) {
                isBusy = false
                progressText = ""
                if (res != null) {
                    preview = res
                    decisionMap.clear()
                    res.items.forEach { item ->
                        decisionMap[item.itemKey] = item.defaultAction
                    }
                    // 若有冲突，默认先展示全部（也可一眼看到冲突置顶提示）
                    filterTab = if (res.conflictCount > 0) 1 else 0
                } else {
                    errorMsg = err ?: "解析失败，请确认服务器已连接且截图包含清晰账单文字"
                }
            }
        }
    }

    fun commitDecisions() {
        val curPreview = preview ?: return
        val decisions = curPreview.items.map { item ->
            val act = decisionMap[item.itemKey] ?: item.defaultAction
            HistoryImportCommitDecision(
                action = act,
                existingId = item.existing?.id,
                candidate = item.imported
            )
        }
        isBusy = true
        progressText = "正在合并写入历史账本..."
        errorMsg = null
        scope.launch(Dispatchers.IO) {
            val (res, err) = BackendClient(prefs).commitHistoryImport(
                owner = targetOwner,
                decisions = decisions
            )
            withContext(Dispatchers.Main) {
                isBusy = false
                progressText = ""
                if (res != null) {
                    Toast.makeText(
                        context,
                        "导入完成：新增 ${res.inserted} 笔，覆盖 ${res.overwritten} 笔（可随时在「导入记录」撤回）",
                        Toast.LENGTH_LONG
                    ).show()
                    onImportCompleted()
                    onDismiss()
                } else {
                    errorMsg = err ?: "提交导入失败"
                }
            }
        }
    }

    Dialog(
        onDismissRequest = { if (!isBusy) onDismiss() },
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth(0.94f)
                .fillMaxHeight(0.88f),
            shape = RoundedCornerShape(20.dp),
            color = sem.pageBg
        ) {
            Column(modifier = Modifier.fillMaxWidth().fillMaxHeight()) {
                // 顶栏
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(sem.cardBg)
                        .padding(horizontal = 16.dp, vertical = 14.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("历史账本导入与撤回", style = PulseType.titleSmall, color = sem.textPrimary)
                        Text(
                            text = when {
                                dialogTab == 1 -> "按批次无损撤回：删除新增项并完整还原被覆盖记录"
                                preview == null -> "自动跨图去重 · 冲突逐条选择保留哪个版本"
                                else -> "请核对去重与冲突项，确认后一键入库"
                            },
                            style = PulseType.meta,
                            color = sem.textMuted
                        )
                    }
                    TextButton(enabled = !isBusy, onClick = onDismiss) {
                        Text("关闭")
                    }
                }
                HorizontalDivider(color = sem.divider, thickness = 0.75.dp)

                val rollbackableCount = batches.count { it.canRollback }
                if (preview == null) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(sem.cardBg)
                            .padding(horizontal = 16.dp, vertical = 8.dp)
                    ) {
                        PulseSegmentedToggle(
                            options = listOf(
                                "导入新截图",
                                if (rollbackableCount > 0) "导入记录/撤回($rollbackableCount)" else "导入记录/撤回"
                            ),
                            selected = dialogTab,
                            onSelect = { idx ->
                                dialogTab = idx
                                errorMsg = null
                                if (idx == 1) refreshBatches()
                            },
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                    HorizontalDivider(color = sem.divider, thickness = 0.75.dp)
                }

                if (isBusy) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                        Text(progressText, style = PulseType.meta, color = sem.accent)
                    }
                }

                if (!errorMsg.isNullOrBlank()) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 8.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(sem.dangerBg)
                            .padding(10.dp)
                    ) {
                        Text(errorMsg.orEmpty(), style = PulseType.meta, color = sem.dangerText)
                    }
                }

                val curPreview = preview
                if (curPreview == null && dialogTab == 1) {
                    // === 历史导入记录与一键撤回 ===
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth()
                            .padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "共 ${batches.size} 个导入批次（${rollbackableCount} 个可撤回）",
                                style = PulseType.meta,
                                color = sem.textMuted
                            )
                            TextButton(enabled = !isBusy && !loadingBatches, onClick = ::refreshBatches) {
                                Text(if (loadingBatches) "刷新中..." else "刷新列表")
                            }
                        }

                        if (batches.isEmpty() && !loadingBatches) {
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .fillMaxWidth(),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = "暂无手动导入的历史账本批次",
                                    style = PulseType.body,
                                    color = sem.textMuted
                                )
                            }
                        } else {
                            LazyColumn(
                                modifier = Modifier
                                    .weight(1f)
                                    .fillMaxWidth(),
                                verticalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                items(batches, key = { it.batchKey }) { batch ->
                                    ImportBatchRollbackCard(
                                        batch = batch,
                                        custodyName = custodyName,
                                        enabled = !isBusy,
                                        onRequestRollback = { confirmRollbackBatch = batch }
                                    )
                                }
                            }
                        }
                    }
                } else if (curPreview == null) {
                    // === Step 1: 批量选图 ===
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth()
                            .padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(14.dp)
                    ) {
                        PulseGroupedSurface {
                            Column(
                                modifier = Modifier.fillMaxWidth().padding(14.dp),
                                verticalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Text("1. 选择多张账单截图（最多 25 张）", style = PulseType.rowTitle, color = sem.textPrimary)
                                Text(
                                    text = "支持微信账单、支付宝账单、银行明细或其他记账 App 的多张滚动截图；截图之间重叠的账单会自动去重合并。",
                                    style = PulseType.meta,
                                    color = sem.textMuted
                                )
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Button(
                                        enabled = !isBusy,
                                        onClick = { pickImagesLauncher.launch("image/*") },
                                        modifier = Modifier.weight(1f)
                                    ) {
                                        Text(if (selectedUris.isEmpty()) "从相册多选截图" else "继续追加截图 (${selectedUris.size} 张)")
                                    }
                                    if (selectedUris.isNotEmpty()) {
                                        OutlinedButton(
                                            enabled = !isBusy,
                                            onClick = { selectedUris = emptyList() }
                                        ) {
                                            Text("清空")
                                        }
                                    }
                                }
                                if (selectedUris.isNotEmpty()) {
                                    Text(
                                        text = "已选择 ${selectedUris.size} 张账单截图，点击下方按钮即可离线 OCR 识别并自动去重。",
                                        style = PulseType.label,
                                        color = sem.successText
                                    )
                                }
                            }
                        }

                        PulseGroupedSurface {
                            Column(
                                modifier = Modifier.fillMaxWidth().padding(14.dp),
                                verticalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text("导入归属账本", style = PulseType.rowTitle, color = sem.textPrimary)
                                    PulseSegmentedToggle(
                                        options = listOf("我的", custodyName.take(4)),
                                        selected = if (targetOwner == "me") 0 else 1,
                                        onSelect = { targetOwner = if (it == 0) "me" else "custody" },
                                        selectedColors = listOf(sem.textPrimary, sem.custodyText)
                                    )
                                }
                                HorizontalDivider(color = sem.divider, thickness = 0.75.dp)
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                                        Text("AI 增强结构化识别（可选）", style = PulseType.rowTitle, color = sem.textPrimary)
                                        Text(
                                            text = "若服务器配置了大模型密钥可提升复杂截图准确率；未配置时自动使用本地规则引擎",
                                            style = PulseType.meta,
                                            color = sem.textMuted
                                        )
                                    }
                                    Switch(checked = useLlm, onCheckedChange = { useLlm = it })
                                }
                            }
                        }
                    }

                    HorizontalDivider(color = sem.divider, thickness = 0.75.dp)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(sem.cardBg)
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                        horizontalArrangement = Arrangement.End
                    ) {
                        Button(
                            enabled = !isBusy && selectedUris.isNotEmpty(),
                            onClick = ::startRecognizeAndCompare,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("开始识别、跨图去重并比对冲突 (${selectedUris.size} 张)")
                        }
                    }
                } else {
                    // === Step 2: 预览去重结果与逐条冲突决策 ===
                    val filteredItems = remember(curPreview, filterTab) {
                        when (filterTab) {
                            1 -> curPreview.items.filter { it.status == "conflict" }
                            2 -> curPreview.items.filter { it.status == "new" }
                            3 -> curPreview.items.filter { it.status == "identical" }
                            else -> curPreview.items
                        }
                    }

                    val insertCnt = curPreview.items.count {
                        val a = decisionMap[it.itemKey] ?: it.defaultAction
                        a == "insert" || a == "keep_both"
                    }
                    val overwriteCnt = curPreview.items.count {
                        val a = decisionMap[it.itemKey] ?: it.defaultAction
                        a == "overwrite" || a == "use_imported"
                    }
                    val skipCnt = curPreview.items.size - insertCnt - overwriteCnt

                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        // 去重汇总条
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .background(sem.cardBg)
                                .padding(horizontal = 12.dp, vertical = 9.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "共提 ${curPreview.rawExtractedCount} 笔 · 跨图去重 ${curPreview.crossScreenshotDeduped} 笔 · 唯一 ${curPreview.totalUniqueCount} 笔",
                                style = PulseType.label,
                                color = sem.textPrimary,
                                modifier = Modifier.weight(1f)
                            )
                            Text(
                                text = "重选截图",
                                style = PulseType.label,
                                color = sem.accent,
                                modifier = Modifier.clickable(enabled = !isBusy) { preview = null }
                            )
                        }

                        // 筛选胶囊
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            val tabs = listOf(
                                0 to "全部 (${curPreview.totalUniqueCount})",
                                1 to "冲突待选 (${curPreview.conflictCount})",
                                2 to "新增 (${curPreview.newCount})",
                                3 to "已存在 (${curPreview.identicalCount})"
                            )
                            tabs.forEach { (idx, label) ->
                                val selected = filterTab == idx
                                val isConflictTab = idx == 1 && curPreview.conflictCount > 0
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(10.dp))
                                        .background(
                                            when {
                                                selected && isConflictTab -> sem.warnText
                                                selected -> sem.accent
                                                isConflictTab -> sem.warnBg
                                                else -> sem.cardBg
                                            }
                                        )
                                        .clickable { filterTab = idx }
                                        .padding(horizontal = 10.dp, vertical = 6.dp)
                                ) {
                                    Text(
                                        text = label,
                                        style = PulseType.label,
                                        color = when {
                                            selected -> sem.onAccent
                                            isConflictTab -> sem.warnText
                                            else -> sem.textSecondary
                                        },
                                        maxLines = 1,
                                        softWrap = false
                                    )
                                }
                            }
                        }

                        // 若有冲突，提供一键批量决策按钮
                        if (curPreview.conflictCount > 0) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text("冲突批处理：", style = PulseType.meta, color = sem.warnText)
                                Text(
                                    text = "全部保留软件版",
                                    style = PulseType.label,
                                    color = sem.textSecondary,
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(6.dp))
                                        .background(sem.cardBg)
                                        .clickable {
                                            curPreview.items.filter { it.status == "conflict" }.forEach {
                                                decisionMap[it.itemKey] = "keep_existing"
                                            }
                                        }
                                        .padding(horizontal = 8.dp, vertical = 4.dp)
                                )
                                Text(
                                    text = "全部用新导入覆盖",
                                    style = PulseType.label,
                                    color = sem.accent,
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(6.dp))
                                        .background(sem.selectedBg)
                                        .clickable {
                                            curPreview.items.filter { it.status == "conflict" }.forEach {
                                                decisionMap[it.itemKey] = "overwrite"
                                            }
                                        }
                                        .padding(horizontal = 8.dp, vertical = 4.dp)
                                )
                            }
                        }
                    }

                    if (filteredItems.isEmpty()) {
                        Box(
                            modifier = Modifier.weight(1f).fillMaxWidth(),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = if (curPreview.items.isEmpty()) "未从截图中识别到有效账单，请尝试更清晰的账单列表截图" else "当前分组下暂无记录",
                                style = PulseType.body,
                                color = sem.textMuted
                            )
                        }
                    } else {
                        LazyColumn(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxWidth()
                                .padding(horizontal = 14.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            items(filteredItems, key = { it.itemKey }) { item ->
                                val curAction = decisionMap[item.itemKey] ?: item.defaultAction
                                if (item.status == "conflict" && item.existing != null) {
                                    HistoryConflictCard(
                                        item = item,
                                        selectedAction = curAction,
                                        onSelectAction = { decisionMap[item.itemKey] = it }
                                    )
                                } else {
                                    HistorySimpleImportCard(
                                        item = item,
                                        checked = curAction == "insert",
                                        onToggle = { checked ->
                                            decisionMap[item.itemKey] = if (checked) "insert" else "skip"
                                        }
                                    )
                                }
                            }
                            item { Spacer(Modifier.height(10.dp)) }
                        }
                    }

                    HorizontalDivider(color = sem.divider, thickness = 0.75.dp)
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(sem.cardBg)
                            .padding(horizontal = 16.dp, vertical = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = "本次将：新增 $insertCnt 笔 · 覆盖更新 $overwriteCnt 笔 · 跳过 $skipCnt 笔",
                            style = PulseType.meta,
                            color = sem.textSecondary
                        )
                        Button(
                            enabled = !isBusy && (insertCnt > 0 || overwriteCnt > 0),
                            onClick = ::commitDecisions,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("确认合并导入历史账本")
                        }
                    }
                }
            }
        }
    }

    val pendingRb = confirmRollbackBatch
    if (pendingRb != null) {
        AlertDialog(
            onDismissRequest = { confirmRollbackBatch = null },
            title = { Text("确认撤回该批手动导入？") },
            text = {
                val detail = buildString {
                    append("导入时间：${fmtImportTime(pendingRb.createdAt)}\n")
                    if (pendingRb.activeInsertedCount > 0) {
                        append("• 将删除本次新增的 ${pendingRb.activeInsertedCount} 笔账单\n")
                    }
                    if (pendingRb.overwrittenCount > 0) {
                        append("• 将把本次覆盖的 ${pendingRb.overwrittenCount} 笔旧账单完整还原为导入前原貌\n")
                    }
                    if (pendingRb.sampleMerchants.isNotEmpty()) {
                        append("涉及商户：${pendingRb.sampleMerchants.joinToString("、")}\n")
                    }
                    append("\n不会影响其他自动记账或手动单笔记账记录。")
                }
                Text(detail, style = PulseType.body)
            },
            confirmButton = {
                Button(
                    colors = ButtonDefaults.buttonColors(
                        containerColor = sem.dangerText,
                        contentColor = sem.cardBg
                    ),
                    onClick = {
                        confirmRollbackBatch = null
                        executeRollback(pendingRb)
                    }
                ) {
                    Text("确认撤回")
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmRollbackBatch = null }) {
                    Text("取消")
                }
            }
        )
    }
}

@Composable
private fun ImportBatchRollbackCard(
    batch: HistoryImportBatchItem,
    custodyName: String,
    enabled: Boolean,
    onRequestRollback: () -> Unit
) {
    val sem = LocalLedgerColors.current
    val ownerLabel = if (batch.owner == "custody") custodyName.take(6) else "我的账本"

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(sem.cardBg)
            .border(
                width = 0.75.dp,
                color = if (batch.canRollback) sem.divider else sem.divider.copy(alpha = 0.5f),
                shape = RoundedCornerShape(14.dp)
            )
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text(
                    text = fmtImportTime(batch.createdAt),
                    style = PulseType.rowTitle,
                    color = if (batch.isReverted) sem.textMuted else sem.textPrimary
                )
                PulseStatusPill(
                    text = ownerLabel,
                    tone = if (batch.owner == "custody") PulsePillTone.Shared else PulsePillTone.Neutral
                )
                if (batch.isLegacy) {
                    PulseStatusPill(text = "历史批次", tone = PulsePillTone.Warn)
                }
            }
            if (batch.isReverted) {
                PulseStatusPill(text = "已撤回", tone = PulsePillTone.Neutral)
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            val stats = buildList {
                if (batch.insertedCount > 0) add("新增 ${batch.insertedCount} 笔")
                if (batch.overwrittenCount > 0) add("覆盖 ${batch.overwrittenCount} 笔")
                if (batch.skippedCount > 0) add("跳过 ${batch.skippedCount} 笔")
            }.joinToString(" · ").ifBlank { "无写入变更" }
            Text(
                text = stats,
                style = PulseType.meta,
                color = sem.textSecondary
            )
            if (batch.totalAmountCents > 0L) {
                PulseAmountText(
                    cents = batch.totalAmountCents,
                    style = PulseType.rowAmount,
                    color = if (batch.isReverted) sem.textMuted else sem.textPrimary
                )
            }
        }

        if (batch.sampleMerchants.isNotEmpty()) {
            Text(
                text = "商户：${batch.sampleMerchants.joinToString("、")}${if (batch.insertedCount + batch.overwrittenCount > batch.sampleMerchants.size) " 等" else ""}",
                style = PulseType.meta,
                color = sem.textMuted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }

        if (batch.canRollback) {
            OutlinedButton(
                enabled = enabled,
                onClick = onRequestRollback,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text("一键撤回此批导入", color = sem.dangerText)
            }
        } else if (batch.isReverted && batch.revertedAt > 0L) {
            Text(
                text = "已于 ${fmtImportTime(batch.revertedAt)} 撤回还原",
                style = PulseType.meta,
                color = sem.textMuted
            )
        }
    }
}

@Composable
private fun HistoryConflictCard(
    item: HistoryImportPreviewItem,
    selectedAction: String,
    onSelectAction: (String) -> Unit
) {
    val sem = LocalLedgerColors.current
    val ex = item.existing ?: return
    val imp = item.imported
    val diffLabel = item.diffFields.map(::diffFieldLabel).joinToString(" / ").ifBlank { "信息有差异" }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(sem.cardBg)
            .border(1.dp, sem.warnText.copy(alpha = 0.55f), RoundedCornerShape(14.dp))
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                PulseStatusPill(text = "存在冲突", tone = PulsePillTone.Warn)
                Text("差异：$diffLabel", style = PulseType.meta, color = sem.warnText)
            }
            PulseAmountText(
                cents = imp.amountCents,
                style = PulseType.rowAmount,
                color = sem.textPrimary,
                signed = imp.direction == "income"
            )
        }

        // 版本 A：软件内现有版本
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(10.dp))
                .background(if (selectedAction == "keep_existing") sem.selectedBg else sem.subCardBg)
                .padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Text("软件现有版本", style = PulseType.label, color = sem.textSecondary)
            Text(
                text = "${ex.merchant} · ${ex.category}" + if (ex.purpose.isNotBlank()) " · ${ex.purpose}" else "",
                style = PulseType.rowTitle,
                color = sem.textPrimary,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = "${fmtImportTime(ex.occurredAt)} · ${ex.paymentMethod.ifBlank { ex.channel }}",
                style = PulseType.meta,
                color = sem.textMuted
            )
        }

        // 版本 B：截图新导入版本
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(10.dp))
                .background(if (selectedAction == "overwrite" || selectedAction == "use_imported") sem.selectedBg else sem.subCardBg)
                .padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            val srcDesc = if (imp.sourceImages.isNotEmpty()) "（图${imp.sourceImages.joinToString("/")}）" else ""
            Text("截图新导入版本$srcDesc", style = PulseType.label, color = sem.accent)
            Text(
                text = "${imp.merchant} · ${imp.category}" + if (imp.purpose.isNotBlank()) " · ${imp.purpose}" else "",
                style = PulseType.rowTitle,
                color = sem.textPrimary,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = "${fmtImportTime(imp.occurredAt, imp.timePrecision)} · ${imp.paymentMethod.ifBlank { imp.channel }}",
                style = PulseType.meta,
                color = sem.textMuted
            )
        }

        // 三选一决策按钮：保留软件现有 | 用新导入覆盖 | 两者都保留
        val choiceIdx = when (selectedAction) {
            "overwrite", "use_imported" -> 1
            "keep_both" -> 2
            else -> 0
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            listOf(
                Triple(0, "keep_existing", "保留软件版"),
                Triple(1, "overwrite", "用新导入覆盖"),
                Triple(2, "keep_both", "两者都保留")
            ).forEach { (idx, act, label) ->
                val active = choiceIdx == idx
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(9.dp))
                        .background(if (active) sem.accent else sem.subCardBg)
                        .clickable { onSelectAction(act) }
                        .padding(vertical = 8.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = label,
                        style = PulseType.label.copy(fontSize = 11.sp, fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium),
                        color = if (active) sem.onAccent else sem.textSecondary,
                        maxLines = 1,
                        softWrap = false
                    )
                }
            }
        }
    }
}

@Composable
private fun HistorySimpleImportCard(
    item: HistoryImportPreviewItem,
    checked: Boolean,
    onToggle: (Boolean) -> Unit
) {
    val sem = LocalLedgerColors.current
    val imp = item.imported
    val isIdentical = item.status == "identical"
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(sem.cardBg)
            .clickable { onToggle(!checked) }
            .padding(horizontal = 10.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Checkbox(checked = checked, onCheckedChange = onToggle)
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text(
                    text = imp.merchant,
                    style = PulseType.rowTitle,
                    color = if (isIdentical && !checked) sem.textMuted else sem.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false)
                )
                if (isIdentical) {
                    PulseStatusPill(text = "已有相同", tone = PulsePillTone.Neutral)
                } else if (imp.mergedCount > 1) {
                    PulseStatusPill(text = "已去重×${imp.mergedCount}", tone = PulsePillTone.Ok)
                }
            }
            val meta = buildList {
                add(imp.category)
                add(fmtImportTime(imp.occurredAt, imp.timePrecision))
                if (imp.sourceImages.isNotEmpty()) add("图${imp.sourceImages.joinToString("/")}")
            }.joinToString(" · ")
            Text(
                text = meta,
                style = PulseType.meta,
                color = sem.textMuted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        Spacer(Modifier.width(4.dp))
        PulseAmountText(
            cents = imp.amountCents,
            style = PulseType.rowAmount,
            color = if (isIdentical && !checked) sem.textMuted else sem.textPrimary,
            signed = imp.direction == "income"
        )
    }
}
