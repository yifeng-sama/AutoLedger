package com.autoledger.ui

import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.autoledger.data.AaSplitCalculator
import com.autoledger.data.BackendClient
import com.autoledger.data.CourseItem
import com.autoledger.data.HistoryImportCommitDecision
import com.autoledger.data.HistoryImportPreviewResult
import com.autoledger.data.LedgerDbHelper
import com.autoledger.data.LocalTransaction
import com.autoledger.data.Prefs
import com.autoledger.data.ScheduleCalculator
import com.autoledger.data.StudyMemoItem
import com.autoledger.data.SyncState
import com.autoledger.parser.LocalClassifier
import com.autoledger.parser.PickupCodeParser
import com.autoledger.parser.SmartPickupDraft
import com.autoledger.parser.SmartScreenshotClassifier
import com.autoledger.parser.SmartScreenshotScene
import com.autoledger.parser.SubscriptionOcrParser
import com.autoledger.service.SyncWorker
import com.autoledger.widget.CourseLedgerWidgetProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.UUID
import kotlin.math.roundToLong

enum class UnifiedScanMode(val label: String) {
    AUTO("自动识别"),
    LEDGER("账单流水"),
    SCHEDULE("课表与考试"),
    SUBSCRIPTION("会员订阅"),
    PICKUP("快递取件码")
}

private fun isLikelyScheduleText(ocrLines: List<String>): Boolean {
    if (ocrLines.isEmpty()) return false
    val ocrFull = ocrLines.joinToString("\n")
    val hasStrongScheduleHints = ocrFull.contains("课表") ||
        (Regex("第\\s*\\d{1,2}\\s*周").containsMatchIn(ocrFull) &&
            (ocrFull.contains("周一") || ocrFull.contains("星期一") || ocrFull.contains("节"))) ||
        ocrFull.contains("教务") ||
        (ocrFull.contains("考场") && (ocrFull.contains("座位") || ocrFull.contains("考试")))
    val hasStrongPaymentHints = ocrFull.contains("支付成功") ||
        ocrFull.contains("微信支付") ||
        ocrFull.contains("支付宝") ||
        ocrFull.contains("账户余额") ||
        ocrFull.contains("￥") ||
        ocrFull.contains("¥")
    return hasStrongScheduleHints && !hasStrongPaymentHints
}

/**
 * 统一截图智能识别工作台：
 * 收拢系统分享（单图/多图）、账本流水导入、课表/考试排版、会员订阅识图与快递取件码提取为单一三层交互工作台。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun UnifiedScreenshotHubSheet(
    prefs: Prefs,
    db: LedgerDbHelper,
    defaultOwner: String = "me",
    custodyName: String = "亲属卡",
    initialUris: List<Uri> = emptyList(),
    initialMode: UnifiedScanMode = UnifiedScanMode.AUTO,
    autoStart: Boolean = false,
    onDismiss: () -> Unit,
    onCompleted: (refreshSchedule: Boolean, refreshPickups: Boolean) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val sem = LocalLedgerColors.current
    val client = remember(prefs) { BackendClient(prefs) }
    val maxDialogHeight = (LocalConfiguration.current.screenHeightDp * 0.90f).dp.coerceAtLeast(460.dp)

    var selectedUris by remember(initialUris) { mutableStateOf(initialUris.distinct().take(25)) }
    var selectedMode by remember(initialMode) { mutableStateOf(initialMode) }
    var resolvedMode by remember(initialMode) {
        mutableStateOf(if (initialMode == UnifiedScanMode.AUTO) UnifiedScanMode.LEDGER else initialMode)
    }

    var scanJob by remember { mutableStateOf<Job?>(null) }
    var isScanning by remember { mutableStateOf(false) }
    var isCommitting by remember { mutableStateOf(false) }
    var progressText by remember { mutableStateOf("") }
    var errorMsg by remember { mutableStateOf<String?>(null) }
    var statusTip by remember { mutableStateOf<String?>(null) }

    val ocrCache = remember { mutableMapOf<Uri, List<String>>() }
    val b64Cache = remember { mutableMapOf<Uri, String>() }

    // --- 1. 账单流水状态（支持单笔快速确认 & 多图批量去重对比） ---
    var ledgerSubMode by remember { mutableStateOf("auto") } // single | batch | auto
    var singleDirection by remember { mutableStateOf("expense") }
    var singleAmountText by remember { mutableStateOf("") }
    var singleMerchant by remember { mutableStateOf("") }
    var singlePurpose by remember { mutableStateOf("") }
    var singleCategory by remember { mutableStateOf("餐饮") }
    var singleOwner by remember { mutableStateOf(defaultOwner) }
    var singlePaymentMethod by remember { mutableStateOf("") }
    var singleChannel by remember { mutableStateOf("manual") }
    var singleOccurredAtMs by remember { mutableStateOf(0L) }
    var singleMarkAa by remember { mutableStateOf(false) }
    var singleAaPeople by remember { mutableIntStateOf(2) }
    var singleAaIncludeSelf by remember { mutableStateOf(true) }
    var singleAaAmtText by remember { mutableStateOf("") }
    var singleAaManualEdit by remember { mutableStateOf(false) }
    var singleAaNote by remember { mutableStateOf("") }

    var batchOwner by remember { mutableStateOf(defaultOwner) }
    var batchUseLlm by remember { mutableStateOf(prefs.llmEnabled || prefs.llmApiKey.isNotBlank()) }
    var batchPreview by remember { mutableStateOf<HistoryImportPreviewResult?>(null) }
    val batchDecisions = remember { mutableStateMapOf<String, String>() }
    var batchFilterTab by remember { mutableIntStateOf(0) } // 0=全部, 1=冲突, 2=新增

    // --- 2. 课表与考试状态 ---
    var scheduleHint by remember { mutableStateOf("timetable") } // timetable | weekly_only | exam
    var autoDetectShotWeek by remember { mutableStateOf(true) }
    var manualTargetWeek by remember { mutableIntStateOf(1) }
    var replaceOldCourses by remember { mutableStateOf(false) }
    var parsedCourses by remember { mutableStateOf<List<CourseItem>>(emptyList()) }
    var parsedMemos by remember { mutableStateOf<List<StudyMemoItem>>(emptyList()) }
    var selectedCourseIdx by remember { mutableStateOf<Set<Int>>(emptySet()) }
    var selectedMemoIdx by remember { mutableStateOf<Set<Int>>(emptySet()) }
    var scheduleTermName by remember { mutableStateOf("") }

    // --- 3. 会员订阅状态 ---
    var subDrafts by remember { mutableStateOf<List<SubscriptionDraft>>(emptyList()) }
    var selectedSubIdx by remember { mutableStateOf<Set<Int>>(emptySet()) }

    // --- 4. 快递取件码状态 ---
    var pickupDrafts by remember { mutableStateOf<List<SmartPickupDraft>>(emptyList()) }
    var selectedPickupIdx by remember { mutableStateOf<Set<Int>>(emptySet()) }

    suspend fun getOcrCached(uri: Uri): List<String> {
        ocrCache[uri]?.let { return it }
        val lines = withTimeoutOrNull(8_000L) {
            recognizeScreenshotVisualLines(context, uri)
        }.orEmpty()
        ocrCache[uri] = lines
        return lines
    }

    suspend fun getB64Cached(uri: Uri): String {
        b64Cache[uri]?.let { return it }
        val b64 = withContext(Dispatchers.IO) { encodeImageUriToCompressedBase64(context, uri) }
        b64Cache[uri] = b64
        return b64
    }

    fun applySingleTxDraft(draft: com.autoledger.parser.SmartTransactionDraft?) {
        val d = draft ?: return
        singleDirection = if (d.direction == "income") "income" else "expense"
        singleAmountText = if (d.amountCents > 0L) formatYuanInput(d.amountCents) else ""
        singleMerchant = d.merchant
        singlePurpose = d.purpose.ifBlank { d.merchant }
        singleCategory = d.category.ifBlank { "餐饮" }
        singlePaymentMethod = d.paymentMethod
        singleChannel = d.channel.ifBlank { "manual" }
        singleOccurredAtMs = d.occurredAtMs
    }

    suspend fun runBatchLedgerPreview(uris: List<Uri>) {
        ledgerSubMode = "batch"
        val payloads = mutableListOf<Pair<Int, List<String>>>()
        uris.forEachIndexed { idx, uri ->
            progressText = "正在本地 OCR 扫字第 ${idx + 1} / ${uris.size} 张账单截图..."
            payloads.add((idx + 1) to getOcrCached(uri))
        }
        progressText = if (batchUseLlm) "正在调用 DeepSeek 合并去重并比对冲突..." else "正在云端跨图去重并比对现有账本..."
        val (res, err) = withContext(Dispatchers.IO) {
            client.previewHistoryImport(
                screenshots = payloads,
                owner = batchOwner,
                useLlm = batchUseLlm
            )
        }
        if (res != null) {
            batchPreview = res
            batchDecisions.clear()
            res.items.forEach { batchDecisions[it.itemKey] = it.defaultAction }
            batchFilterTab = if (res.conflictCount > 0) 1 else 0
            statusTip = "已解析 ${uris.size} 张截图，识别 ${res.items.size} 条流水"
        } else {
            errorMsg = err ?: "未识别到清晰账单流水，可切换顶部其他识别类型"
        }
    }

    suspend fun runScheduleParse(uris: List<Uri>) {
        val targetUris = uris.take(12)
        var accCourses = emptyList<CourseItem>()
        var accMemos = emptyList<StudyMemoItem>()
        var accTerm = scheduleTermName
        targetUris.forEachIndexed { idx, uri ->
            val ocrLines = getOcrCached(uri)
            val shotWeek = if (scheduleHint == "weekly_only") {
                if (autoDetectShotWeek) {
                    (ScheduleCalculator.extractWeekNumberFromOcr(ocrLines) ?: manualTargetWeek).coerceIn(1, 30)
                } else {
                    manualTargetWeek.coerceIn(1, 30)
                }
            } else {
                null
            }
            progressText = if (shotWeek != null) {
                "正在识别第 ${idx + 1} / ${targetUris.size} 张课表（归入第 $shotWeek 周）..."
            } else {
                "正在识别第 ${idx + 1} / ${targetUris.size} 张教务截图..."
            }
            val b64 = getB64Cached(uri)
            val (res, err) = withContext(Dispatchers.IO) {
                client.parseScheduleScreenshot(b64, "image/jpeg", ocrLines, scheduleHint)
            }
            if (res == null && err != null && accCourses.isEmpty() && accMemos.isEmpty()) {
                errorMsg = err
            }
            if (res != null) {
                val adjCourses = if (shotWeek != null) {
                    res.courses.map { it.copy(startWeek = shotWeek, endWeek = shotWeek, weekType = "all") }
                } else {
                    res.courses
                }
                accCourses = ScheduleCalculator.mergeParsedCourses(accCourses, adjCourses)
                accMemos = ScheduleCalculator.mergeParsedMemos(accMemos, res.memos)
                if (accTerm.isBlank() && res.termName.isNotBlank()) accTerm = res.termName
            }
        }
        parsedCourses = accCourses
        parsedMemos = accMemos
        selectedCourseIdx = accCourses.indices.toSet()
        selectedMemoIdx = accMemos.indices.toSet()
        if (accTerm.isNotBlank()) scheduleTermName = accTerm
        if (accCourses.isNotEmpty() || accMemos.isNotEmpty()) {
            errorMsg = null
            statusTip = "已从 ${targetUris.size} 张截图提取 ${accCourses.size} 门课、${accMemos.size} 项考试/备忘"
        } else if (errorMsg.isNullOrBlank()) {
            errorMsg = "未从所选截图识别到课表或考试安排，可切换上方识别模式"
        }
    }

    suspend fun runSubscriptionParse(uris: List<Uri>) {
        val targetUris = uris.take(10)
        val out = mutableListOf<SubscriptionDraft>()
        targetUris.forEachIndexed { idx, uri ->
            progressText = "正在识别第 ${idx + 1} / ${targetUris.size} 张会员截图..."
            val ocrLines = getOcrCached(uri)
            val b64 = getB64Cached(uri)
            val hybrid = withContext(Dispatchers.IO) {
                if (b64.isNotBlank() || ocrLines.isNotEmpty()) {
                    client.parseSubscriptionScreenshotHybrid(b64, "image/jpeg", ocrLines)
                } else {
                    null
                }
            }
            val draft = if (hybrid != null) {
                val isAuto = hybrid.renewModeHint == "auto"
                SubscriptionDraft(
                    name = hybrid.name,
                    amountCents = hybrid.amountCents,
                    priceEstimated = hybrid.priceEstimated,
                    priceSource = hybrid.priceSource,
                    billingCycle = hybrid.billingCycle,
                    expireDate = hybrid.expireDate.ifBlank { defaultSubscriptionExpireDate() },
                    renewMode = if (isAuto) "auto" else "manual",
                    renewModeNeedsChoice = hybrid.renewModeHint == "unknown",
                    planRenew = isAuto,
                    category = hybrid.category,
                    owner = defaultOwner,
                    note = hybrid.note,
                    recognizedBy = hybrid.recognizedBy
                )
            } else {
                val local = SubscriptionOcrParser.parse(ocrLines)
                val isAuto = local.renewModeHint == "auto"
                SubscriptionDraft(
                    name = local.name,
                    amountCents = local.amountCents,
                    priceEstimated = local.priceEstimated,
                    priceSource = local.priceSource,
                    billingCycle = local.billingCycle,
                    expireDate = local.expireDate,
                    renewMode = if (isAuto) "auto" else "manual",
                    renewModeNeedsChoice = local.renewModeHint == "unknown",
                    planRenew = isAuto,
                    category = local.category,
                    owner = defaultOwner,
                    note = local.note,
                    recognizedBy = "本地离线 OCR"
                )
            }
            out.add(draft)
        }
        subDrafts = out
        selectedSubIdx = out.indices.toSet()
        statusTip = "已识别 ${out.size} 张会员截图，请核对续费周期与价格"
    }

    suspend fun runPickupParse(uris: List<Uri>) {
        val targetUris = uris.take(10)
        val collected = mutableListOf<SmartPickupDraft>()
        val seenCodes = mutableSetOf<String>()
        targetUris.forEachIndexed { idx, uri ->
            progressText = "正在提取第 ${idx + 1} / ${targetUris.size} 张取件码截图..."
            val ocrLines = getOcrCached(uri)
            val localCodes = PickupCodeParser.parseAll("", ocrLines.joinToString("\n")).map {
                SmartPickupDraft(code = it.code, station = it.station, carrier = it.carrier, rawText = it.rawText)
            }
            val codes = if (localCodes.isNotEmpty() || targetUris.size > 1) {
                localCodes
            } else {
                val b64 = getB64Cached(uri)
                val smart = withContext(Dispatchers.IO) {
                    client.smartParseScreenshotHybrid(b64, "image/jpeg", ocrLines)
                }
                smart?.pickupCodes.orEmpty()
            }
            codes.forEach { d ->
                val norm = d.code.trim().uppercase()
                if (norm.isNotEmpty() && seenCodes.add(norm)) {
                    collected.add(d)
                }
            }
        }
        pickupDrafts = collected
        selectedPickupIdx = collected.indices.toSet()
        if (collected.isNotEmpty()) {
            statusTip = "发现 ${collected.size} 个快递取件码"
        } else {
            pickupDrafts = listOf(
                SmartPickupDraft(
                    code = "",
                    rawText = ocrCache[targetUris.firstOrNull()]?.joinToString("\n")?.take(240).orEmpty()
                )
            )
            selectedPickupIdx = setOf(0)
            errorMsg = "未自动提取到取件码，可直接手动填写"
        }
    }

    fun startRecognize(mode: UnifiedScanMode, forceLedgerMode: String? = null) {
        val uris = selectedUris
        if (uris.isEmpty()) return
        scanJob?.cancel()
        errorMsg = null
        statusTip = null
        isScanning = true
        progressText = "正在本地离线 OCR 提取截图文字..."

        scanJob = scope.launch {
            try {
                if (mode == UnifiedScanMode.AUTO) {
                    if (uris.size >= 2) {
                        var looksSchedule = false
                        for (i in 0 until minOf(2, uris.size)) {
                            progressText = "正在自动探测截图类型 (${i + 1}/2)..."
                            val lines = getOcrCached(uris[i])
                            if (isLikelyScheduleText(lines)) {
                                looksSchedule = true
                                break
                            }
                        }
                        if (looksSchedule) {
                            resolvedMode = UnifiedScanMode.SCHEDULE
                            runScheduleParse(uris)
                        } else {
                            resolvedMode = UnifiedScanMode.LEDGER
                            runBatchLedgerPreview(uris)
                        }
                    } else {
                        val uri = uris.first()
                        val lines = getOcrCached(uri)
                        if (isLikelyScheduleText(lines)) {
                            resolvedMode = UnifiedScanMode.SCHEDULE
                            runScheduleParse(uris)
                        } else {
                            progressText = "DeepSeek 正在研判截图类型（账单 / 取件码 / 会员）..."
                            val b64 = getB64Cached(uri)
                            val aiRes = withContext(Dispatchers.IO) {
                                if (b64.isNotBlank() || lines.isNotEmpty()) {
                                    client.smartParseScreenshotHybrid(b64, "image/jpeg", lines)
                                } else {
                                    null
                                }
                            }
                            val smartRes = aiRes ?: SmartScreenshotClassifier.classify(lines)
                            when (smartRes.scene) {
                                SmartScreenshotScene.PICKUP_SMS -> {
                                    resolvedMode = UnifiedScanMode.PICKUP
                                    val list = smartRes.pickupCodes.ifEmpty {
                                        PickupCodeParser.parseAll("", lines.joinToString("\n")).map {
                                            SmartPickupDraft(it.code, it.station, it.carrier, it.rawText)
                                        }
                                    }
                                    pickupDrafts = if (list.isNotEmpty()) list else listOf(
                                        SmartPickupDraft(code = "", rawText = lines.joinToString("\n").take(240))
                                    )
                                    selectedPickupIdx = pickupDrafts.indices.toSet()
                                    statusTip = "自动识别为快递取件码（${smartRes.recognizedBy}）"
                                }
                                SmartScreenshotScene.SUBSCRIPTION -> {
                                    resolvedMode = UnifiedScanMode.SUBSCRIPTION
                                    val sub = smartRes.subscription
                                    if (sub != null) {
                                        val isAuto = sub.renewModeHint == "auto"
                                        subDrafts = listOf(
                                            SubscriptionDraft(
                                                name = sub.name,
                                                amountCents = sub.amountCents,
                                                priceEstimated = sub.priceEstimated,
                                                priceSource = sub.priceSource,
                                                billingCycle = sub.billingCycle,
                                                expireDate = sub.expireDate.ifBlank { defaultSubscriptionExpireDate() },
                                                renewMode = if (isAuto) "auto" else "manual",
                                                renewModeNeedsChoice = sub.renewModeHint == "unknown",
                                                planRenew = isAuto,
                                                category = sub.category,
                                                owner = defaultOwner,
                                                note = sub.note,
                                                recognizedBy = sub.recognizedBy
                                            )
                                        )
                                        selectedSubIdx = setOf(0)
                                        statusTip = "自动识别为会员订阅（${smartRes.recognizedBy}）"
                                    } else {
                                        runSubscriptionParse(uris)
                                    }
                                }
                                SmartScreenshotScene.LEDGER_BILLS -> {
                                    resolvedMode = UnifiedScanMode.LEDGER
                                    runBatchLedgerPreview(uris)
                                }
                                SmartScreenshotScene.SINGLE_TX -> {
                                    resolvedMode = UnifiedScanMode.LEDGER
                                    ledgerSubMode = "single"
                                    applySingleTxDraft(
                                        smartRes.transaction ?: SmartScreenshotClassifier.extractSingleTransaction(lines)
                                    )
                                    statusTip = "自动识别为单笔动账截图（${smartRes.recognizedBy}）"
                                }
                            }
                        }
                    }
                } else {
                    resolvedMode = mode
                    when (mode) {
                        UnifiedScanMode.LEDGER -> {
                            val targetSingle = forceLedgerMode == "single" ||
                                (forceLedgerMode != "batch" && uris.size == 1 && ledgerSubMode == "single")
                            if (targetSingle && uris.size == 1) {
                                ledgerSubMode = "single"
                                val uri = uris.first()
                                val lines = getOcrCached(uri)
                                val b64 = getB64Cached(uri)
                                progressText = "正在提取单笔账单字段..."
                                val aiRes = withContext(Dispatchers.IO) {
                                    client.smartParseScreenshotHybrid(b64, "image/jpeg", lines)
                                }
                                val draft = aiRes?.transaction
                                    ?: SmartScreenshotClassifier.extractSingleTransaction(lines)
                                applySingleTxDraft(draft)
                                statusTip = "已按单笔账单提取，可核对或随时切换成批量导入"
                            } else {
                                runBatchLedgerPreview(uris)
                            }
                        }
                        UnifiedScanMode.SCHEDULE -> runScheduleParse(uris)
                        UnifiedScanMode.SUBSCRIPTION -> runSubscriptionParse(uris)
                        UnifiedScanMode.PICKUP -> runPickupParse(uris)
                        UnifiedScanMode.AUTO -> Unit
                    }
                }
            } catch (_: CancellationException) {
                // canceled by user switching mode or closing sheet
            } catch (e: Exception) {
                errorMsg = e.message ?: "截图识别异常，请重试"
            } finally {
                isScanning = false
                progressText = ""
            }
        }
    }

    LaunchedEffect(initialUris, autoStart) {
        if (autoStart && selectedUris.isNotEmpty()) {
            startRecognize(selectedMode)
        }
    }

    val pickImagesLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.GetMultipleContents()
    ) { uris ->
        if (uris.isNotEmpty()) {
            selectedUris = (selectedUris + uris).distinct().take(25)
            startRecognize(selectedMode)
        }
    }

    val reselectImagesLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.GetMultipleContents()
    ) { uris ->
        if (uris.isNotEmpty()) {
            selectedUris = uris.distinct().take(25)
            ocrCache.clear()
            b64Cache.clear()
            batchPreview = null
            parsedCourses = emptyList()
            parsedMemos = emptyList()
            subDrafts = emptyList()
            pickupDrafts = emptyList()
            startRecognize(selectedMode)
        }
    }

    Dialog(
        onDismissRequest = {
            if (!isCommitting) {
                scanJob?.cancel()
                onDismiss()
            }
        },
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth(0.95f)
                .heightIn(max = maxDialogHeight),
            shape = RoundedCornerShape(22.dp),
            color = sem.pageBg
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                // === 顶栏：标题 + 模式切换横条 ===
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(sem.cardBg)
                        .padding(start = 16.dp, end = 12.dp, top = 12.dp, bottom = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("截图智能识别工作台", style = PulseType.titleSmall, color = sem.textPrimary)
                            Text(
                                text = if (selectedUris.isEmpty()) {
                                    "单图 / 多图统一入口 · 自动分辨账单、课表、会员与取件码"
                                } else {
                                    "已选 ${selectedUris.size} 张截图 · 点下方模式可随时切换重扫"
                                },
                                style = PulseType.caption,
                                color = sem.textMuted,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        TextButton(
                            enabled = !isCommitting,
                            onClick = {
                                scanJob?.cancel()
                                onDismiss()
                            }
                        ) { Text("关闭") }
                    }

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        UnifiedScanMode.entries.forEach { m ->
                            val isActive = selectedMode == m || (selectedMode == UnifiedScanMode.AUTO && resolvedMode == m && selectedUris.isNotEmpty() && m != UnifiedScanMode.AUTO)
                            val highlight = selectedMode == m
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(9.dp))
                                    .background(
                                        when {
                                            highlight -> sem.accent
                                            isActive -> sem.selectedBg
                                            else -> sem.subCardBg
                                        }
                                    )
                                    .clickable(enabled = !isCommitting) {
                                        selectedMode = m
                                        if (m != UnifiedScanMode.AUTO) {
                                            resolvedMode = m
                                        }
                                        if (selectedUris.isNotEmpty()) {
                                            startRecognize(m)
                                        }
                                    }
                                    .padding(horizontal = 11.dp, vertical = 7.dp)
                            ) {
                                Text(
                                    text = m.label,
                                    style = PulseType.caption,
                                    fontWeight = if (highlight || isActive) FontWeight.SemiBold else FontWeight.Normal,
                                    color = when {
                                        highlight -> sem.onAccent
                                        isActive -> sem.accent
                                        else -> sem.textSecondary
                                    },
                                    maxLines = 1,
                                    softWrap = false
                                )
                            }
                        }
                    }
                }
                HorizontalDivider(thickness = 0.75.dp, color = sem.divider)

                // === 图片操作与进度区 ===
                if (selectedUris.isNotEmpty()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(sem.cardBg.copy(alpha = 0.65f))
                            .padding(horizontal = 14.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "已选 ${selectedUris.size} 张",
                            style = PulseType.label,
                            color = sem.textPrimary
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(
                                text = "+ 追加",
                                style = PulseType.label,
                                color = sem.accent,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(6.dp))
                                    .clickable(enabled = !isScanning && !isCommitting) {
                                        pickImagesLauncher.launch("image/*")
                                    }
                                    .padding(horizontal = 6.dp, vertical = 4.dp)
                            )
                            Text(
                                text = "重选",
                                style = PulseType.label,
                                color = sem.textSecondary,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(6.dp))
                                    .clickable(enabled = !isScanning && !isCommitting) {
                                        reselectImagesLauncher.launch("image/*")
                                    }
                                    .padding(horizontal = 6.dp, vertical = 4.dp)
                            )
                            Text(
                                text = if (isScanning) "识别中..." else "重扫",
                                style = PulseType.label,
                                color = sem.accent,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(6.dp))
                                    .clickable(enabled = !isScanning && !isCommitting) {
                                        startRecognize(selectedMode)
                                    }
                                    .padding(horizontal = 6.dp, vertical = 4.dp)
                            )
                        }
                    }
                    HorizontalDivider(thickness = 0.75.dp, color = sem.divider)
                }

                if (isScanning) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                        if (progressText.isNotBlank()) {
                            Text(progressText, style = PulseType.caption, color = sem.accent)
                        }
                    }
                }

                // === 中部滚动内容区 ===
                Column(
                    modifier = Modifier
                        .weight(1f, fill = false)
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    if (!errorMsg.isNullOrBlank()) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .background(sem.dangerBg)
                                .padding(10.dp)
                        ) {
                            Text(errorMsg.orEmpty(), style = PulseType.meta, color = sem.dangerText)
                        }
                    }
                    if (!statusTip.isNullOrBlank()) {
                        Text(statusTip.orEmpty(), style = PulseType.caption, color = sem.accent)
                    }

                    if (selectedUris.isEmpty()) {
                        PulseGroupedSurface {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(24.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                Text("从相册选一张或多张截图", style = PulseType.titleSmall, color = sem.textPrimary)
                                Text(
                                    text = "支持支付账单、微信/支付宝滚动流水、教务课表/考试表、会员订阅页与快递取件码短信，一次搞定不迷路。",
                                    style = PulseType.meta,
                                    color = sem.textMuted
                                )
                                Button(onClick = { pickImagesLauncher.launch("image/*") }) {
                                    Text("从相册选择截图（支持多选）")
                                }
                            }
                        }
                    } else {
                        when (resolvedMode) {
                            UnifiedScanMode.LEDGER -> {
                                if (ledgerSubMode == "single" && selectedUris.size == 1) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text("单笔账单核对", style = PulseType.rowTitle, color = sem.textPrimary)
                                        Text(
                                            text = "切换为批量账单对比 >",
                                            style = PulseType.caption,
                                            color = sem.accent,
                                            modifier = Modifier.clickable(enabled = !isScanning) {
                                                startRecognize(UnifiedScanMode.LEDGER, forceLedgerMode = "batch")
                                            }
                                        )
                                    }
                                    PulseSegmentedToggle(
                                        options = listOf("支出", "收入"),
                                        selected = if (singleDirection == "income") 1 else 0,
                                        onSelect = { singleDirection = if (it == 1) "income" else "expense" },
                                        modifier = Modifier.fillMaxWidth()
                                    )
                                    OutlinedTextField(
                                        value = singleAmountText,
                                        onValueChange = { next ->
                                            singleAmountText = next
                                            if (singleMarkAa && !singleAaManualEdit) {
                                                val c = next.trim().toDoubleOrNull()?.takeIf { it > 0 }?.let { (it * 100.0).roundToLong() } ?: 0L
                                                val owed = if (singleAaPeople > 0) {
                                                    AaSplitCalculator.computeSplit(c, singleAaPeople, singleAaIncludeSelf).totalOwedCents
                                                } else {
                                                    halfCentsForAa(c)
                                                }
                                                singleAaAmtText = formatYuanInput(owed)
                                            }
                                        },
                                        label = { Text("金额（元）") },
                                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                                        singleLine = true,
                                        modifier = Modifier.fillMaxWidth()
                                    )
                                    OutlinedTextField(
                                        value = singlePurpose,
                                        onValueChange = { singlePurpose = it },
                                        label = { Text("用途 / 商户说明") },
                                        singleLine = true,
                                        modifier = Modifier.fillMaxWidth()
                                    )
                                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                        LocalClassifier.CATEGORIES.take(10).forEach { cat ->
                                            FilterChip(
                                                selected = singleCategory == cat,
                                                onClick = { singleCategory = cat },
                                                label = { Text(cat, fontSize = 11.sp, maxLines = 1, softWrap = false) }
                                            )
                                        }
                                    }
                                    PulseSegmentedToggle(
                                        options = listOf("我的账单", custodyName.take(6)),
                                        selected = if (singleOwner == "custody") 1 else 0,
                                        onSelect = { singleOwner = if (it == 1) "custody" else "me" },
                                        modifier = Modifier.fillMaxWidth()
                                    )
                                    if (singleDirection == "expense" && singleOwner == "me") {
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            Checkbox(
                                                checked = singleMarkAa,
                                                onCheckedChange = { checked ->
                                                    singleMarkAa = checked
                                                    if (checked) {
                                                        val c = singleAmountText.trim().toDoubleOrNull()?.takeIf { it > 0 }?.let { (it * 100.0).roundToLong() } ?: 0L
                                                        val owed = AaSplitCalculator.computeSplit(c, singleAaPeople, singleAaIncludeSelf).totalOwedCents
                                                        if (owed > 0L) singleAaAmtText = formatYuanInput(owed)
                                                    }
                                                }
                                            )
                                            Text("标记为「待报销 / AA」", fontSize = 13.sp, color = sem.textPrimary)
                                        }
                                        PulseExpandableContent(visible = singleMarkAa) {
                                            val totalC = singleAmountText.trim().toDoubleOrNull()?.takeIf { it > 0 }?.let { (it * 100.0).roundToLong() } ?: 0L
                                            AaSplitCalculatorPanel(
                                                totalCents = totalC,
                                                aaTotalPeople = singleAaPeople,
                                                aaIncludeSelf = singleAaIncludeSelf,
                                                onChangePeople = { singleAaPeople = it },
                                                onChangeIncludeSelf = { singleAaIncludeSelf = it },
                                                reimburseAmtText = singleAaAmtText,
                                                onChangeReimburseAmtText = { txt, manual ->
                                                    singleAaAmtText = txt
                                                    singleAaManualEdit = manual
                                                },
                                                reimburseNote = singleAaNote,
                                                onChangeReimburseNote = { singleAaNote = it }
                                            )
                                        }
                                    }
                                } else {
                                    // 多笔 / 历史流水对比视图
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text("批量流水去重与比对", style = PulseType.rowTitle, color = sem.textPrimary)
                                        if (selectedUris.size == 1) {
                                            Text(
                                                text = "按单笔处理 >",
                                                style = PulseType.caption,
                                                color = sem.accent,
                                                modifier = Modifier.clickable(enabled = !isScanning) {
                                                    startRecognize(UnifiedScanMode.LEDGER, forceLedgerMode = "single")
                                                }
                                            )
                                        }
                                    }
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        PulseSegmentedToggle(
                                            options = listOf("我的账本", custodyName.take(5)),
                                            selected = if (batchOwner == "custody") 1 else 0,
                                            onSelect = { batchOwner = if (it == 1) "custody" else "me" },
                                            modifier = Modifier.weight(1f)
                                        )
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            Text("AI 增强", style = PulseType.caption, color = sem.textSecondary)
                                            Spacer(Modifier.width(4.dp))
                                            Switch(checked = batchUseLlm, onCheckedChange = { batchUseLlm = it })
                                        }
                                    }
                                    val curPreview = batchPreview
                                    if (curPreview != null) {
                                        PulseSegmentedToggle(
                                            options = listOf(
                                                "全部(${curPreview.items.size})",
                                                "冲突(${curPreview.conflictCount})",
                                                "新增(${curPreview.newCount})"
                                            ),
                                            selected = batchFilterTab,
                                            onSelect = { batchFilterTab = it },
                                            modifier = Modifier.fillMaxWidth()
                                        )
                                        val shown = curPreview.items.filter { item ->
                                            when (batchFilterTab) {
                                                1 -> item.status == "conflict"
                                                2 -> item.status == "new"
                                                else -> true
                                            }
                                        }
                                        shown.forEach { item ->
                                            val curAct = batchDecisions[item.itemKey] ?: item.defaultAction
                                            if (item.status == "conflict") {
                                                HistoryConflictCard(
                                                    item = item,
                                                    selectedAction = curAct,
                                                    onSelectAction = { act -> batchDecisions[item.itemKey] = act }
                                                )
                                            } else {
                                                HistorySimpleImportCard(
                                                    item = item,
                                                    checked = (curAct == "insert" || curAct == "keep_both"),
                                                    onToggle = { chk ->
                                                        batchDecisions[item.itemKey] = if (chk) {
                                                            if (item.status == "identical") "keep_both" else "insert"
                                                        } else {
                                                            "skip"
                                                        }
                                                    }
                                                )
                                            }
                                        }
                                    }
                                }
                            }

                            UnifiedScanMode.SCHEDULE -> {
                                PulseSegmentedToggle(
                                    options = listOf("整学期课表", "仅单周课表", "考试安排"),
                                    selected = when (scheduleHint) {
                                        "weekly_only" -> 1
                                        "exam" -> 2
                                        else -> 0
                                    },
                                    onSelect = { idx ->
                                        scheduleHint = when (idx) {
                                            1 -> "weekly_only"
                                            2 -> "exam"
                                            else -> "timetable"
                                        }
                                        startRecognize(UnifiedScanMode.SCHEDULE)
                                    },
                                    modifier = Modifier.fillMaxWidth()
                                )
                                if (scheduleHint == "weekly_only") {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text("自动识别图上「第X周」", style = PulseType.label, color = sem.textPrimary)
                                        Switch(checked = autoDetectShotWeek, onCheckedChange = { autoDetectShotWeek = it })
                                    }
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text("兜底/目标周次", style = PulseType.label, color = sem.textMuted)
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                                        ) {
                                            OutlinedButton(
                                                onClick = { manualTargetWeek = (manualTargetWeek - 1).coerceAtLeast(1) },
                                                contentPadding = PaddingValues(0.dp),
                                                modifier = Modifier.size(30.dp)
                                            ) { Text("-") }
                                            Text("第 $manualTargetWeek 周", style = PulseType.label, color = sem.accent)
                                            OutlinedButton(
                                                onClick = { manualTargetWeek = (manualTargetWeek + 1).coerceAtMost(30) },
                                                contentPadding = PaddingValues(0.dp),
                                                modifier = Modifier.size(30.dp)
                                            ) { Text("+") }
                                        }
                                    }
                                }
                                if (parsedCourses.isNotEmpty() && scheduleHint != "exam") {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text("导入前清空并覆盖旧课表", style = PulseType.label, color = sem.textPrimary)
                                        Switch(checked = replaceOldCourses, onCheckedChange = { replaceOldCourses = it })
                                    }
                                }
                                parsedCourses.forEachIndexed { idx, c ->
                                    val checked = idx in selectedCourseIdx
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clip(RoundedCornerShape(10.dp))
                                            .background(sem.cardBg)
                                            .clickable {
                                                selectedCourseIdx = if (checked) selectedCourseIdx - idx else selectedCourseIdx + idx
                                            }
                                            .padding(horizontal = 10.dp, vertical = 8.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        Checkbox(
                                            checked = checked,
                                            onCheckedChange = { ch ->
                                                selectedCourseIdx = if (ch) selectedCourseIdx + idx else selectedCourseIdx - idx
                                            }
                                        )
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text("${c.name}${if (c.room.isNotBlank()) " @${c.room}" else ""}", style = PulseType.rowTitle, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                            Text("${ScheduleCalculator.weekdayLabel(c.dayOfWeek)} 第${c.startNode}-${c.startNode + c.step - 1}节 · ${c.startWeek}-${c.endWeek}周", style = PulseType.caption, color = sem.textMuted)
                                        }
                                    }
                                }
                                parsedMemos.forEachIndexed { idx, m ->
                                    val checked = idx in selectedMemoIdx
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clip(RoundedCornerShape(10.dp))
                                            .background(sem.cardBg)
                                            .clickable {
                                                selectedMemoIdx = if (checked) selectedMemoIdx - idx else selectedMemoIdx + idx
                                            }
                                            .padding(horizontal = 10.dp, vertical = 8.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        Checkbox(
                                            checked = checked,
                                            onCheckedChange = { ch ->
                                                selectedMemoIdx = if (ch) selectedMemoIdx + idx else selectedMemoIdx - idx
                                            }
                                        )
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(m.title, style = PulseType.rowTitle, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                            Text("${m.examDate} ${m.startTime} ${m.location}".trim(), style = PulseType.caption, color = sem.textMuted)
                                        }
                                    }
                                }
                            }

                            UnifiedScanMode.SUBSCRIPTION -> {
                                subDrafts.forEachIndexed { idx, sub ->
                                    val checked = idx in selectedSubIdx
                                    PulseGroupedSurface {
                                        Column(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(12.dp),
                                            verticalArrangement = Arrangement.spacedBy(6.dp)
                                        ) {
                                            Row(
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                                            ) {
                                                Checkbox(
                                                    checked = checked,
                                                    onCheckedChange = { ch ->
                                                        selectedSubIdx = if (ch) selectedSubIdx + idx else selectedSubIdx - idx
                                                    }
                                                )
                                                OutlinedTextField(
                                                    value = sub.name,
                                                    onValueChange = { nv ->
                                                        subDrafts = subDrafts.toMutableList().also { it[idx] = sub.copy(name = nv) }
                                                    },
                                                    label = { Text("会员/服务名称") },
                                                    singleLine = true,
                                                    modifier = Modifier.weight(1f)
                                                )
                                            }
                                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                                OutlinedTextField(
                                                    value = if (sub.amountCents > 0L) formatYuanInput(sub.amountCents) else "",
                                                    onValueChange = { nv ->
                                                        val c = nv.trim().toDoubleOrNull()?.takeIf { it >= 0 }?.let { (it * 100.0).roundToLong() } ?: 0L
                                                        subDrafts = subDrafts.toMutableList().also { it[idx] = sub.copy(amountCents = c) }
                                                    },
                                                    label = { Text("金额(元)") },
                                                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                                                    singleLine = true,
                                                    modifier = Modifier.weight(1f)
                                                )
                                                OutlinedTextField(
                                                    value = sub.expireDate,
                                                    onValueChange = { nv ->
                                                        subDrafts = subDrafts.toMutableList().also { it[idx] = sub.copy(expireDate = nv) }
                                                    },
                                                    label = { Text("到期日") },
                                                    singleLine = true,
                                                    modifier = Modifier.weight(1f)
                                                )
                                            }
                                            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                                listOf("monthly" to "包月", "quarterly" to "包季", "yearly" to "包年").forEach { (ck, cl) ->
                                                    FilterChip(
                                                        selected = sub.billingCycle == ck,
                                                        onClick = {
                                                            subDrafts = subDrafts.toMutableList().also { it[idx] = sub.copy(billingCycle = ck) }
                                                        },
                                                        label = { Text(cl, fontSize = 11.sp) }
                                                    )
                                                }
                                                FilterChip(
                                                    selected = sub.renewMode == "auto",
                                                    onClick = {
                                                        val nextAuto = sub.renewMode != "auto"
                                                        subDrafts = subDrafts.toMutableList().also {
                                                            it[idx] = sub.copy(
                                                                renewMode = if (nextAuto) "auto" else "manual",
                                                                planRenew = nextAuto
                                                            )
                                                        }
                                                    },
                                                    label = { Text(if (sub.renewMode == "auto") "自动续费" else "手动续费", fontSize = 11.sp) }
                                                )
                                            }
                                        }
                                    }
                                }
                            }

                            UnifiedScanMode.PICKUP -> {
                                pickupDrafts.forEachIndexed { idx, p ->
                                    val checked = idx in selectedPickupIdx
                                    PulseGroupedSurface {
                                        Column(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(12.dp),
                                            verticalArrangement = Arrangement.spacedBy(8.dp)
                                        ) {
                                            Row(
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                                            ) {
                                                Checkbox(
                                                    checked = checked,
                                                    onCheckedChange = { ch ->
                                                        selectedPickupIdx = if (ch) selectedPickupIdx + idx else selectedPickupIdx - idx
                                                    }
                                                )
                                                OutlinedTextField(
                                                    value = p.code,
                                                    onValueChange = { nv ->
                                                        pickupDrafts = pickupDrafts.toMutableList().also { it[idx] = p.copy(code = nv) }
                                                    },
                                                    label = { Text("取件码") },
                                                    singleLine = true,
                                                    modifier = Modifier.weight(1f)
                                                )
                                            }
                                            OutlinedTextField(
                                                value = p.station,
                                                onValueChange = { nv ->
                                                    pickupDrafts = pickupDrafts.toMutableList().also { it[idx] = p.copy(station = nv) }
                                                },
                                                label = { Text("驿站 / 自提点") },
                                                singleLine = true,
                                                modifier = Modifier.fillMaxWidth()
                                            )
                                        }
                                    }
                                }
                            }

                            UnifiedScanMode.AUTO -> Unit
                        }
                    }
                }

                // === 吸底固定确认提交栏 ===
                val hasActionReady = when {
                    selectedUris.isEmpty() || isScanning || isCommitting -> false
                    resolvedMode == UnifiedScanMode.LEDGER && ledgerSubMode == "single" ->
                        (singleAmountText.trim().toDoubleOrNull() ?: 0.0) > 0.0
                    resolvedMode == UnifiedScanMode.LEDGER -> {
                        val cp = batchPreview
                        cp != null && cp.items.any { item ->
                            val act = batchDecisions[item.itemKey] ?: item.defaultAction
                            act == "insert" || act == "overwrite" || act == "use_imported" || act == "keep_both"
                        }
                    }
                    resolvedMode == UnifiedScanMode.SCHEDULE ->
                        selectedCourseIdx.isNotEmpty() || selectedMemoIdx.isNotEmpty()
                    resolvedMode == UnifiedScanMode.SUBSCRIPTION ->
                        selectedSubIdx.isNotEmpty()
                    resolvedMode == UnifiedScanMode.PICKUP ->
                        pickupDrafts.filterIndexed { i, p -> i in selectedPickupIdx && p.code.isNotBlank() }.isNotEmpty()
                    else -> false
                }

                if (selectedUris.isNotEmpty()) {
                    HorizontalDivider(thickness = 0.75.dp, color = sem.divider)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(sem.cardBg)
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                        horizontalArrangement = Arrangement.End,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Button(
                            enabled = hasActionReady,
                            modifier = Modifier.fillMaxWidth(),
                            onClick = {
                                isCommitting = true
                                scope.launch {
                                    var needScheduleRefresh = false
                                    var needPickupRefresh = false
                                    var okMsg = ""
                                    var errResult: String? = null

                                    when (resolvedMode) {
                                        UnifiedScanMode.LEDGER -> {
                                            if (ledgerSubMode == "single") {
                                                val cents = ((singleAmountText.trim().toDoubleOrNull() ?: 0.0) * 100.0).roundToLong()
                                                if (cents > 0L) {
                                                    val rStatus = if (singleDirection == "expense" && singleOwner == "me" && singleMarkAa) "pending" else "none"
                                                    val splitOwed = if (singleAaPeople > 0) {
                                                        AaSplitCalculator.computeSplit(cents, singleAaPeople, singleAaIncludeSelf).totalOwedCents
                                                    } else {
                                                        halfCentsForAa(cents)
                                                    }
                                                    val rCents = if (rStatus == "pending") {
                                                        singleAaAmtText.trim().toDoubleOrNull()?.takeIf { it > 0 }?.let { (it * 100.0).roundToLong() }
                                                            ?: splitOwed
                                                    } else 0L
                                                    val finalPurpose = singlePurpose.trim().ifBlank { singleCategory }
                                                    val localTx = LocalTransaction(
                                                        clientEventId = "smart-${prefs.deviceName.lowercase()}-${UUID.randomUUID().toString().replace("-", "").take(14)}",
                                                        occurredAt = singleOccurredAtMs.takeIf { it > 0L } ?: System.currentTimeMillis(),
                                                        amountCents = cents,
                                                        direction = singleDirection,
                                                        channel = singleChannel,
                                                        paymentMethod = singlePaymentMethod.ifBlank { "截图识别记账" },
                                                        merchant = singleMerchant.ifBlank { finalPurpose },
                                                        category = if (singleDirection == "income") "收入" else singleCategory,
                                                        purpose = finalPurpose,
                                                        purposeSource = "user",
                                                        deviceName = prefs.deviceName,
                                                        owner = singleOwner,
                                                        txKind = "normal",
                                                        reimburseStatus = rStatus,
                                                        reimburseAmountCents = rCents,
                                                        reimburseNote = singleAaNote.trim(),
                                                        aaTotalPeople = if (rStatus == "pending") singleAaPeople else 0,
                                                        aaIncludeSelf = singleAaIncludeSelf,
                                                        syncState = SyncState.PENDING
                                                    )
                                                    val synced = withContext(Dispatchers.IO) {
                                                        db.insert(localTx)
                                                        val ok = SyncWorker.syncSingleTransaction(context, db, client, localTx)
                                                        if (!ok) SyncWorker.enqueueNow(context)
                                                        ok
                                                    }
                                                    okMsg = if (synced) "已记账并同步服务器" else "已记入本机，联网自动补传"
                                                }
                                            } else {
                                                val cp = batchPreview
                                                if (cp != null) {
                                                    val decs = cp.items.map { item ->
                                                        HistoryImportCommitDecision(
                                                            action = batchDecisions[item.itemKey] ?: item.defaultAction,
                                                            existingId = item.existing?.id,
                                                            candidate = item.imported
                                                        )
                                                    }
                                                    val (res, err) = withContext(Dispatchers.IO) {
                                                        client.commitHistoryImport(batchOwner, decs)
                                                    }
                                                    if (res != null) {
                                                        okMsg = "导入完成：新增 ${res.inserted} 笔，覆盖 ${res.overwritten} 笔"
                                                    } else {
                                                        errResult = err ?: "提交导入失败"
                                                    }
                                                }
                                            }
                                        }

                                        UnifiedScanMode.SCHEDULE -> {
                                            val chosenCourses = parsedCourses.filterIndexed { i, _ -> i in selectedCourseIdx }
                                            val chosenMemos = parsedMemos.filterIndexed { i, _ -> i in selectedMemoIdx }
                                            val ok = withContext(Dispatchers.IO) {
                                                var allOk = true
                                                if (chosenCourses.isNotEmpty()) {
                                                    val (cOk, _) = client.importCoursesBatch(
                                                        courses = chosenCourses,
                                                        replaceAll = replaceOldCourses,
                                                        termName = scheduleTermName.takeIf { it.isNotBlank() }
                                                    )
                                                    if (!cOk) allOk = false
                                                }
                                                if (chosenMemos.isNotEmpty()) {
                                                    val (mOk, _) = client.importStudyMemosBatch(chosenMemos)
                                                    if (!mOk) allOk = false
                                                }
                                                allOk
                                            }
                                            if (ok) {
                                                CourseLedgerWidgetProvider.updateAllWidgets(context)
                                                needScheduleRefresh = true
                                                okMsg = "已导入 ${chosenCourses.size} 门课程、${chosenMemos.size} 项考试/备忘"
                                            } else {
                                                errResult = "导入课表失败，请检查网络连接"
                                            }
                                        }

                                        UnifiedScanMode.SUBSCRIPTION -> {
                                            val chosenSubs = subDrafts.filterIndexed { i, _ -> i in selectedSubIdx }
                                            val createdCnt = withContext(Dispatchers.IO) {
                                                var cnt = 0
                                                chosenSubs.forEach { d ->
                                                    val ok = client.createSubscription(
                                                        name = d.name.ifBlank { "会员订阅" },
                                                        amountCents = d.amountCents,
                                                        billingCycle = d.billingCycle,
                                                        expireDate = d.expireDate,
                                                        autoRenew = d.renewMode == "auto",
                                                        renewMode = d.renewMode,
                                                        planRenew = d.planRenew,
                                                        priceEstimated = d.priceEstimated,
                                                        priceSource = d.priceSource,
                                                        remindDaysBefore = d.remindDaysBefore,
                                                        category = d.category,
                                                        owner = d.owner,
                                                        note = d.note
                                                    )
                                                    if (ok) cnt++
                                                }
                                                cnt
                                            }
                                            if (createdCnt > 0) {
                                                okMsg = "已添加 $createdCnt 项会员订阅"
                                            } else {
                                                errResult = "添加会员失败，请检查网络"
                                            }
                                        }

                                        UnifiedScanMode.PICKUP -> {
                                            val chosen = pickupDrafts.filterIndexed { i, p -> i in selectedPickupIdx && p.code.isNotBlank() }
                                            withContext(Dispatchers.IO) {
                                                val now = System.currentTimeMillis()
                                                var needSync = false
                                                chosen.forEachIndexed { idx, p ->
                                                    val saved = db.insertLocalPickupCode(
                                                        code = p.code.trim(),
                                                        station = p.station.trim(),
                                                        carrier = p.carrier.trim(),
                                                        rawText = p.rawText,
                                                        sender = "截图识别",
                                                        sourceDevice = prefs.deviceName,
                                                        receivedAt = now + idx,
                                                        note = ""
                                                    )
                                                    val (remote, _) = client.createPickupCode(
                                                        code = p.code.trim(),
                                                        station = p.station.trim(),
                                                        carrier = p.carrier.trim(),
                                                        rawText = p.rawText,
                                                        sender = "截图识别",
                                                        sourceDevice = prefs.deviceName,
                                                        receivedAt = now + idx,
                                                        note = ""
                                                    )
                                                    val lid = saved.localId
                                                    if (remote != null && remote.id > 0L && lid != null) {
                                                        db.markLocalPickupSynced(lid, remote.id)
                                                    } else {
                                                        needSync = true
                                                    }
                                                }
                                                if (needSync) SyncWorker.enqueueNow(context)
                                            }
                                            needPickupRefresh = true
                                            okMsg = "已记住 ${chosen.size} 个取件码并同步胶囊"
                                        }

                                        UnifiedScanMode.AUTO -> Unit
                                    }

                                    isCommitting = false
                                    if (errResult != null) {
                                        errorMsg = errResult
                                    } else {
                                        Toast.makeText(context, okMsg, Toast.LENGTH_SHORT).show()
                                        onCompleted(needScheduleRefresh, needPickupRefresh)
                                    }
                                }
                            }
                        ) {
                            val btnText = when {
                                isCommitting -> "正在写入并同步..."
                                resolvedMode == UnifiedScanMode.LEDGER && ledgerSubMode == "single" -> "确认记入账本"
                                resolvedMode == UnifiedScanMode.LEDGER -> "确认合并导入历史账本"
                                resolvedMode == UnifiedScanMode.SCHEDULE ->
                                    "确认导入（${selectedCourseIdx.size}课 / ${selectedMemoIdx.size}考试）"
                                resolvedMode == UnifiedScanMode.SUBSCRIPTION ->
                                    "确认添加已选 ${selectedSubIdx.size} 项会员"
                                resolvedMode == UnifiedScanMode.PICKUP ->
                                    "记住已选 ${selectedPickupIdx.size} 个取件码"
                                else -> "确认导入"
                            }
                            Text(btnText, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
        }
    }
}
