package com.autoledger

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.autoledger.data.AppUpdateInfo
import com.autoledger.data.AppUpdater
import com.autoledger.data.AuthMeData
import com.autoledger.data.BackendClient
import com.autoledger.data.BudgetPlanData
import com.autoledger.data.CreditBillItem
import com.autoledger.data.FriendLoanItem
import com.autoledger.data.LedgerDbHelper
import com.autoledger.data.LocalTransaction
import com.autoledger.data.MonthlyCommitmentSummary
import com.autoledger.data.MonthlyOverviewData
import com.autoledger.data.MultiMonthTrendData
import com.autoledger.data.OtpStatusData
import com.autoledger.data.OverviewCache
import com.autoledger.data.OverviewParser
import com.autoledger.data.PhonePlanItem
import com.autoledger.data.PickupCodeItem
import com.autoledger.data.PlannedExpenseItem
import com.autoledger.data.Prefs
import com.autoledger.data.RecurringRuleItem
import com.autoledger.data.ScheduleBundle
import com.autoledger.data.ScheduleCache
import com.autoledger.data.ServerTransactionItem
import com.autoledger.data.SubscriptionItem
import com.autoledger.data.SyncState
import com.autoledger.notification.LedgerNotificationHelper
import com.autoledger.widget.CourseLedgerWidgetProvider
import com.autoledger.widget.WidgetConfigActivity
import com.autoledger.parser.PickupCodeParser
import com.autoledger.parser.SmartPickupDraft
import com.autoledger.parser.SmartScreenshotClassifier
import com.autoledger.parser.SmartScreenshotResult
import com.autoledger.parser.SmartScreenshotScene
import com.autoledger.parser.SmartTransactionDraft
import com.autoledger.parser.SubscriptionOcrParser
import com.autoledger.service.OtpArrivalWatcher
import com.autoledger.service.PickupCodePipeline
import com.autoledger.service.SmsInboxObserver
import com.autoledger.service.SyncWorker
import com.autoledger.ui.AppOtaUpdateDialog
import com.autoledger.ui.AutoLedgerTheme
import com.autoledger.ui.BudgetAndCustodyDialog
import com.autoledger.ui.CalendarAndToolsTab
import com.autoledger.ui.EditTransactionFullDialog
import com.autoledger.ui.GlobalTransactionSearchDialog
import com.autoledger.ui.HistoryImportDialog
import com.autoledger.ui.LedgerIcons
import com.autoledger.ui.MerchantMemoryManagerDialog
import com.autoledger.ui.LocalLedgerColors
import com.autoledger.ui.ManualAddDialog
import com.autoledger.ui.MonthlyHomeTab
import com.autoledger.ui.MultiPickupCodeConfirmDialog
import com.autoledger.ui.OtpVaultDialog
import com.autoledger.ui.PersonalBalanceDialog
import com.autoledger.ui.PickupCodeAddDialog
import com.autoledger.ui.PickupCodeDetailDialog
import com.autoledger.ui.PulseMotion
import com.autoledger.ui.PulseRotatingChevron
import com.autoledger.ui.PulseType
import com.autoledger.ui.ScreenshotMorphOverlay
import com.autoledger.ui.ScreenshotMorphSlotSpacer
import com.autoledger.ui.ScreenshotMorphStage
import com.autoledger.ui.ScreenshotMorphState
import com.autoledger.ui.SettingsAndSystemTab
import com.autoledger.ui.SmartSceneSwitchBar
import com.autoledger.ui.SubscriptionDraft
import com.autoledger.ui.SubscriptionsTab
import com.autoledger.ui.UnifiedScanMode
import com.autoledger.ui.UnifiedScreenshotHubSheet
import com.autoledger.ui.defaultSubscriptionExpireDate
import com.autoledger.ui.encodeImageUriToCompressedBase64
import com.autoledger.ui.fmtCents
import com.autoledger.ui.formatYmLabel
import com.autoledger.ui.recognizeScreenshotVisualLines
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Locale
import java.util.UUID

private data class SharedScreenshotSession(
    val uri: Uri,
    val ocrLines: List<String>,
    val imageBase64: String,
    val lastResult: SmartScreenshotResult
)

class MainActivity : ComponentActivity() {

    private var incomingSharedImageUris by mutableStateOf<List<Uri>>(emptyList())
    private var requestedTabIndex by mutableStateOf<Int?>(null)
    private var requestedCalendarSubTabFromIntent by mutableStateOf<Int?>(null)
    private var requestedOpenOtpVault by mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        handleIncomingIntent(intent)

        setContent {
            val prefs = remember { Prefs(applicationContext) }
            var themeMode by remember { mutableStateOf(prefs.themeMode) }
            var accentTheme by remember { mutableStateOf(prefs.accentTheme) }
            var hideAmounts by remember { mutableStateOf(prefs.hideAmounts) }

            AutoLedgerTheme(
                themeMode = themeMode,
                accentTheme = accentTheme,
                hideAmounts = hideAmounts
            ) {
                AutoLedgerMainScreen(
                    prefs = prefs,
                    themeMode = themeMode,
                    accentTheme = accentTheme,
                    hideAmounts = hideAmounts,
                    onChangeThemeMode = {
                        themeMode = it
                        prefs.themeMode = it
                    },
                    onChangeAccentTheme = {
                        accentTheme = it
                        prefs.accentTheme = it
                    },
                    onChangeHideAmounts = {
                        hideAmounts = it
                        prefs.hideAmounts = it
                    },
                    incomingSharedImageUris = incomingSharedImageUris,
                    onConsumeSharedImages = { incomingSharedImageUris = emptyList() },
                    requestedTabIndex = requestedTabIndex,
                    onConsumeRequestedTab = { requestedTabIndex = null },
                    requestedCalendarSubTabFromIntent = requestedCalendarSubTabFromIntent,
                    onConsumeRequestedCalendarSubTabFromIntent = { requestedCalendarSubTabFromIntent = null },
                    requestedOpenOtpVault = requestedOpenOtpVault,
                    onConsumeRequestedOtpVault = { requestedOpenOtpVault = false }
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIncomingIntent(intent)
    }

    private fun handleIncomingIntent(intent: Intent?) {
        if (intent == null) return
        if (intent.action == Intent.ACTION_SEND && intent.type?.startsWith("image/") == true) {
            val uri: Uri? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
            } else {
                @Suppress("DEPRECATION")
                intent.getParcelableExtra(Intent.EXTRA_STREAM)
            }
            if (uri != null) {
                incomingSharedImageUris = listOf(uri)
            }
            return
        }
        if (intent.action == Intent.ACTION_SEND_MULTIPLE && intent.type?.startsWith("image/") == true) {
            val uris: List<Uri> = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java).orEmpty()
            } else {
                @Suppress("DEPRECATION")
                intent.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM).orEmpty()
            }
            if (uris.isNotEmpty()) {
                incomingSharedImageUris = uris.take(25)
            }
            return
        }
        if (intent.getBooleanExtra(LedgerNotificationHelper.EXTRA_OPEN_OTP_VAULT, false)) {
            requestedOpenOtpVault = true
        }
        if (intent.hasExtra(LedgerNotificationHelper.EXTRA_OPEN_CALENDAR_SUBTAB)) {
            requestedCalendarSubTabFromIntent = intent.getIntExtra(LedgerNotificationHelper.EXTRA_OPEN_CALENDAR_SUBTAB, 0).coerceIn(0, 5)
        }
        if (intent.hasExtra(LedgerNotificationHelper.EXTRA_OPEN_TAB)) {
            requestedTabIndex = intent.getIntExtra(LedgerNotificationHelper.EXTRA_OPEN_TAB, 0).coerceIn(0, 3)
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AutoLedgerMainScreen(
    prefs: Prefs,
    themeMode: String,
    accentTheme: String,
    hideAmounts: Boolean,
    onChangeThemeMode: (String) -> Unit,
    onChangeAccentTheme: (String) -> Unit,
    onChangeHideAmounts: (Boolean) -> Unit,
    incomingSharedImageUris: List<Uri>,
    onConsumeSharedImages: () -> Unit,
    requestedTabIndex: Int?,
    onConsumeRequestedTab: () -> Unit,
    requestedCalendarSubTabFromIntent: Int? = null,
    onConsumeRequestedCalendarSubTabFromIntent: () -> Unit = {},
    requestedOpenOtpVault: Boolean,
    onConsumeRequestedOtpVault: () -> Unit
) {
    val context = LocalContext.current
    val sem = LocalLedgerColors.current
    val db = remember { LedgerDbHelper.getInstance(context) }
    val cache = remember { OverviewCache(context) }
    val scheduleCache = remember { ScheduleCache(context) }
    val backendClient = remember(prefs) { BackendClient(prefs) }
    val scope = rememberCoroutineScope()

    val pagerState = rememberPagerState(initialPage = 0, pageCount = { 4 })
    var selectedYm by remember { mutableStateOf(OverviewParser.currentYm()) }
    var selectedOwner by remember { mutableStateOf("me") } // me | custody
    var refreshTrigger by remember { mutableIntStateOf(0) }

    val dataVersion by db.dataVersion.collectAsState()
    var pendingCount by remember { mutableIntStateOf(0) }
    var overview by remember { mutableStateOf<MonthlyOverviewData?>(null) }
    var isLoadingOverview by remember { mutableStateOf(false) }
    var overviewError by remember { mutableStateOf<String?>(null) }
    var recurringRules by remember { mutableStateOf<List<RecurringRuleItem>>(emptyList()) }
    var subscriptions by remember { mutableStateOf<List<SubscriptionItem>>(emptyList()) }
    var phonePlans by remember { mutableStateOf<List<PhonePlanItem>>(emptyList()) }
    var creditBills by remember { mutableStateOf<List<CreditBillItem>>(emptyList()) }
    var friendLoans by remember { mutableStateOf<List<FriendLoanItem>>(emptyList()) }
    var pickupCodes by remember { mutableStateOf<List<PickupCodeItem>>(emptyList()) }
    var pickupCodesLoaded by remember { mutableStateOf(false) }
    var showAddPickupDialog by remember { mutableStateOf(false) }
    var inspectingPickupCode by remember { mutableStateOf<PickupCodeItem?>(null) }
    var commitmentYm by remember { mutableStateOf(OverviewParser.currentYm()) }
    var commitmentSummary by remember { mutableStateOf<MonthlyCommitmentSummary?>(null) }
    var isLoadingCommitment by remember { mutableStateOf(false) }
    var budgetPlanYm by remember { mutableStateOf(OverviewParser.shiftYm(OverviewParser.currentYm(), 1)) }
    var budgetPlan by remember { mutableStateOf<BudgetPlanData?>(null) }
    var plannedExpenses by remember { mutableStateOf<List<PlannedExpenseItem>>(emptyList()) }
    var requestedCalendarSubTab by remember { mutableStateOf<Int?>(null) }
    var subScanTrigger by remember { mutableIntStateOf(0) }
    var subAddTrigger by remember { mutableIntStateOf(0) }

    var showManualAddMode by remember { mutableStateOf<String?>(null) }
    var smartManualPrefill by remember { mutableStateOf<SmartTransactionDraft?>(null) }
    var smartManualBanner by remember { mutableStateOf<(@Composable () -> Unit)?>(null) }
    var showBudgetDialog by remember { mutableStateOf(false) }
    var showMyBalanceDialog by remember { mutableStateOf(false) }
    var showGlobalSearchDialog by remember { mutableStateOf(false) }
    var multiMonthMonths by remember { mutableIntStateOf(6) }
    var multiMonthTrend by remember { mutableStateOf<MultiMonthTrendData?>(null) }
    var isLoadingMultiMonth by remember { mutableStateOf(false) }
    var lastResumeRefreshMs by remember { mutableLongStateOf(0L) }
    var hasPassedInitialResume by remember { mutableStateOf(false) }
    var showHistoryImportDialog by remember { mutableStateOf(false) }
    var historyImportInitialTab by remember { mutableIntStateOf(0) }
    var showQuickAddSheet by remember { mutableStateOf(false) }
    var showUnifiedHubSheet by remember { mutableStateOf(false) }
    var unifiedHubUris by remember { mutableStateOf<List<Uri>>(emptyList()) }
    var unifiedHubMode by remember { mutableStateOf(UnifiedScanMode.AUTO) }
    var unifiedHubAutoStart by remember { mutableStateOf(false) }
    var showMerchantMemoryDialog by remember { mutableStateOf(false) }
    var scheduleBundle by remember { mutableStateOf(scheduleCache.loadBundle(prefs.currentUserId)) }
    var incomingScheduleImportUris by remember { mutableStateOf<List<Uri>>(emptyList()) }
    var historyImportInitialUris by remember { mutableStateOf<List<Uri>>(emptyList()) }
    var historyImportAutoStart by remember { mutableStateOf(false) }
    var historyImportPreOcr by remember { mutableStateOf<Map<Int, List<String>>>(emptyMap()) }
    var historyImportBanner by remember { mutableStateOf<(@Composable () -> Unit)?>(null) }
    var smartPickupPrefill by remember { mutableStateOf<SmartPickupDraft?>(null) }
    var smartPickupBanner by remember { mutableStateOf<(@Composable () -> Unit)?>(null) }
    var multiPickupCandidates by remember { mutableStateOf<List<SmartPickupDraft>>(emptyList()) }
    var multiPickupBanner by remember { mutableStateOf<(@Composable () -> Unit)?>(null) }
    var incomingSubDraft by remember { mutableStateOf<SubscriptionDraft?>(null) }
    var incomingSubBanner by remember { mutableStateOf<(@Composable () -> Unit)?>(null) }

    // 全局非阻塞截图上传卡片 -> 顶部横条扫描 -> 绿线成圆打勾 -> 三段收尾动效状态
    var morphState by remember { mutableStateOf(ScreenshotMorphState()) }
    var smartScanJob by remember { mutableStateOf<Job?>(null) }

    fun cancelMorphScan() {
        smartScanJob?.cancel()
        smartScanJob = null
        val cur = morphState
        if (cur.stage == ScreenshotMorphStage.IDLE) return
        scope.launch {
            morphState = cur.copy(stage = ScreenshotMorphStage.EXIT_BAR)
            delay(310L)
            delay(40L)
            morphState = cur.copy(stage = ScreenshotMorphStage.COLLAPSE_SPACER)
            delay(320L)
            morphState = ScreenshotMorphState()
        }
    }

    suspend fun completeMorphAndReveal(
        scanId: Long,
        doneTitle: String,
        doneSubtitle: String,
        onReveal: () -> Unit
    ) {
        if (morphState.id != scanId) return
        // 确保先停留在横条态再展开绿线成圆动画
        if (morphState.stage == ScreenshotMorphStage.CARD_UPLOAD) {
            morphState = morphState.copy(stage = ScreenshotMorphStage.BAR_SCANNING)
            delay(380L)
        }
        if (morphState.id != scanId) return
        // 幕 4：Apple Pay 绿线卷圆打勾轻弹
        morphState = morphState.copy(
            stage = ScreenshotMorphStage.SUCCESS,
            doneTitle = doneTitle,
            doneSubtitle = doneSubtitle
        )
        delay(1120L)
        if (morphState.id != scanId) return
        // 幕 5a：横条先独自上滑退进 TopAppBar 背后（让位槽锁死不重叠）
        morphState = morphState.copy(stage = ScreenshotMorphStage.EXIT_BAR)
        delay(320L)
        delay(40L)
        if (morphState.id != scanId) return
        // 幕 5b：横条彻底消失后，主页面弹簧平滑上移归位
        morphState = morphState.copy(stage = ScreenshotMorphStage.COLLAPSE_SPACER)
        delay(330L)
        if (morphState.id != scanId) return
        // 幕 5c：主页面完全落定后，最后弹出底部/结果确认卡片
        morphState = ScreenshotMorphState()
        onReveal()
    }

    fun buildSmartDoneSummary(res: SmartScreenshotResult): Pair<String, String> = when (res.scene) {
        SmartScreenshotScene.SUBSCRIPTION -> {
            val s = res.subscription
            val name = s?.name?.ifBlank { "会员订阅" } ?: "会员订阅"
            val price = if ((s?.amountCents ?: 0L) > 0L) " · ¥${fmtCents(s!!.amountCents)}" else ""
            val exp = s?.expireDate?.takeIf { it.isNotBlank() }?.let { " · $it 到期" } ?: ""
            "识别成功 · 会员订阅" to "$name$exp$price"
        }
        SmartScreenshotScene.LEDGER_BILLS -> {
            "识别成功 · 多笔账本明细" to "即将进入批量解析与去重比对"
        }
        SmartScreenshotScene.PICKUP_SMS -> {
            val n = res.pickupCodes.size
            val preview = res.pickupCodes.take(2).joinToString("、") { it.code }
            "识别成功 · 快递取件码" to if (n > 0) "发现 $n 个包裹：$preview" else "已提取取件信息"
        }
        SmartScreenshotScene.SINGLE_TX -> {
            val t = res.transaction
            val m = t?.merchant?.ifBlank { "单笔交易" } ?: "单笔交易"
            val a = if ((t?.amountCents ?: 0L) > 0L) " ¥${fmtCents(t!!.amountCents)}" else ""
            "识别成功 · 动账记录" to "$m$a"
        }
    }

    var editingTx by remember { mutableStateOf<ServerTransactionItem?>(null) }
    var availableUpdate by remember { mutableStateOf<AppUpdateInfo?>(null) }
    var showUpdateDialog by remember { mutableStateOf(false) }
    var notifyAppUpdate by remember { mutableStateOf(prefs.notifyAppUpdate) }

    fun clearAllSmartResultDialogs() {
        showManualAddMode = null
        smartManualPrefill = null
        smartManualBanner = null
        showAddPickupDialog = false
        smartPickupPrefill = null
        smartPickupBanner = null
        multiPickupCandidates = emptyList()
        multiPickupBanner = null
        showHistoryImportDialog = false
        historyImportInitialUris = emptyList()
        historyImportAutoStart = false
        historyImportPreOcr = emptyMap()
        historyImportBanner = null
        incomingSubDraft = null
        incomingSubBanner = null
    }

    fun toSubscriptionDraft(
        parsed: com.autoledger.data.ParsedScreenshotResult?,
        ocrLines: List<String>
    ): SubscriptionDraft {
        if (parsed != null) {
            val hintIsAuto = parsed.renewModeHint == "auto"
            val needsChoice = parsed.renewModeHint == "unknown"
            return SubscriptionDraft(
                name = parsed.name,
                amountCents = parsed.amountCents,
                priceEstimated = parsed.priceEstimated,
                priceSource = parsed.priceSource,
                billingCycle = parsed.billingCycle,
                expireDate = parsed.expireDate.ifBlank { defaultSubscriptionExpireDate() },
                renewMode = if (hintIsAuto) "auto" else "manual",
                renewModeNeedsChoice = needsChoice,
                planRenew = hintIsAuto,
                remindDaysBefore = 5,
                category = parsed.category,
                owner = selectedOwner,
                note = parsed.note,
                recognizedBy = parsed.recognizedBy,
                ocrPreview = ocrLines.take(6).joinToString(" | ").take(180)
            )
        }
        val local = SubscriptionOcrParser.parse(ocrLines)
        val hintIsAuto = local.renewModeHint == "auto"
        return SubscriptionDraft(
            name = local.name,
            amountCents = local.amountCents,
            priceEstimated = local.priceEstimated,
            priceSource = local.priceSource,
            billingCycle = local.billingCycle,
            expireDate = local.expireDate,
            renewMode = if (hintIsAuto) "auto" else "manual",
            renewModeNeedsChoice = local.renewModeHint == "unknown",
            planRenew = hintIsAuto,
            remindDaysBefore = 5,
            category = local.category,
            owner = selectedOwner,
            note = local.note,
            recognizedBy = "本地离线 OCR",
            ocrPreview = local.rawPreview
        )
    }

    fun launchSubscriptionMorphScan(uri: Uri) {
        smartScanJob?.cancel()
        val scanId = System.currentTimeMillis()
        morphState = ScreenshotMorphState(
            id = scanId,
            stage = ScreenshotMorphStage.CARD_UPLOAD,
            imageUri = uri,
            badge = "VIP",
            title = "已收到会员截图 · 正在上传",
            subtitle = "本机离线 OCR 扫字并准备上传..."
        )
        smartScanJob = scope.launch {
            val morphTimer = launch {
                delay(780L)
                if (morphState.id == scanId && morphState.stage == ScreenshotMorphStage.CARD_UPLOAD) {
                    morphState = morphState.copy(
                        stage = ScreenshotMorphStage.BAR_SCANNING,
                        title = "DeepSeek 正在识别会员信息...",
                        subtitle = "提取名称、到期日并核对参考价"
                    )
                }
            }
            try {
                val ocrLines = withTimeoutOrNull(5000L) { recognizeScreenshotVisualLines(context, uri) }.orEmpty()
                if (morphState.id == scanId && morphState.stage == ScreenshotMorphStage.BAR_SCANNING) {
                    morphState = morphState.copy(
                        title = "DeepSeek 正在分析会员信息...",
                        subtitle = "正在核对到期日与参考续费价"
                    )
                }
                val base64Jpeg = withContext(Dispatchers.IO) { encodeImageUriToCompressedBase64(context, uri) }
                val hybridRes = withContext(Dispatchers.IO) {
                    if (base64Jpeg.isNotBlank() || ocrLines.isNotEmpty()) {
                        backendClient.parseSubscriptionScreenshotHybrid(
                            imageBase64 = base64Jpeg,
                            mimeType = "image/jpeg",
                            ocrLines = ocrLines
                        )
                    } else null
                }
                morphTimer.cancel()
                val draft = toSubscriptionDraft(hybridRes, ocrLines)
                val priceTxt = if (draft.amountCents > 0L) " · ¥${fmtCents(draft.amountCents)}" else ""
                val doneSub = "${draft.name.ifBlank { "会员订阅" }} · ${draft.expireDate} 到期$priceTxt"
                completeMorphAndReveal(
                    scanId = scanId,
                    doneTitle = "识别成功 · 会员订阅",
                    doneSubtitle = doneSub
                ) {
                    incomingSubBanner = null
                    incomingSubDraft = draft
                }
            } catch (_: CancellationException) {
                morphTimer.cancel()
            } catch (e: Exception) {
                morphTimer.cancel()
                cancelMorphScan()
                Toast.makeText(context, "会员识别失败：${e.message}", Toast.LENGTH_SHORT).show()
            }
        }
    }

    fun routeSmartSession(session: SharedScreenshotSession, targetScene: SmartScreenshotScene) {
        clearAllSmartResultDialogs()
        val banner: @Composable () -> Unit = {
            SmartSceneSwitchBar(
                currentScene = targetScene,
                reason = if (targetScene == session.lastResult.scene) session.lastResult.reason else "已手动切换识别模式",
                recognizedBy = session.lastResult.recognizedBy,
                onSwitchScene = { nextScene -> routeSmartSession(session, nextScene) }
            )
        }

        when (targetScene) {
            SmartScreenshotScene.PICKUP_SMS -> {
                val codes = session.lastResult.pickupCodes.ifEmpty {
                    PickupCodeParser.parseAll("", session.ocrLines.joinToString("\n")).map {
                        SmartPickupDraft(
                            code = it.code,
                            station = it.station,
                            carrier = it.carrier,
                            rawText = it.rawText
                        )
                    }
                }
                scope.launch { pagerState.scrollToPage(0) }
                if (codes.size >= 2) {
                    multiPickupBanner = banner
                    multiPickupCandidates = codes
                } else {
                    val first = codes.firstOrNull()
                    smartPickupPrefill = first ?: SmartPickupDraft(
                        code = "",
                        rawText = session.ocrLines.joinToString("\n").take(260)
                    )
                    smartPickupBanner = banner
                    showAddPickupDialog = true
                }
            }

            SmartScreenshotScene.SINGLE_TX -> {
                val tx = session.lastResult.transaction
                    ?: SmartScreenshotClassifier.extractSingleTransaction(session.ocrLines)
                    ?: SmartTransactionDraft(amountCents = 0L)
                scope.launch { pagerState.scrollToPage(0) }
                smartManualPrefill = tx
                smartManualBanner = banner
                showManualAddMode = if (tx.direction == "income") "me_income" else "me_expense"
            }

            SmartScreenshotScene.LEDGER_BILLS -> {
                historyImportInitialUris = listOf(session.uri)
                historyImportAutoStart = true
                historyImportPreOcr = mapOf(0 to session.ocrLines)
                historyImportBanner = banner
                showHistoryImportDialog = true
            }

            SmartScreenshotScene.SUBSCRIPTION -> {
                val existingSub = session.lastResult.subscription
                if (existingSub != null) {
                    incomingSubBanner = banner
                    incomingSubDraft = toSubscriptionDraft(existingSub, session.ocrLines)
                    scope.launch { pagerState.scrollToPage(2) }
                } else {
                    // 从其它场景手动切换到会员订阅：使用顶部非阻塞横条精扫会员信息
                    smartScanJob?.cancel()
                    val scanId = System.currentTimeMillis()
                    morphState = ScreenshotMorphState(
                        id = scanId,
                        stage = ScreenshotMorphStage.BAR_SCANNING,
                        imageUri = session.uri,
                        badge = "VIP",
                        title = "DeepSeek 正在识别会员信息...",
                        subtitle = "提取名称、到期日并核对续费价"
                    )
                    smartScanJob = scope.launch {
                        try {
                            val subParsed = withContext(Dispatchers.IO) {
                                backendClient.parseSubscriptionScreenshotHybrid(
                                    imageBase64 = session.imageBase64,
                                    mimeType = "image/jpeg",
                                    ocrLines = session.ocrLines
                                )
                            }
                            val draft = toSubscriptionDraft(subParsed, session.ocrLines)
                            val updatedSession = session.copy(
                                lastResult = session.lastResult.copy(subscription = subParsed)
                            )
                            val updatedBanner: @Composable () -> Unit = {
                                SmartSceneSwitchBar(
                                    currentScene = SmartScreenshotScene.SUBSCRIPTION,
                                    reason = "已切换为会员订阅识别",
                                    recognizedBy = subParsed?.recognizedBy ?: "本地离线 OCR",
                                    onSwitchScene = { next -> routeSmartSession(updatedSession, next) }
                                )
                            }
                            val priceTxt = if (draft.amountCents > 0L) " · ¥${fmtCents(draft.amountCents)}" else ""
                            completeMorphAndReveal(
                                scanId = scanId,
                                doneTitle = "识别成功 · 会员订阅",
                                doneSubtitle = "${draft.name.ifBlank { "会员订阅" }} · ${draft.expireDate}$priceTxt"
                            ) {
                                incomingSubBanner = updatedBanner
                                incomingSubDraft = draft
                                scope.launch { pagerState.scrollToPage(2) }
                            }
                        } catch (_: CancellationException) {
                            // cancelMorphScan handles exit
                        } catch (e: Exception) {
                            cancelMorphScan()
                            Toast.makeText(context, "会员识别失败：${e.message}", Toast.LENGTH_SHORT).show()
                        }
                    }
                }
            }
        }
    }

    LaunchedEffect(incomingSharedImageUris) {
        if (incomingSharedImageUris.isEmpty()) return@LaunchedEffect
        val uris = incomingSharedImageUris
        onConsumeSharedImages()
        unifiedHubUris = uris.take(25)
        unifiedHubMode = UnifiedScanMode.AUTO
        unifiedHubAutoStart = true
        showUnifiedHubSheet = true
    }

    val watcherOtpStatus by OtpArrivalWatcher.latestStatus.collectAsState()
    var otpStatus by remember { mutableStateOf(OtpStatusData()) }
    var showOtpVaultDialog by remember { mutableStateOf(false) }
    var otpRefreshTrigger by remember { mutableIntStateOf(0) }

    LaunchedEffect(watcherOtpStatus) {
        otpStatus = watcherOtpStatus
    }

    LaunchedEffect(requestedOpenOtpVault) {
        if (requestedOpenOtpVault) {
            showOtpVaultDialog = true
            onConsumeRequestedOtpVault()
        }
    }

    var currentUserId by remember { mutableStateOf(prefs.currentUserId) }
    var currentUsername by remember { mutableStateOf(prefs.currentUsername) }
    var currentDisplayName by remember { mutableStateOf(prefs.currentDisplayName) }
    var isAdminUser by remember { mutableStateOf(prefs.isAdminUser) }
    var authMe by remember { mutableStateOf<AuthMeData?>(null) }

    LaunchedEffect(requestedTabIndex) {
        val target = requestedTabIndex ?: return@LaunchedEffect
        pagerState.scrollToPage(target.coerceIn(0, 3))
        onConsumeRequestedTab()
    }

    LaunchedEffect(requestedCalendarSubTabFromIntent) {
        val sub = requestedCalendarSubTabFromIntent ?: return@LaunchedEffect
        requestedCalendarSubTab = sub
        onConsumeRequestedCalendarSubTabFromIntent()
    }

    LaunchedEffect(Unit) {
        OtpArrivalWatcher.ensureRunning(context)
        SmsInboxObserver.ensureRegistered(context)
    }

    // 仅在完成首次加载后再同步刷新超级岛与状态栏胶囊（避免启动瞬间 emptyList 误清除已有常驻通知）
    LaunchedEffect(pickupCodes, pickupCodesLoaded) {
        if (!pickupCodesLoaded) return@LaunchedEffect
        withContext(Dispatchers.IO) {
            LedgerNotificationHelper.syncPickupLiveNotification(context, pickupCodes, alertOnNew = false)
        }
    }

    // 静默同步热配置规则（0KB 免发包生效）并检查是否有新版增量/全量 OTA
    LaunchedEffect(refreshTrigger) {
        withContext(Dispatchers.IO) {
            AppUpdater.syncHotRules(prefs)
            val (upd, _) = AppUpdater.checkLatestUpdate(prefs, context)
            if (upd != null && upd.hasNewerVersion()) {
                withContext(Dispatchers.Main) { availableUpdate = upd }
            }
        }
    }

    // 切回前台自动静默刷新（8 秒防抖），发件机刚上云的待确认账单无需手动下拉立刻可见
    DisposableEffect(context) {
        val lifecycleOwner = context as? LifecycleOwner
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                val nowMs = System.currentTimeMillis()
                if (!hasPassedInitialResume) {
                    hasPassedInitialResume = true
                    lastResumeRefreshMs = nowMs
                } else if (nowMs - lastResumeRefreshMs >= 8_000L) {
                    lastResumeRefreshMs = nowMs
                    refreshTrigger++
                }
            }
        }
        lifecycleOwner?.lifecycle?.addObserver(observer)
        onDispose {
            lifecycleOwner?.lifecycle?.removeObserver(observer)
        }
    }

    // 多月收支趋势懒加载（近 6 个月 / 近 12 个月）
    LaunchedEffect(selectedYm, selectedOwner, multiMonthMonths, refreshTrigger) {
        isLoadingMultiMonth = true
        val (trend, _) = withContext(Dispatchers.IO) {
            backendClient.fetchMultiMonthTrend(
                months = multiMonthMonths,
                endYm = selectedYm,
                owner = selectedOwner
            )
        }
        if (trend != null) {
            multiMonthTrend = trend
        }
        isLoadingMultiMonth = false
    }

    // 轻量检查云端是否有新的加密验证码到达（只拉取到达信号，绝不自动拉取/解密密文）
    LaunchedEffect(refreshTrigger, otpRefreshTrigger) {
        withContext(Dispatchers.IO) {
            val (st, _) = BackendClient(prefs).fetchOtpStatus()
            if (st != null) {
                OtpArrivalWatcher.updateExternalStatus(st)
                withContext(Dispatchers.Main) { otpStatus = st }
            }
        }
    }

    // 统一刷新：先秒级展示离线缓存 + 叠加本机未同步新支出，再拉取当前账号的独立账单与各类清单
    LaunchedEffect(selectedYm, selectedOwner, dataVersion, refreshTrigger) {
        pendingCount = withContext(Dispatchers.IO) { db.countPendingSync() }
        val (startMs, endMs) = OverviewParser.monthBoundsMs(selectedYm)
        val cachedUid = currentUserId

        val cachedOverlay = withContext(Dispatchers.IO) {
            val cached = cache.load(selectedYm, selectedOwner, userId = cachedUid)
            val unsynced = db.listUnsyncedForMonth(startMs, endMs, selectedOwner)
            val unsyncedPending = db.listAllUnsyncedPendingConfirm()
            OverviewParser.overlayLocalUnsynced(cached, selectedYm, selectedOwner, unsynced, unsyncedPending)
        }
        overview = cachedOverlay
        pickupCodes = withContext(Dispatchers.IO) { db.listLocalPickupCodes() }
        pickupCodesLoaded = true

        isLoadingOverview = true
        withContext(Dispatchers.IO) {
            supervisorScope {
                val authDeferred = async {
                    val (me, _) = backendClient.fetchAuthMe()
                    if (me != null) {
                        prefs.updateCurrentUserMeta(me.user.id, me.user.username, me.user.displayName, me.user.isAdmin)
                        withContext(Dispatchers.Main) {
                            authMe = me
                            currentUserId = me.user.id
                            currentUsername = me.user.username
                            currentDisplayName = me.user.displayName
                            isAdminUser = me.user.isAdmin
                        }
                        me.user.id
                    } else {
                        cachedUid
                    }
                }

                // 并发直拉本月总览：1×RTT 即刻渲染首屏，再结合最新账号 ID 落盘离线缓存
                launch {
                    val (fresh, rawJson, err) = backendClient.fetchMonthlyOverview(selectedYm, selectedOwner)
                    val unsynced = db.listUnsyncedForMonth(startMs, endMs, selectedOwner)
                    val unsyncedPending = db.listAllUnsyncedPendingConfirm()
                    if (fresh != null && rawJson != null) {
                        // 若他机已确认某笔账单，顺手清掉本机可能残留的待确认通知
                        fresh.transactions.forEach { t ->
                            if (t.clientEventId.isNotBlank()) {
                                LedgerNotificationHelper.cancelNotification(context, t.clientEventId)
                            }
                        }
                        val merged = OverviewParser.overlayLocalUnsynced(fresh, selectedYm, selectedOwner, unsynced, unsyncedPending)
                        withContext(Dispatchers.Main) {
                            overview = merged
                            overviewError = null
                        }
                        val activeUid = authDeferred.await()
                        cache.save(selectedYm, selectedOwner, rawJson, userId = activeUid)
                    } else {
                        withContext(Dispatchers.Main) {
                            overviewError = err
                        }
                    }
                }

                launch {
                    val (rules, _) = backendClient.fetchRecurringRules()
                    if (rules != null) {
                        withContext(Dispatchers.Main) { recurringRules = rules }
                    }
                }

                launch {
                    val (subs, _) = backendClient.fetchSubscriptions()
                    if (subs != null) {
                        withContext(Dispatchers.Main) { subscriptions = subs }
                    }
                }

                launch {
                    val (phones, _) = backendClient.fetchPhonePlans()
                    if (phones != null) {
                        withContext(Dispatchers.Main) { phonePlans = phones }
                    }
                }

                launch {
                    val (credits, _) = backendClient.fetchCreditBills()
                    if (credits != null) {
                        withContext(Dispatchers.Main) { creditBills = credits }
                    }
                }

                launch {
                    val (loans, _) = backendClient.fetchFriendLoans()
                    if (loans != null) {
                        withContext(Dispatchers.Main) { friendLoans = loans }
                    }
                }

                launch {
                    // 先补传本机离线捕获/修改的取件码，再拉取云端最新取件码并刷新本地离线缓存
                    PickupCodePipeline.syncPendingPickupCodes(context)
                    val (remotePickups, _) = backendClient.fetchPickupCodes(includePicked = true, limit = 80)
                    if (remotePickups != null) {
                        val mergedPickups = db.replaceSyncedPickupCacheAndMerge(remotePickups)
                        withContext(Dispatchers.Main) { pickupCodes = mergedPickups }
                    } else {
                        val localPickups = db.listLocalPickupCodes()
                        withContext(Dispatchers.Main) { pickupCodes = localPickups }
                    }
                }

                launch {
                    val planned = backendClient.fetchPlannedExpenses(owner = selectedOwner, includeSettled = false)
                    if (planned != null) {
                        withContext(Dispatchers.Main) { plannedExpenses = planned }
                    }
                }

                launch {
                    val (sb, _) = backendClient.fetchScheduleBundle()
                    if (sb != null) {
                        val activeUid = authDeferred.await()
                        scheduleCache.saveBundle(activeUid, sb)
                        withContext(Dispatchers.Main) { scheduleBundle = sb }
                        CourseLedgerWidgetProvider.updateAllWidgets(context)
                    }
                }
            }
        }
        isLoadingOverview = false
    }

    // 同步当前月净支出、隐私打码状态到 2×2 桌面小组件离线快照并实时刷新桌面视图
    LaunchedEffect(overview, selectedYm, selectedOwner, hideAmounts, scheduleBundle) {
        if (selectedYm == OverviewParser.currentYm() && selectedOwner == "me") {
            overview?.summary?.let { s ->
                scheduleCache.saveLedgerSnapshot(s.netExpenseCents, hideAmounts)
            }
        } else {
            scheduleCache.saveLedgerSnapshot(scheduleCache.loadLedgerSnapshot().monthNetExpenseCents, hideAmounts)
        }
        withContext(Dispatchers.IO) {
            CourseLedgerWidgetProvider.updateAllWidgets(context)
        }
    }

    LaunchedEffect(commitmentYm, selectedOwner, refreshTrigger) {
        isLoadingCommitment = true
        withContext(Dispatchers.IO) {
            val summary = backendClient.fetchMonthlyCommitmentSummary(commitmentYm, selectedOwner)
            if (summary != null) {
                withContext(Dispatchers.Main) { commitmentSummary = summary }
            }
        }
        isLoadingCommitment = false
    }

    LaunchedEffect(budgetPlanYm, selectedOwner, refreshTrigger) {
        withContext(Dispatchers.IO) {
            val bPlan = backendClient.fetchBudgetPlan(ym = budgetPlanYm, owner = selectedOwner)
            if (bPlan != null) {
                withContext(Dispatchers.Main) { budgetPlan = bPlan }
            }
        }
    }

    val dueSoonCount = remember(subscriptions, phonePlans, creditBills, friendLoans) {
        subscriptions.count { it.enabled && it.isDueSoon } +
            phonePlans.count { it.enabled && it.isDueSoon } +
            creditBills.count { it.enabled && it.isDueSoon } +
            friendLoans.count { it.enabled && !it.isPaid && it.isDueSoon }
    }
    val currentPage = pagerState.currentPage
    var showOwnerDropdown by remember { mutableStateOf(false) }
    val triggerManualRefresh = {
        if (pendingCount > 0) {
            SyncWorker.enqueueNow(context)
        }
        refreshTrigger++
        Toast.makeText(
            context,
            if (pendingCount > 0) "已触发补传并刷新账单" else "正在刷新最新账单",
            Toast.LENGTH_SHORT
        ).show()
    }
    val isSyncingNow = isLoadingOverview || isLoadingCommitment
    val syncRotation = if (isSyncingNow) {
        val transition = rememberInfiniteTransition(label = "topbar_sync_spin")
        val deg by transition.animateFloat(
            initialValue = 0f,
            targetValue = 360f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 900, easing = LinearEasing)
            ),
            label = "topbar_sync_deg"
        )
        deg
    } else {
        0f
    }

    Scaffold(
        containerColor = sem.pageBg,
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = sem.pageBg,
                    scrolledContainerColor = sem.pageBg,
                    titleContentColor = sem.textPrimary,
                    actionIconContentColor = sem.textPrimary
                ),
                title = {
                    AnimatedContent(
                        targetState = currentPage,
                        transitionSpec = {
                            (slideInVertically(animationSpec = PulseMotion.interactiveSpring()) { it / 5 } +
                                fadeIn(tween(190))) togetherWith
                                (slideOutVertically(animationSpec = tween(130)) { -it / 6 } +
                                    fadeOut(tween(120)))
                        },
                        label = "topbar_title_morph"
                    ) { page ->
                        when (page) {
                            0 -> {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    IconButton(
                                        onClick = { selectedYm = OverviewParser.shiftYm(selectedYm, -1) },
                                        modifier = Modifier.size(34.dp)
                                    ) {
                                        Icon(LedgerIcons.ChevronLeft, contentDescription = "上月", tint = sem.textMuted, modifier = Modifier.size(20.dp))
                                    }
                                    AnimatedContent(
                                        targetState = selectedYm,
                                        transitionSpec = {
                                            PulseMotion.directionalSlide(forward = targetState >= initialState, fraction = 0.25f)
                                        },
                                        label = "topbar_ym_slide"
                                    ) { ym ->
                                        Text(
                                            text = formatYmLabel(ym),
                                            style = PulseType.titleSmall,
                                            color = sem.textPrimary,
                                            maxLines = 1,
                                            softWrap = false
                                        )
                                    }
                                    IconButton(
                                        onClick = { selectedYm = OverviewParser.shiftYm(selectedYm, 1) },
                                        modifier = Modifier.size(34.dp)
                                    ) {
                                        Icon(LedgerIcons.ChevronRight, contentDescription = "下月", tint = sem.textMuted, modifier = Modifier.size(20.dp))
                                    }
                                }
                            }
                            1 -> {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Text("日历与规划", style = PulseType.title, color = sem.textPrimary, maxLines = 1, softWrap = false)
                                    Text(
                                        text = formatYmLabel(selectedYm),
                                        style = PulseType.meta,
                                        color = sem.textMuted,
                                        maxLines = 1,
                                        softWrap = false
                                    )
                                }
                            }
                            2 -> {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Text("会员与账单", style = PulseType.title, color = sem.textPrimary, maxLines = 1, softWrap = false)
                                    Text(
                                        text = "${subscriptions.size + phonePlans.size + creditBills.size + friendLoans.size} 项",
                                        style = PulseType.meta,
                                        color = sem.textMuted,
                                        maxLines = 1,
                                        softWrap = false
                                    )
                                }
                            }
                            else -> {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Text("设置", style = PulseType.title, color = sem.textPrimary, maxLines = 1, softWrap = false)
                                    Text(
                                        text = "$currentDisplayName · ${prefs.deviceName}",
                                        style = PulseType.meta,
                                        color = sem.textMuted,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                        }
                    }
                },
                actions = {
                    AnimatedVisibility(
                        visible = currentPage == 0,
                        enter = scaleIn(initialScale = 0.90f, animationSpec = PulseMotion.interactiveSpring()) + fadeIn(tween(180)),
                        exit = scaleOut(targetScale = 0.90f, animationSpec = tween(120)) + fadeOut(tween(120))
                    ) {
                        val custodyFullName = overview?.custodySummary?.name ?: "亲属卡"
                        val custodyLabel = custodyFullName.take(3)
                        val isCustodyOwner = selectedOwner == "custody"
                        val ownerPillShape = RoundedCornerShape(10.dp)
                        val ownerBg by animateColorAsState(
                            targetValue = if (isCustodyOwner) sem.custodySoftBg else sem.cardBg,
                            animationSpec = PulseMotion.interactiveSpring(),
                            label = "owner_pill_bg"
                        )
                        val ownerBorder by animateColorAsState(
                            targetValue = if (isCustodyOwner) sem.custodyText.copy(alpha = 0.42f) else sem.border,
                            animationSpec = PulseMotion.interactiveSpring(),
                            label = "owner_pill_border"
                        )
                        val ownerFg by animateColorAsState(
                            targetValue = if (isCustodyOwner) sem.custodyText else sem.textPrimary,
                            animationSpec = PulseMotion.interactiveSpring(),
                            label = "owner_pill_fg"
                        )
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Box {
                                Row(
                                    modifier = Modifier
                                        .height(32.dp)
                                        .clip(ownerPillShape)
                                        .background(ownerBg)
                                        .border(BorderStroke(0.75.dp, ownerBorder), ownerPillShape)
                                        .clickable { showOwnerDropdown = true }
                                        .padding(start = 10.dp, end = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(2.dp)
                                ) {
                                    Text(
                                        text = if (isCustodyOwner) custodyLabel else "我的",
                                        style = PulseType.tab,
                                        color = ownerFg,
                                        maxLines = 1,
                                        softWrap = false
                                    )
                                    PulseRotatingChevron(
                                        expanded = showOwnerDropdown,
                                        tint = if (isCustodyOwner) sem.custodyText else sem.textMuted,
                                        size = 16.dp
                                    )
                                }
                                DropdownMenu(
                                    expanded = showOwnerDropdown,
                                    onDismissRequest = { showOwnerDropdown = false },
                                    containerColor = sem.raisedBg,
                                    shape = RoundedCornerShape(14.dp),
                                    border = BorderStroke(0.75.dp, sem.borderStrong)
                                ) {
                                    DropdownMenuItem(
                                        text = {
                                            Text(
                                                text = "我的账本",
                                                style = PulseType.body,
                                                color = if (!isCustodyOwner) sem.textPrimary else sem.textSecondary
                                            )
                                        },
                                        trailingIcon = if (!isCustodyOwner) {
                                            {
                                                Icon(
                                                    imageVector = Icons.Default.Check,
                                                    contentDescription = null,
                                                    tint = sem.accent,
                                                    modifier = Modifier.size(16.dp)
                                                )
                                            }
                                        } else null,
                                        onClick = {
                                            selectedOwner = "me"
                                            showOwnerDropdown = false
                                        }
                                    )
                                    DropdownMenuItem(
                                        text = {
                                            Row(
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                                            ) {
                                                Box(
                                                    modifier = Modifier
                                                        .size(7.dp)
                                                        .clip(CircleShape)
                                                        .background(sem.custodyText)
                                                )
                                                Text(
                                                    text = "$custodyFullName / 代管",
                                                    style = PulseType.body,
                                                    color = if (isCustodyOwner) sem.custodyText else sem.textSecondary
                                                )
                                            }
                                        },
                                        trailingIcon = if (isCustodyOwner) {
                                            {
                                                Icon(
                                                    imageVector = Icons.Default.Check,
                                                    contentDescription = null,
                                                    tint = sem.custodyText,
                                                    modifier = Modifier.size(16.dp)
                                                )
                                            }
                                        } else null,
                                        onClick = {
                                            selectedOwner = "custody"
                                            showOwnerDropdown = false
                                        }
                                    )
                                }
                            }
                            Spacer(Modifier.width(6.dp))
                        }
                    }
                    // 方案 C：一体连体双段胶囊 [🔒 | 🔄•]，与「我的 ▾」等高同描边，两侧均单击直达（全局一致，不再在会员页切换顶部胶囊）
                    val pillShape = RoundedCornerShape(10.dp)
                    Row(
                        modifier = Modifier
                            .padding(end = 12.dp)
                            .height(32.dp)
                            .clip(pillShape)
                            .background(sem.cardBg)
                            .border(BorderStroke(0.75.dp, sem.border), pillShape),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxHeight()
                                .background(if (otpStatus.count > 0) sem.selectedBg else Color.Transparent)
                                .clickable { showOtpVaultDialog = true }
                                .padding(horizontal = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Icon(
                                Icons.Default.Lock,
                                contentDescription = "加密验证码收件箱",
                                tint = if (otpStatus.count > 0) sem.accent else sem.textSecondary,
                                modifier = Modifier.size(15.dp)
                            )
                            if (otpStatus.count > 0) {
                                Text(
                                    text = "${otpStatus.count}",
                                    style = PulseType.caption,
                                    color = sem.accent,
                                    maxLines = 1,
                                    softWrap = false
                                )
                            }
                        }
                        Box(
                            modifier = Modifier
                                .width(0.75.dp)
                                .height(16.dp)
                                .background(sem.divider)
                        )
                        Box(
                            modifier = Modifier
                                .fillMaxHeight()
                                .clickable(onClick = triggerManualRefresh)
                                .padding(horizontal = 10.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    LedgerIcons.Sync,
                                    contentDescription = "同步并刷新",
                                    tint = if (pendingCount > 0) sem.warnText else sem.textSecondary,
                                    modifier = Modifier
                                        .size(16.dp)
                                        .graphicsLayer { rotationZ = syncRotation }
                                )
                                Box(
                                    modifier = Modifier
                                        .align(Alignment.TopEnd)
                                        .offset(x = 3.dp, y = (-2).dp)
                                        .size(6.dp)
                                        .clip(CircleShape)
                                        .background(if (pendingCount > 0) sem.warnText else sem.successText)
                                )
                            }
                        }
                    }
                }
            )
        },
        floatingActionButton = {
            AnimatedVisibility(
                visible = currentPage in 0..2,
                enter = scaleIn(initialScale = 0.72f, animationSpec = PulseMotion.snappySpring()) + fadeIn(tween(180)),
                exit = scaleOut(targetScale = 0.72f, animationSpec = tween(140)) + fadeOut(tween(120))
            ) {
                FloatingActionButton(
                    onClick = { showQuickAddSheet = true },
                    containerColor = sem.accent,
                    contentColor = sem.onAccent,
                    shape = RoundedCornerShape(16.dp),
                    modifier = Modifier.size(56.dp)
                ) {
                    Icon(Icons.Default.Add, contentDescription = "记账 / 识图导入")
                }
            }
        },
        bottomBar = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(sem.cardBg)
            ) {
                HorizontalDivider(thickness = 0.75.dp, color = sem.border)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .navigationBarsPadding()
                        .height(64.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    PulseBottomNavItem(
                        label = "月账单",
                        icon = LedgerIcons.PieChart,
                        selected = currentPage == 0,
                        badgeCount = 0,
                        modifier = Modifier.weight(1f),
                        onClick = { scope.launch { pagerState.scrollToPage(0) } }
                    )
                    PulseBottomNavItem(
                        label = "日历",
                        icon = LedgerIcons.CalendarMonth,
                        selected = currentPage == 1,
                        badgeCount = 0,
                        modifier = Modifier.weight(1f),
                        onClick = { scope.launch { pagerState.scrollToPage(1) } }
                    )
                    PulseBottomNavItem(
                        label = "会员",
                        icon = LedgerIcons.CardMembership,
                        selected = currentPage == 2,
                        badgeCount = dueSoonCount,
                        modifier = Modifier.weight(1f),
                        onClick = { scope.launch { pagerState.scrollToPage(2) } }
                    )
                    PulseBottomNavItem(
                        label = "设置",
                        icon = Icons.Default.Settings,
                        selected = currentPage == 3,
                        badgeCount = 0,
                        modifier = Modifier.weight(1f),
                        onClick = { scope.launch { pagerState.scrollToPage(3) } }
                    )
                }
            }
        }
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(sem.pageBg)
                .padding(innerPadding)
                .clipToBounds()
        ) {
            Column(modifier = Modifier.fillMaxSize()) {
                ScreenshotMorphSlotSpacer(state = morphState)

                if (notifyAppUpdate) {
                availableUpdate?.takeIf { it.hasNewerVersion() }?.let { upd ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(sem.accent)
                            .clickable { showUpdateDialog = true }
                            .padding(horizontal = 16.dp, vertical = 9.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "新版本 v${upd.versionName} (${upd.preferredDownloadLabel()}) 已就绪",
                            color = sem.onAccent,
                            style = PulseType.tab,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = if (upd.hasUsablePatch()) "增量更新 >" else "立即更新 >",
                            color = sem.onAccent,
                            style = PulseType.tab,
                            maxLines = 1,
                            softWrap = false
                        )
                    }
                }
            }

            if (prefs.otpReceiverNotifyEnabled && otpStatus.hasNew) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(sem.inverseBg)
                        .clickable { showOtpVaultDialog = true }
                        .padding(horizontal = 16.dp, vertical = 9.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "新加密验证码到达（${otpStatus.latestSourceDevice.ifBlank { "发件机" }} · 共 ${otpStatus.count} 条）",
                        color = sem.onInverse,
                        style = PulseType.tab,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = "拉取解密 >",
                        color = sem.onInverse,
                        style = PulseType.tab,
                        maxLines = 1,
                        softWrap = false
                    )
                }
            }

            HorizontalPager(
                state = pagerState,
                userScrollEnabled = false,
                beyondViewportPageCount = 1,
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
            ) { page ->
                when (page) {
                    0 -> MonthlyHomeTab(
                        overview = overview,
                        pickupCodes = pickupCodes,
                        selectedYm = selectedYm,
                        selectedOwner = selectedOwner,
                        isLoading = isLoadingOverview,
                        errorHint = overviewError,
                        onRefresh = triggerManualRefresh,
                        onToggleHideAmounts = { onChangeHideAmounts(!hideAmounts) },
                        onShiftMonth = { delta -> selectedYm = OverviewParser.shiftYm(selectedYm, delta) },
                        onSwitchOwner = { selectedOwner = it },
                        onOpenBudgetDialog = { showBudgetDialog = true },
                        onOpenMyBalanceDialog = { showMyBalanceDialog = true },
                        onOpenBudgetPlanner = {
                            requestedCalendarSubTab = 2
                            scope.launch { pagerState.scrollToPage(1) }
                        },
                        onOpenPlannedExpenses = {
                            requestedCalendarSubTab = 3
                            scope.launch { pagerState.scrollToPage(1) }
                        },
                        onQuickDepositCustody = { showManualAddMode = "custody_deposit" },
                        onGoToSubscriptions = { scope.launch { pagerState.scrollToPage(2) } },
                        onClickTransaction = { editingTx = it },
                        onConfirmPendingTx = { pendingTx ->
                            scope.launch(Dispatchers.IO) {
                                if (pendingTx.clientEventId.isNotBlank()) {
                                    LedgerNotificationHelper.cancelNotification(context, pendingTx.clientEventId)
                                }
                                val ok = if (pendingTx.serverId != null) {
                                    val (confirmed, subCal) = BackendClient(prefs).confirmServerTransaction(pendingTx.serverId)
                                    if (confirmed) {
                                        if (pendingTx.clientEventId.isNotBlank()) {
                                            db.markConfirmedFromServer(pendingTx.clientEventId, pendingTx.serverId)
                                        }
                                        subCal?.let { calInfo ->
                                            LedgerNotificationHelper.showSubscriptionCalibratedNotification(
                                                context = context,
                                                name = calInfo.name,
                                                newAmountCents = calInfo.newAmountCents,
                                                newExpireDate = calInfo.newExpireDate,
                                                wasEstimated = calInfo.wasEstimated
                                            )
                                        }
                                    }
                                    confirmed
                                } else if (pendingTx.clientEventId.isNotBlank()) {
                                    db.confirmTransaction(pendingTx.clientEventId)
                                    SyncWorker.syncImmediateOrEnqueue(context, pendingTx.clientEventId)
                                    true
                                } else {
                                    false
                                }
                                withContext(Dispatchers.Main) {
                                    Toast.makeText(
                                        context,
                                        if (ok) "已确认并合并入账本" else "确认失败，请检查网络连接",
                                        Toast.LENGTH_SHORT
                                    ).show()
                                    refreshTrigger++
                                }
                            }
                        },
                        onDismissPendingTx = { pendingTx ->
                            scope.launch(Dispatchers.IO) {
                                if (pendingTx.clientEventId.isNotBlank()) {
                                    LedgerNotificationHelper.cancelNotification(context, pendingTx.clientEventId)
                                }
                                val ok = if (pendingTx.serverId != null) {
                                    val deleted = BackendClient(prefs).deleteServerTransaction(pendingTx.serverId)
                                    if (pendingTx.clientEventId.isNotBlank()) {
                                        db.markDeleted(pendingTx.clientEventId, serverAlreadyDeleted = deleted)
                                    }
                                    deleted
                                } else if (pendingTx.clientEventId.isNotBlank()) {
                                    db.markDeleted(pendingTx.clientEventId)
                                    SyncWorker.syncImmediateOrEnqueue(context, pendingTx.clientEventId)
                                    true
                                } else {
                                    false
                                }
                                withContext(Dispatchers.Main) {
                                    Toast.makeText(
                                        context,
                                        if (ok) "已忽略并撤销该笔待确认账单" else "已在本机撤销，联网后同步删除",
                                        Toast.LENGTH_SHORT
                                    ).show()
                                    refreshTrigger++
                                }
                            }
                        },
                        onConfirmAllPending = {
                            scope.launch(Dispatchers.IO) {
                                val currentItems = overview?.pendingConfirmItems.orEmpty()
                                currentItems.forEach { item ->
                                    if (item.clientEventId.isNotBlank()) {
                                        LedgerNotificationHelper.cancelNotification(context, item.clientEventId)
                                    }
                                }
                                val (batchOk, confirmedCount) = BackendClient(prefs).confirmBatchTransactions()
                                val localPending = db.listAllUnsyncedPendingConfirm()
                                var localConfirmed = 0
                                localPending.forEach { loc ->
                                    db.confirmTransaction(loc.clientEventId)
                                    SyncWorker.syncImmediateOrEnqueue(context, loc.clientEventId)
                                    localConfirmed++
                                }
                                if (batchOk) {
                                    currentItems.forEach { item ->
                                        if (item.serverId != null && item.clientEventId.isNotBlank()) {
                                            db.markConfirmedFromServer(item.clientEventId, item.serverId)
                                        }
                                    }
                                }
                                val totalMerged = confirmedCount + localConfirmed
                                withContext(Dispatchers.Main) {
                                    Toast.makeText(
                                        context,
                                        if (batchOk || localConfirmed > 0) "已将 $totalMerged 笔账单合并入账本" else "批量确认失败，请检查网络",
                                        Toast.LENGTH_SHORT
                                    ).show()
                                    refreshTrigger++
                                }
                            }
                        },
                        onOpenGlobalSearch = { showGlobalSearchDialog = true },
                        multiMonthTrend = multiMonthTrend,
                        multiMonthMonths = multiMonthMonths,
                        isLoadingMultiMonth = isLoadingMultiMonth,
                        onChangeMultiMonthWindow = { multiMonthMonths = it },
                        onJumpToYm = { targetYm -> selectedYm = targetYm },
                        onTogglePickupPicked = { item, nextPicked ->
                            val now = System.currentTimeMillis()
                            // 1. 乐观更新首页状态，点完立刻响应零卡顿
                            pickupCodes = pickupCodes.map {
                                if (it.stableKey() == item.stableKey()) {
                                    it.copy(isPicked = nextPicked, pickedAt = if (nextPicked) now else 0L)
                                } else it
                            }.sortedWith(
                                compareBy<PickupCodeItem> { if (it.isPicked) 1 else 0 }
                                    .thenByDescending { it.receivedAt }
                                    .thenByDescending { it.id }
                            )
                            Toast.makeText(
                                context,
                                if (nextPicked) "已标记取件码 ${item.code} 为已取" else "已将 ${item.code} 恢复为未取",
                                Toast.LENGTH_SHORT
                            ).show()
                            // 2. 同步云端与本地缓存（离线时自动暂存待联网同步）
                            scope.launch(Dispatchers.IO) {
                                if (item.id > 0L) {
                                    val (updated, _) = BackendClient(prefs).setPickupCodeStatus(item.id, nextPicked)
                                    if (updated != null) {
                                        item.localId?.let { db.updateLocalPickupStatus(it, nextPicked, markPendingSync = false) }
                                        val (fresh, _) = BackendClient(prefs).fetchPickupCodes(includePicked = true, limit = 80)
                                        if (fresh != null) {
                                            val merged = db.replaceSyncedPickupCacheAndMerge(fresh)
                                            withContext(Dispatchers.Main) { pickupCodes = merged }
                                        }
                                    } else {
                                        item.localId?.let { db.updateLocalPickupStatus(it, nextPicked, markPendingSync = true) }
                                        SyncWorker.enqueueNow(context)
                                    }
                                } else {
                                    item.localId?.let { db.updateLocalPickupStatus(it, nextPicked, markPendingSync = true) }
                                    val ok = PickupCodePipeline.syncPendingPickupCodes(context)
                                    if (!ok) SyncWorker.enqueueNow(context)
                                }
                            }
                        },
                        onAddPickupCode = { showAddPickupDialog = true },
                        onClickPickupDetail = { inspectingPickupCode = it },
                        onClearPickedCodes = {
                            scope.launch(Dispatchers.IO) {
                                val (ok, deleted) = BackendClient(prefs).clearPickedPickupCodes()
                                val localAll = db.listLocalPickupCodes()
                                localAll.filter { it.isPicked }.forEach { p ->
                                    p.localId?.let { db.deleteLocalPickupCode(it) }
                                }
                                val (fresh, _) = BackendClient(prefs).fetchPickupCodes(includePicked = true, limit = 80)
                                val nextList = if (fresh != null) db.replaceSyncedPickupCacheAndMerge(fresh) else db.listLocalPickupCodes()
                                withContext(Dispatchers.Main) {
                                    pickupCodes = nextList
                                    Toast.makeText(
                                        context,
                                        if (ok) "已清空 $deleted 条已取记录" else "已清空本机已取记录",
                                        Toast.LENGTH_SHORT
                                    ).show()
                                }
                            }
                        }
                    )

                    1 -> CalendarAndToolsTab(
                        overview = overview,
                        selectedYm = selectedYm,
                        selectedOwner = selectedOwner,
                        recurringRules = recurringRules,
                        budgetPlan = budgetPlan,
                        budgetPlanYm = budgetPlanYm,
                        plannedExpenses = plannedExpenses,
                        scheduleBundle = scheduleBundle,
                        prefs = prefs,
                        onScheduleChanged = { refreshTrigger++ },
                        onOpenWidgetConfig = {
                            context.startActivity(Intent(context, WidgetConfigActivity::class.java))
                        },
                        incomingScheduleImportUris = incomingScheduleImportUris,
                        onConsumeIncomingScheduleImportUris = { incomingScheduleImportUris = emptyList() },
                        requestedSubTab = requestedCalendarSubTab,
                        onConsumeRequestedSubTab = { requestedCalendarSubTab = null },
                        onShiftMonth = { delta -> selectedYm = OverviewParser.shiftYm(selectedYm, delta) },
                        onClickTransaction = { editingTx = it },
                        onSelectBudgetPlanYm = { budgetPlanYm = it },
                        onApplyBudgetSuggestion = {
                            scope.launch(Dispatchers.IO) {
                                val updated = BackendClient(prefs).applyBudgetSuggestion(budgetPlanYm, selectedOwner)
                                withContext(Dispatchers.Main) {
                                    if (updated != null) {
                                        budgetPlan = updated
                                        Toast.makeText(context, "已按上月习惯一键生成 $budgetPlanYm 大类预算", Toast.LENGTH_SHORT).show()
                                        refreshTrigger++
                                    } else {
                                        Toast.makeText(context, "生成失败（请检查服务器连接）", Toast.LENGTH_SHORT).show()
                                    }
                                }
                            }
                        },
                        onSaveBudgetPlan = { items ->
                            scope.launch(Dispatchers.IO) {
                                val updated = BackendClient(prefs).saveBudgetPlan(budgetPlanYm, selectedOwner, items)
                                withContext(Dispatchers.Main) {
                                    if (updated != null) {
                                        budgetPlan = updated
                                        Toast.makeText(context, "已保存 $budgetPlanYm 大类预算并同步", Toast.LENGTH_SHORT).show()
                                        refreshTrigger++
                                    } else {
                                        Toast.makeText(context, "保存失败（请检查服务器连接）", Toast.LENGTH_SHORT).show()
                                    }
                                }
                            }
                        },
                        onCreatePlannedExpense = { title, cents, gk, ym, autoRoll, note ->
                            scope.launch(Dispatchers.IO) {
                                val ok = BackendClient(prefs).createPlannedExpense(
                                    title = title,
                                    amountCents = cents,
                                    groupKey = gk,
                                    targetYm = ym,
                                    expectedDate = "",
                                    autoRollover = autoRoll,
                                    owner = selectedOwner,
                                    note = note
                                )
                                withContext(Dispatchers.Main) {
                                    Toast.makeText(context, if (ok) "已记入近期预付款：$title" else "添加失败", Toast.LENGTH_SHORT).show()
                                    if (ok) refreshTrigger++
                                }
                            }
                        },
                        onUpdatePlannedExpense = { id, title, cents, gk, ym, autoRoll, note ->
                            scope.launch(Dispatchers.IO) {
                                val ok = BackendClient(prefs).updatePlannedExpense(id, title, cents, gk, ym, autoRoll, note)
                                withContext(Dispatchers.Main) {
                                    Toast.makeText(context, if (ok) "已更新预付款备忘" else "更新失败", Toast.LENGTH_SHORT).show()
                                    if (ok) refreshTrigger++
                                }
                            }
                        },
                        onSettlePlannedExpense = { id, createTx ->
                            scope.launch(Dispatchers.IO) {
                                val ok = BackendClient(prefs).settlePlannedExpense(id, createTx)
                                withContext(Dispatchers.Main) {
                                    Toast.makeText(
                                        context,
                                        if (ok) (if (createTx) "已核销并记入实付账单" else "已核销移出预付款") else "操作失败",
                                        Toast.LENGTH_SHORT
                                    ).show()
                                    if (ok) refreshTrigger++
                                }
                            }
                        },
                        onRolloverPlannedExpenseNext = { id ->
                            scope.launch(Dispatchers.IO) {
                                val ok = BackendClient(prefs).rolloverPlannedExpenseNextMonth(id)
                                withContext(Dispatchers.Main) {
                                    Toast.makeText(context, if (ok) "已顺延至下个月账单备忘" else "顺延失败", Toast.LENGTH_SHORT).show()
                                    if (ok) refreshTrigger++
                                }
                            }
                        },
                        onDeletePlannedExpense = { id ->
                            scope.launch(Dispatchers.IO) {
                                val ok = BackendClient(prefs).deletePlannedExpense(id)
                                withContext(Dispatchers.Main) {
                                    Toast.makeText(context, if (ok) "已删除预付款" else "删除失败", Toast.LENGTH_SHORT).show()
                                    if (ok) refreshTrigger++
                                }
                            }
                        },
                        onSettleReimburse = { txId ->
                            scope.launch(Dispatchers.IO) {
                                val ok = BackendClient(prefs).settleReimburse(txId)
                                withContext(Dispatchers.Main) {
                                    Toast.makeText(
                                        context,
                                        if (ok) "已核销报销/AA 金额" else "核销失败（请检查服务器连接）",
                                        Toast.LENGTH_SHORT
                                    ).show()
                                    if (ok) refreshTrigger++
                                }
                            }
                        },
                        onSettleReimbursePartial = { txId, settlePeople, settleAmountCents ->
                            scope.launch(Dispatchers.IO) {
                                val ok = BackendClient(prefs).settleReimburse(
                                    txId = txId,
                                    settlePeople = settlePeople,
                                    settleAmountCents = settleAmountCents
                                )
                                withContext(Dispatchers.Main) {
                                    Toast.makeText(
                                        context,
                                        if (ok) "已按人数核销 ${settlePeople} 人" else "分批核销失败（请检查服务器连接）",
                                        Toast.LENGTH_SHORT
                                    ).show()
                                    if (ok) refreshTrigger++
                                }
                            }
                        },
                        onSettleReimburseBatch = { txIds ->
                            scope.launch(Dispatchers.IO) {
                                val (ok, count, totalCents) = BackendClient(prefs).settleReimburseBatch(txIds)
                                withContext(Dispatchers.Main) {
                                    val msg = if (ok && count > 0) {
                                        "已批量核销 $count 笔（共 ¥${fmtCents(totalCents)}）"
                                    } else if (ok) {
                                        "没有需要核销的待报销账单"
                                    } else {
                                        "批量核销失败（请检查服务器连接）"
                                    }
                                    Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                                    if (ok && count > 0) refreshTrigger++
                                }
                            }
                        },
                        onOpenUnifiedScheduleImport = {
                            unifiedHubUris = emptyList()
                            unifiedHubMode = UnifiedScanMode.SCHEDULE
                            unifiedHubAutoStart = false
                            showUnifiedHubSheet = true
                        },
                        onAddRecurring = { name, cents, day, cat, owner ->
                            scope.launch(Dispatchers.IO) {
                                val ok = BackendClient(prefs).createRecurringRule(name, cents, day, cat, owner)
                                withContext(Dispatchers.Main) {
                                    Toast.makeText(
                                        context,
                                        if (ok) "已添加固定账单：$name" else "添加失败（需连接服务器）",
                                        Toast.LENGTH_SHORT
                                    ).show()
                                    if (ok) refreshTrigger++
                                }
                            }
                        },
                        onToggleRecurring = { id, enabled ->
                            scope.launch(Dispatchers.IO) {
                                if (BackendClient(prefs).toggleRecurringRule(id, enabled)) {
                                    withContext(Dispatchers.Main) { refreshTrigger++ }
                                }
                            }
                        },
                        onDeleteRecurring = { id ->
                            scope.launch(Dispatchers.IO) {
                                if (BackendClient(prefs).deleteRecurringRule(id)) {
                                    withContext(Dispatchers.Main) {
                                        Toast.makeText(context, "已删除固定账单", Toast.LENGTH_SHORT).show()
                                        refreshTrigger++
                                    }
                                }
                            }
                        },
                        onTriggerRecurring = { id ->
                            scope.launch(Dispatchers.IO) {
                                val ok = BackendClient(prefs).triggerRecurringRule(id)
                                withContext(Dispatchers.Main) {
                                    Toast.makeText(
                                        context,
                                        if (ok) "已立即入账一笔" else "入账失败",
                                        Toast.LENGTH_SHORT
                                    ).show()
                                    if (ok) refreshTrigger++
                                }
                            }
                        },
                        onGoToSubscriptions = {
                            scope.launch { pagerState.scrollToPage(2) }
                        }
                    )

                    2 -> SubscriptionsTab(
                        prefs = prefs,
                        selectedOwner = selectedOwner,
                        commitmentYm = commitmentYm,
                        commitmentSummary = commitmentSummary,
                        isLoadingCommitment = isLoadingCommitment,
                        onRefresh = triggerManualRefresh,
                        onToggleHideAmounts = { onChangeHideAmounts(!hideAmounts) },
                        subscriptions = subscriptions,
                        phonePlans = phonePlans,
                        creditBills = creditBills,
                        friendLoans = friendLoans,
                        recurringRules = recurringRules,
                        plannedExpenses = plannedExpenses,
                        custodyName = overview?.custodySummary?.name ?: "亲属卡/代管",
                        incomingSubscriptionDraft = incomingSubDraft,
                        incomingDraftBanner = incomingSubBanner,
                        onConsumeSubscriptionDraft = {
                            incomingSubDraft = null
                            incomingSubBanner = null
                        },
                        onScanSubscriptionImage = { uri -> launchSubscriptionMorphScan(uri) },
                        scanImageTrigger = subScanTrigger,
                        addSubTrigger = subAddTrigger,
                        onShiftCommitmentMonth = { delta ->
                            commitmentYm = OverviewParser.shiftYm(commitmentYm, delta)
                        },
                        onResetCommitmentMonth = {
                            commitmentYm = OverviewParser.currentYm()
                        },
                        onOpenCalendarSubTab = { subIdx ->
                            requestedCalendarSubTab = subIdx
                            scope.launch { pagerState.scrollToPage(1) }
                        },
                        onCreateSubscription = { draft ->
                            scope.launch(Dispatchers.IO) {
                                val ok = BackendClient(prefs).createSubscription(
                                    name = draft.name,
                                    amountCents = draft.amountCents,
                                    billingCycle = draft.billingCycle,
                                    expireDate = draft.expireDate,
                                    autoRenew = draft.renewMode == "auto",
                                    renewMode = draft.renewMode,
                                    planRenew = draft.planRenew,
                                    priceEstimated = draft.priceEstimated,
                                    priceSource = draft.priceSource,
                                    remindDaysBefore = draft.remindDaysBefore,
                                    category = draft.category,
                                    owner = draft.owner,
                                    note = draft.note
                                )
                                withContext(Dispatchers.Main) {
                                    Toast.makeText(
                                        context,
                                        if (ok) "已保存会员：${draft.name}" else "保存失败（请检查服务器连接）",
                                        Toast.LENGTH_SHORT
                                    ).show()
                                    if (ok) refreshTrigger++
                                }
                            }
                        },
                        onUpdateSubscription = { id, draft ->
                            scope.launch(Dispatchers.IO) {
                                val ok = BackendClient(prefs).updateSubscription(
                                    subId = id,
                                    name = draft.name,
                                    amountCents = draft.amountCents,
                                    billingCycle = draft.billingCycle,
                                    expireDate = draft.expireDate,
                                    autoRenew = draft.renewMode == "auto",
                                    renewMode = draft.renewMode,
                                    planRenew = draft.planRenew,
                                    priceEstimated = draft.priceEstimated,
                                    priceSource = draft.priceSource,
                                    remindDaysBefore = draft.remindDaysBefore,
                                    category = draft.category,
                                    owner = draft.owner,
                                    note = draft.note
                                )
                                withContext(Dispatchers.Main) {
                                    Toast.makeText(
                                        context,
                                        if (ok) "已更新会员设置" else "更新失败（请检查服务器连接）",
                                        Toast.LENGTH_SHORT
                                    ).show()
                                    if (ok) refreshTrigger++
                                }
                            }
                        },
                        onSwitchRenewMode = { id, newMode, defaultPlan ->
                            scope.launch(Dispatchers.IO) {
                                val ok = BackendClient(prefs).updateSubscription(
                                    subId = id,
                                    autoRenew = newMode == "auto",
                                    renewMode = newMode,
                                    planRenew = defaultPlan
                                )
                                withContext(Dispatchers.Main) {
                                    Toast.makeText(
                                        context,
                                        if (ok) {
                                            if (newMode == "auto") "已切换为自动续费（计入预扣账单）" else "已切换为手动续费，可在下方决定本期是否入账"
                                        } else "切换失败",
                                        Toast.LENGTH_SHORT
                                    ).show()
                                    if (ok) refreshTrigger++
                                }
                            }
                        },
                        onTogglePlanRenew = { id, plan ->
                            scope.launch(Dispatchers.IO) {
                                val ok = BackendClient(prefs).updateSubscription(subId = id, planRenew = plan)
                                withContext(Dispatchers.Main) {
                                    Toast.makeText(
                                        context,
                                        if (ok) {
                                            if (plan) "已勾选计划续费（已加入对应月预扣账单）" else "已设为暂不续费（已移出预扣账单）"
                                        } else "设置失败",
                                        Toast.LENGTH_SHORT
                                    ).show()
                                    if (ok) refreshTrigger++
                                }
                            }
                        },
                        onRenewSubscription = { id, amountCents, newExpireDate, matchedTxId, recordExpense, note ->
                            scope.launch(Dispatchers.IO) {
                                val res = BackendClient(prefs).renewSubscription(
                                    subId = id,
                                    amountCents = amountCents,
                                    newExpireDate = newExpireDate,
                                    matchedTxId = matchedTxId,
                                    recordExpense = recordExpense,
                                    note = note
                                )
                                withContext(Dispatchers.Main) {
                                    if (res.ok) {
                                        val msg = buildString {
                                            append("已确认续费，到期日顺延至 ${res.newExpireDate}")
                                            if (res.matchedTxId != null) append("（已关联账单）")
                                            else if (res.createdTxId != null) append("（已补记支出）")
                                        }
                                        Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                                        refreshTrigger++
                                    } else {
                                        Toast.makeText(context, "续费更新失败：${res.error}", Toast.LENGTH_SHORT).show()
                                    }
                                }
                            }
                        },
                        onDeleteSubscription = { id ->
                            scope.launch(Dispatchers.IO) {
                                val ok = BackendClient(prefs).deleteSubscription(id)
                                withContext(Dispatchers.Main) {
                                    Toast.makeText(
                                        context,
                                        if (ok) "已删除会员提醒" else "删除失败",
                                        Toast.LENGTH_SHORT
                                    ).show()
                                    if (ok) refreshTrigger++
                                }
                            }
                        },
                        onCreatePhonePlan = { draft ->
                            scope.launch(Dispatchers.IO) {
                                val ok = BackendClient(prefs).createPhonePlan(
                                    name = draft.name,
                                    carrier = draft.carrier,
                                    phoneTail = draft.phoneTail,
                                    planDescription = draft.planDescription,
                                    monthlyFeeCents = draft.monthlyFeeCents,
                                    rechargeAmountCents = draft.rechargeAmountCents,
                                    balanceCents = draft.balanceCents,
                                    billingDay = draft.billingDay,
                                    deductMode = draft.deductMode,
                                    lowBalanceThresholdCents = draft.lowBalanceThresholdCents,
                                    remindDaysBefore = draft.remindDaysBefore,
                                    category = draft.category,
                                    owner = draft.owner,
                                    note = draft.note
                                )
                                withContext(Dispatchers.Main) {
                                    Toast.makeText(
                                        context,
                                        if (ok) "已添加电话卡：${draft.name}" else "添加失败（请检查服务器连接）",
                                        Toast.LENGTH_SHORT
                                    ).show()
                                    if (ok) refreshTrigger++
                                }
                            }
                        },
                        onUpdatePhonePlan = { id, draft ->
                            scope.launch(Dispatchers.IO) {
                                val ok = BackendClient(prefs).updatePhonePlan(
                                    planId = id,
                                    name = draft.name,
                                    carrier = draft.carrier,
                                    phoneTail = draft.phoneTail,
                                    planDescription = draft.planDescription,
                                    monthlyFeeCents = draft.monthlyFeeCents,
                                    rechargeAmountCents = draft.rechargeAmountCents,
                                    balanceCents = draft.balanceCents,
                                    billingDay = draft.billingDay,
                                    deductMode = draft.deductMode,
                                    lowBalanceThresholdCents = draft.lowBalanceThresholdCents,
                                    remindDaysBefore = draft.remindDaysBefore,
                                    category = draft.category,
                                    owner = draft.owner,
                                    note = draft.note
                                )
                                withContext(Dispatchers.Main) {
                                    Toast.makeText(
                                        context,
                                        if (ok) "已更新/校准电话卡：${draft.name}" else "更新失败（请检查服务器连接）",
                                        Toast.LENGTH_SHORT
                                    ).show()
                                    if (ok) refreshTrigger++
                                }
                            }
                        },
                        onRechargePhonePlan = { id, amountCents, matchedTxId, recordExpense ->
                            scope.launch(Dispatchers.IO) {
                                val (updated, err) = BackendClient(prefs).rechargePhonePlan(
                                    planId = id,
                                    amountCents = amountCents,
                                    matchedTxId = matchedTxId,
                                    recordExpense = recordExpense
                                )
                                withContext(Dispatchers.Main) {
                                    if (updated != null) {
                                        val balYuan = String.format(Locale.US, "%.2f", updated.balanceCents / 100.0)
                                        val linkHint = if (matchedTxId != null) "（已关联账单）" else ""
                                        Toast.makeText(
                                            context,
                                            "充值成功$linkHint！当前余额 ¥$balYuan，预计下次交费 ${updated.nextRechargeDate}",
                                            Toast.LENGTH_LONG
                                        ).show()
                                        refreshTrigger++
                                    } else {
                                        Toast.makeText(context, err ?: "充值失败", Toast.LENGTH_SHORT).show()
                                    }
                                }
                            }
                        },
                        onDeletePhonePlan = { id ->
                            scope.launch(Dispatchers.IO) {
                                val ok = BackendClient(prefs).deletePhonePlan(id)
                                withContext(Dispatchers.Main) {
                                    Toast.makeText(
                                        context,
                                        if (ok) "已删除电话卡" else "删除失败",
                                        Toast.LENGTH_SHORT
                                    ).show()
                                    if (ok) refreshTrigger++
                                }
                            }
                        },
                        onCreateCreditBill = { draft ->
                            scope.launch(Dispatchers.IO) {
                                val ok = BackendClient(prefs).createCreditBill(
                                    name = draft.name,
                                    provider = draft.provider,
                                    repayDay = draft.repayDay,
                                    autoRepay = draft.autoRepay,
                                    repayAccount = draft.repayAccount,
                                    creditLimitCents = draft.creditLimitCents,
                                    availableLimitCents = draft.availableLimitCents,
                                    monthlyBills = draft.monthlyBills,
                                    remindDaysBefore = draft.remindDaysBefore,
                                    category = draft.category,
                                    owner = draft.owner,
                                    note = draft.note
                                )
                                withContext(Dispatchers.Main) {
                                    Toast.makeText(
                                        context,
                                        if (ok) "已添加账单：${draft.name}" else "添加失败（请检查服务器连接）",
                                        Toast.LENGTH_SHORT
                                    ).show()
                                    if (ok) refreshTrigger++
                                }
                            }
                        },
                        onUpdateCreditBill = { id, draft ->
                            scope.launch(Dispatchers.IO) {
                                val ok = BackendClient(prefs).updateCreditBill(
                                    billId = id,
                                    name = draft.name,
                                    provider = draft.provider,
                                    repayDay = draft.repayDay,
                                    autoRepay = draft.autoRepay,
                                    repayAccount = draft.repayAccount,
                                    creditLimitCents = draft.creditLimitCents,
                                    availableLimitCents = draft.availableLimitCents,
                                    monthlyBills = draft.monthlyBills,
                                    remindDaysBefore = draft.remindDaysBefore,
                                    category = draft.category,
                                    owner = draft.owner,
                                    note = draft.note
                                )
                                withContext(Dispatchers.Main) {
                                    Toast.makeText(
                                        context,
                                        if (ok) "已更新账单：${draft.name}" else "更新失败（请检查服务器连接）",
                                        Toast.LENGTH_SHORT
                                    ).show()
                                    if (ok) refreshTrigger++
                                }
                            }
                        },
                        onPayCreditBill = { id, ym, amountCents, recordExpense ->
                            scope.launch(Dispatchers.IO) {
                                val (updated, err) = BackendClient(prefs).payCreditBill(
                                    billId = id,
                                    ym = ym,
                                    amountCents = amountCents,
                                    recordExpense = recordExpense
                                )
                                withContext(Dispatchers.Main) {
                                    if (updated != null) {
                                        Toast.makeText(
                                            context,
                                            "已标记 ${updated.name} $ym 已还，剩余待还 ¥${fmtCents(updated.totalOutstandingCents)}",
                                            Toast.LENGTH_LONG
                                        ).show()
                                        refreshTrigger++
                                    } else {
                                        Toast.makeText(context, err ?: "标记失败", Toast.LENGTH_SHORT).show()
                                    }
                                }
                            }
                        },
                        onDeleteCreditBill = { id ->
                            scope.launch(Dispatchers.IO) {
                                val ok = BackendClient(prefs).deleteCreditBill(id)
                                withContext(Dispatchers.Main) {
                                    Toast.makeText(
                                        context,
                                        if (ok) "已删除信用账单" else "删除失败",
                                        Toast.LENGTH_SHORT
                                    ).show()
                                    if (ok) refreshTrigger++
                                }
                            }
                        },
                        onCreateFriendLoan = { draft ->
                            scope.launch(Dispatchers.IO) {
                                val ok = BackendClient(prefs).createFriendLoan(
                                    friendName = draft.friendName,
                                    title = draft.title,
                                    amountCents = draft.amountCents,
                                    dueYm = draft.dueYm,
                                    dueDate = draft.dueDate,
                                    isPaid = draft.isPaid,
                                    remindDaysBefore = draft.remindDaysBefore,
                                    category = draft.category,
                                    owner = draft.owner,
                                    note = draft.note
                                )
                                withContext(Dispatchers.Main) {
                                    Toast.makeText(
                                        context,
                                        if (ok) "已记入借账：${draft.friendName}" else "保存失败（请检查服务器连接）",
                                        Toast.LENGTH_SHORT
                                    ).show()
                                    if (ok) refreshTrigger++
                                }
                            }
                        },
                        onUpdateFriendLoan = { id, draft ->
                            scope.launch(Dispatchers.IO) {
                                val ok = BackendClient(prefs).updateFriendLoan(
                                    loanId = id,
                                    friendName = draft.friendName,
                                    title = draft.title,
                                    amountCents = draft.amountCents,
                                    dueYm = draft.dueYm,
                                    dueDate = draft.dueDate,
                                    isPaid = draft.isPaid,
                                    remindDaysBefore = draft.remindDaysBefore,
                                    category = draft.category,
                                    owner = draft.owner,
                                    note = draft.note
                                )
                                withContext(Dispatchers.Main) {
                                    Toast.makeText(
                                        context,
                                        if (ok) "已更新借账：${draft.friendName}" else "更新失败（请检查服务器连接）",
                                        Toast.LENGTH_SHORT
                                    ).show()
                                    if (ok) refreshTrigger++
                                }
                            }
                        },
                        onSetFriendLoanStatus = { id, isPaid, recordExpense ->
                            scope.launch(Dispatchers.IO) {
                                val (updated, err) = BackendClient(prefs).setFriendLoanStatus(
                                    loanId = id,
                                    isPaid = isPaid,
                                    recordExpense = recordExpense
                                )
                                withContext(Dispatchers.Main) {
                                    if (updated != null) {
                                        val msg = if (updated.isPaid) {
                                            "已标记「${updated.friendName}」为已还"
                                        } else {
                                            "已将「${updated.friendName}」恢复为未还"
                                        }
                                        Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                                        refreshTrigger++
                                    } else {
                                        Toast.makeText(context, err ?: "状态更新失败", Toast.LENGTH_SHORT).show()
                                    }
                                }
                            }
                        },
                        onDeleteFriendLoan = { id ->
                            scope.launch(Dispatchers.IO) {
                                val ok = BackendClient(prefs).deleteFriendLoan(id)
                                withContext(Dispatchers.Main) {
                                    Toast.makeText(
                                        context,
                                        if (ok) "已删除朋友借账" else "删除失败",
                                        Toast.LENGTH_SHORT
                                    ).show()
                                    if (ok) refreshTrigger++
                                }
                            }
                        }
                    )

                    else -> SettingsAndSystemTab(
                        prefs = prefs,
                        themeMode = themeMode,
                        accentTheme = accentTheme,
                        authMe = authMe,
                        currentDisplayName = currentDisplayName,
                        currentUsername = currentUsername,
                        isAdminUser = isAdminUser,
                        monthlyBudgetCents = overview?.summary?.monthlyBudgetCents ?: 0L,
                        custodyName = overview?.custodySummary?.name ?: "亲属卡",
                        onSwitchAccountSuccess = { res ->
                            val u = res.user ?: return@SettingsAndSystemTab
                            prefs.saveLoggedInUser(
                                token = res.token,
                                userId = u.id,
                                username = u.username,
                                displayName = u.displayName,
                                isAdmin = u.isAdmin
                            )
                            currentUserId = u.id
                            currentUsername = u.username
                            currentDisplayName = u.displayName
                            isAdminUser = u.isAdmin
                            authMe = null
                            overview = null
                            recurringRules = emptyList()
                            subscriptions = emptyList()
                            phonePlans = emptyList()
                            creditBills = emptyList()
                            friendLoans = emptyList()
                            commitmentSummary = null
                            plannedExpenses = emptyList()
                            budgetPlan = null
                            scheduleBundle = scheduleCache.loadBundle(u.id)
                            refreshTrigger++
                            Toast.makeText(
                                context,
                                "已切换至「${u.displayName}」的独立账本",
                                Toast.LENGTH_SHORT
                            ).show()
                        },
                        onChangeThemeMode = onChangeThemeMode,
                        onChangeAccentTheme = onChangeAccentTheme,
                        hideAmounts = hideAmounts,
                        onChangeHideAmounts = onChangeHideAmounts,
                        notifyAppUpdate = notifyAppUpdate,
                        onChangeNotifyAppUpdate = { enabled ->
                            notifyAppUpdate = enabled
                            prefs.notifyAppUpdate = enabled
                        },
                        otpStatus = otpStatus,
                        onOpenOtpVault = { showOtpVaultDialog = true },
                        onRefreshOtpStatus = { otpRefreshTrigger++ },
                        onOpenBudgetDialog = { showBudgetDialog = true },
                        onOpenHistoryImport = {
                            historyImportInitialTab = 1
                            showHistoryImportDialog = true
                        },
                        onOpenMerchantMemories = { showMerchantMemoryDialog = true },
                        onOpenUpdateDialog = { upd ->
                            availableUpdate = upd
                            showUpdateDialog = true
                        },
                        onSettingsSaved = {
                            OtpArrivalWatcher.restart(context)
                            refreshTrigger++
                        }
                    )
                }
            }
            }
            ScreenshotMorphOverlay(
                state = morphState,
                onCancel = { cancelMorphScan() }
            )
        }
    }

    if (showOtpVaultDialog) {
        OtpVaultDialog(
            prefs = prefs,
            initialStatus = otpStatus,
            onDismiss = { showOtpVaultDialog = false },
            onStatusChanged = { st ->
                otpStatus = st
                OtpArrivalWatcher.updateExternalStatus(st)
            }
        )
    }

    if (showUpdateDialog && availableUpdate != null) {
        AppOtaUpdateDialog(
            prefs = prefs,
            info = availableUpdate!!,
            onDismiss = { showUpdateDialog = false },
            onDisableUpdateNotify = {
                notifyAppUpdate = false
                prefs.notifyAppUpdate = false
                showUpdateDialog = false
                Toast.makeText(context, "已关闭顶部更新提醒（仍可在设置里手动检查）", Toast.LENGTH_SHORT).show()
            }
        )
    }

    showManualAddMode?.let { mode ->
        ManualAddDialog(
            defaultMode = mode,
            custodyName = overview?.custodySummary?.name ?: "亲属卡/代管",
            prefill = smartManualPrefill,
            headerBanner = smartManualBanner,
            onDismiss = {
                showManualAddMode = null
                smartManualPrefill = null
                smartManualBanner = null
            },
            onSubmit = { res ->
                showManualAddMode = null
                smartManualPrefill = null
                smartManualBanner = null
                scope.launch(Dispatchers.IO) {
                    val eventId = "manual-${prefs.deviceName.lowercase()}-${UUID.randomUUID().toString().replace("-", "").take(14)}"
                    val localTx = LocalTransaction(
                        clientEventId = eventId,
                        occurredAt = res.occurredAtMs.takeIf { it > 0L } ?: System.currentTimeMillis(),
                        amountCents = res.amountCents,
                        direction = res.direction,
                        channel = res.channel,
                        paymentMethod = res.paymentMethod,
                        merchant = res.merchant.ifBlank { res.purpose },
                        category = res.category,
                        purpose = res.purpose,
                        purposeSource = "user",
                        deviceName = prefs.deviceName,
                        owner = res.owner,
                        txKind = res.txKind,
                        reimburseStatus = res.reimburseStatus,
                        reimburseAmountCents = res.reimburseAmountCents,
                        reimburseNote = res.reimburseNote,
                        aaTotalPeople = res.aaTotalPeople,
                        aaIncludeSelf = res.aaIncludeSelf,
                        syncState = SyncState.PENDING
                    )
                    db.insert(localTx)
                    val ok = SyncWorker.syncSingleTransaction(context, db, BackendClient(prefs), localTx)
                    if (!ok) SyncWorker.enqueueNow(context)
                    withContext(Dispatchers.Main) {
                        Toast.makeText(
                            context,
                            if (ok) "已记账并同步服务器" else "已记入本机，联网后自动补传",
                            Toast.LENGTH_SHORT
                        ).show()
                        refreshTrigger++
                    }
                }
            }
        )
    }

    editingTx?.let { tx ->
        EditTransactionFullDialog(
            tx = tx,
            custodyName = overview?.custodySummary?.name ?: "亲属卡/代管",
            onDismiss = { editingTx = null },
            onDelete = {
                editingTx = null
                scope.launch(Dispatchers.IO) {
                    if (tx.clientEventId.isNotBlank()) {
                        LedgerNotificationHelper.cancelNotification(context, tx.clientEventId)
                    }
                    val ok = if (tx.serverId != null) {
                        val deleted = BackendClient(prefs).deleteServerTransaction(tx.serverId)
                        if (tx.clientEventId.isNotBlank()) {
                            db.markDeleted(tx.clientEventId, serverAlreadyDeleted = deleted)
                        }
                        deleted
                    } else {
                        if (tx.clientEventId.isNotBlank()) {
                            db.markDeleted(tx.clientEventId)
                            SyncWorker.syncImmediateOrEnqueue(context, tx.clientEventId)
                        }
                        true
                    }
                    withContext(Dispatchers.Main) {
                        Toast.makeText(
                            context,
                            if (ok) (if (tx.isPendingConfirm) "已忽略并撤销" else "已删除账单") else "本地已删除，联网后同步",
                            Toast.LENGTH_SHORT
                        ).show()
                        refreshTrigger++
                    }
                }
            },
            onSettleReimburse = if (tx.serverId != null) {
                {
                    editingTx = null
                    scope.launch(Dispatchers.IO) {
                        val ok = BackendClient(prefs).settleReimburse(tx.serverId)
                        withContext(Dispatchers.Main) {
                            Toast.makeText(context, if (ok) "已核销报销/AA" else "核销失败", Toast.LENGTH_SHORT).show()
                            if (ok) refreshTrigger++
                        }
                    }
                }
            } else null,
            onSettleReimbursePartial = if (tx.serverId != null) {
                { settlePeople, settleAmountCents ->
                    editingTx = null
                    scope.launch(Dispatchers.IO) {
                        val ok = BackendClient(prefs).settleReimburse(
                            txId = tx.serverId,
                            settlePeople = settlePeople,
                            settleAmountCents = settleAmountCents
                        )
                        withContext(Dispatchers.Main) {
                            Toast.makeText(
                                context,
                                if (ok) "已按人数核销 ${settlePeople} 人" else "分批核销失败",
                                Toast.LENGTH_SHORT
                            ).show()
                            if (ok) refreshTrigger++
                        }
                    }
                }
            } else null,
            onSave = { patch ->
                editingTx = null
                scope.launch(Dispatchers.IO) {
                    if (tx.clientEventId.isNotBlank()) {
                        db.updatePurposeByUser(
                            clientEventId = tx.clientEventId,
                            newPurpose = patch.purpose,
                            newCategory = patch.category,
                            newOwner = patch.owner,
                            newReimburseStatus = patch.reimburseStatus,
                            newReimburseAmountCents = patch.reimburseAmountCents,
                            newAmountCents = patch.amountCents,
                            newMerchant = patch.merchant,
                            newOccurredAt = patch.occurredAt,
                            newAaTotalPeople = patch.aaTotalPeople,
                            newAaIncludeSelf = patch.aaIncludeSelf
                        )
                        LedgerNotificationHelper.cancelNotification(context, tx.clientEventId)
                    }
                    val ok = if (tx.serverId != null) {
                        if (tx.isPendingConfirm) {
                            val (confirmed, subCal) = BackendClient(prefs).confirmServerTransaction(
                                txId = tx.serverId,
                                purpose = patch.purpose,
                                category = patch.category,
                                owner = patch.owner,
                                reimburseStatus = patch.reimburseStatus,
                                reimburseAmountCents = patch.reimburseAmountCents,
                                reimburseNote = patch.reimburseNote,
                                amountCents = patch.amountCents,
                                merchant = patch.merchant,
                                occurredAt = patch.occurredAt,
                                aaTotalPeople = patch.aaTotalPeople,
                                aaIncludeSelf = patch.aaIncludeSelf
                            )
                            if (confirmed) {
                                if (tx.clientEventId.isNotBlank()) {
                                    db.markConfirmedFromServer(tx.clientEventId, tx.serverId)
                                }
                                subCal?.let { calInfo ->
                                    LedgerNotificationHelper.showSubscriptionCalibratedNotification(
                                        context = context,
                                        name = calInfo.name,
                                        newAmountCents = calInfo.newAmountCents,
                                        newExpireDate = calInfo.newExpireDate,
                                        wasEstimated = calInfo.wasEstimated
                                    )
                                }
                            }
                            confirmed
                        } else {
                            BackendClient(prefs).updateServerTransaction(
                                txId = tx.serverId,
                                purpose = patch.purpose,
                                category = patch.category,
                                owner = patch.owner,
                                reimburseStatus = patch.reimburseStatus,
                                reimburseAmountCents = patch.reimburseAmountCents,
                                reimburseNote = patch.reimburseNote,
                                amountCents = patch.amountCents,
                                merchant = patch.merchant,
                                occurredAt = patch.occurredAt,
                                aaTotalPeople = patch.aaTotalPeople,
                                aaIncludeSelf = patch.aaIncludeSelf
                            )
                        }
                    } else {
                        SyncWorker.syncImmediateOrEnqueue(context, tx.clientEventId)
                        true
                    }
                    withContext(Dispatchers.Main) {
                        Toast.makeText(
                            context,
                            if (ok) (if (tx.isPendingConfirm) "已确认并合并入账本" else "已保存更新") else "已保存本地，联网后同步",
                            Toast.LENGTH_SHORT
                        ).show()
                        refreshTrigger++
                    }
                }
            }
        )
    }

    if (showGlobalSearchDialog) {
        GlobalTransactionSearchDialog(
            prefs = prefs,
            defaultOwner = selectedOwner,
            custodyName = overview?.custodySummary?.name ?: "亲属卡/代管",
            onDismiss = { showGlobalSearchDialog = false },
            onSelectTransaction = { hit ->
                showGlobalSearchDialog = false
                editingTx = hit
            }
        )
    }

    if (showMerchantMemoryDialog) {
        MerchantMemoryManagerDialog(
            prefs = prefs,
            onDismiss = { showMerchantMemoryDialog = false }
        )
    }

    if (showHistoryImportDialog) {
        HistoryImportDialog(
            prefs = prefs,
            defaultOwner = selectedOwner,
            custodyName = overview?.custodySummary?.name ?: "亲属卡",
            initialUris = historyImportInitialUris,
            autoStartRecognize = historyImportAutoStart,
            precomputedOcrLines = historyImportPreOcr,
            headerBanner = historyImportBanner,
            initialDialogTab = historyImportInitialTab,
            onDismiss = {
                showHistoryImportDialog = false
                historyImportInitialTab = 0
                historyImportInitialUris = emptyList()
                historyImportAutoStart = false
                historyImportPreOcr = emptyMap()
                historyImportBanner = null
            },
            onImportCompleted = { refreshTrigger++ }
        )
    }

    if (showBudgetDialog) {
        BudgetAndCustodyDialog(
            currentBudgetCents = overview?.summary?.monthlyBudgetCents ?: 0L,
            currentCustodyName = overview?.custodySummary?.name ?: "亲属卡/代管",
            onDismiss = { showBudgetDialog = false },
            onSave = { budgetCents, custodyName ->
                showBudgetDialog = false
                scope.launch(Dispatchers.IO) {
                    val ok = BackendClient(prefs).updateBudgetAndCustody(budgetCents, custodyName)
                    withContext(Dispatchers.Main) {
                        Toast.makeText(
                            context,
                            if (ok) "已同步预算与亲属卡设置" else "保存失败（请检查服务器连接）",
                            Toast.LENGTH_SHORT
                        ).show()
                        if (ok) refreshTrigger++
                    }
                }
            }
        )
    }

    if (showMyBalanceDialog) {
        PersonalBalanceDialog(
            calibrated = overview?.summary?.myBalanceConfigured ?: false,
            currentBalanceCents = overview?.summary?.myBalanceCents ?: 0L,
            onDismiss = { showMyBalanceDialog = false },
            onResetToAuto = {
                showMyBalanceDialog = false
                scope.launch(Dispatchers.IO) {
                    val ok = BackendClient(prefs).updateMyBalance(resetToAuto = true)
                    withContext(Dispatchers.Main) {
                        Toast.makeText(
                            context,
                            if (ok) "已恢复按账单自动核算余额" else "操作失败（请检查服务器连接）",
                            Toast.LENGTH_SHORT
                        ).show()
                        if (ok) refreshTrigger++
                    }
                }
            },
            onSave = { balanceCents ->
                showMyBalanceDialog = false
                scope.launch(Dispatchers.IO) {
                    val ok = BackendClient(prefs).updateMyBalance(balanceCents = balanceCents)
                    withContext(Dispatchers.Main) {
                        Toast.makeText(
                            context,
                            if (ok) "已校准我的余额" else "保存失败（请检查服务器连接）",
                            Toast.LENGTH_SHORT
                        ).show()
                        if (ok) refreshTrigger++
                    }
                }
            }
        )
    }

    if (showAddPickupDialog) {
        PickupCodeAddDialog(
            initialCode = smartPickupPrefill?.code.orEmpty(),
            initialStation = smartPickupPrefill?.station.orEmpty(),
            initialCarrier = smartPickupPrefill?.carrier.orEmpty(),
            initialRawText = smartPickupPrefill?.rawText.orEmpty(),
            headerBanner = smartPickupBanner,
            onDismiss = {
                showAddPickupDialog = false
                smartPickupPrefill = null
                smartPickupBanner = null
            },
            onConfirm = { code, station, carrier, rawText, note ->
                val senderLabel = if (smartPickupPrefill != null) "截图识别" else "手动录入"
                showAddPickupDialog = false
                smartPickupPrefill = null
                smartPickupBanner = null
                scope.launch(Dispatchers.IO) {
                    val now = System.currentTimeMillis()
                    val savedLocal = db.insertLocalPickupCode(
                        code = code,
                        station = station,
                        carrier = carrier,
                        rawText = rawText,
                        sender = senderLabel,
                        sourceDevice = prefs.deviceName,
                        receivedAt = now,
                        note = note
                    )
                    val (remote, _) = BackendClient(prefs).createPickupCode(
                        code = code,
                        station = station,
                        carrier = carrier,
                        rawText = rawText,
                        sender = senderLabel,
                        sourceDevice = prefs.deviceName,
                        receivedAt = now,
                        note = note
                    )
                    val lid = savedLocal.localId
                    if (remote != null && remote.id > 0L && lid != null) {
                        db.markLocalPickupSynced(lid, remote.id)
                    } else {
                        SyncWorker.enqueueNow(context)
                    }
                    val (fresh, _) = BackendClient(prefs).fetchPickupCodes(includePicked = true, limit = 80)
                    val nextList = if (fresh != null) db.replaceSyncedPickupCacheAndMerge(fresh) else db.listLocalPickupCodes()
                    withContext(Dispatchers.Main) {
                        pickupCodes = nextList
                        Toast.makeText(context, "已记住取件码：$code", Toast.LENGTH_SHORT).show()
                    }
                }
            }
        )
    }

    if (multiPickupCandidates.isNotEmpty()) {
        MultiPickupCodeConfirmDialog(
            items = multiPickupCandidates,
            headerBanner = multiPickupBanner,
            onDismiss = {
                multiPickupCandidates = emptyList()
                multiPickupBanner = null
            },
            onConfirmSelected = { chosen ->
                multiPickupCandidates = emptyList()
                multiPickupBanner = null
                scope.launch(Dispatchers.IO) {
                    val now = System.currentTimeMillis()
                    var anyNeedSync = false
                    chosen.forEachIndexed { idx, p ->
                        val savedLocal = db.insertLocalPickupCode(
                            code = p.code,
                            station = p.station,
                            carrier = p.carrier,
                            rawText = p.rawText,
                            sender = "截图识别",
                            sourceDevice = prefs.deviceName,
                            receivedAt = now + idx,
                            note = ""
                        )
                        val (remote, _) = BackendClient(prefs).createPickupCode(
                            code = p.code,
                            station = p.station,
                            carrier = p.carrier,
                            rawText = p.rawText,
                            sender = "截图识别",
                            sourceDevice = prefs.deviceName,
                            receivedAt = now + idx,
                            note = ""
                        )
                        val lid = savedLocal.localId
                        if (remote != null && remote.id > 0L && lid != null) {
                            db.markLocalPickupSynced(lid, remote.id)
                        } else {
                            anyNeedSync = true
                        }
                    }
                    if (anyNeedSync) SyncWorker.enqueueNow(context)
                    val (fresh, _) = BackendClient(prefs).fetchPickupCodes(includePicked = true, limit = 80)
                    val nextList = if (fresh != null) db.replaceSyncedPickupCacheAndMerge(fresh) else db.listLocalPickupCodes()
                    withContext(Dispatchers.Main) {
                        pickupCodes = nextList
                        Toast.makeText(context, "已记住 ${chosen.size} 个取件码", Toast.LENGTH_SHORT).show()
                    }
                }
            }
        )
    }

    inspectingPickupCode?.let { item ->
        PickupCodeDetailDialog(
            item = item,
            onDismiss = { inspectingPickupCode = null },
            onTogglePicked = { nextPicked ->
                val now = System.currentTimeMillis()
                pickupCodes = pickupCodes.map {
                    if (it.stableKey() == item.stableKey()) {
                        it.copy(isPicked = nextPicked, pickedAt = if (nextPicked) now else 0L)
                    } else it
                }.sortedWith(
                    compareBy<PickupCodeItem> { if (it.isPicked) 1 else 0 }
                        .thenByDescending { it.receivedAt }
                        .thenByDescending { it.id }
                )
                scope.launch(Dispatchers.IO) {
                    if (item.id > 0L) {
                        val (updated, _) = BackendClient(prefs).setPickupCodeStatus(item.id, nextPicked)
                        if (updated != null) {
                            item.localId?.let { db.updateLocalPickupStatus(it, nextPicked, markPendingSync = false) }
                        } else {
                            item.localId?.let { db.updateLocalPickupStatus(it, nextPicked, markPendingSync = true) }
                            SyncWorker.enqueueNow(context)
                        }
                    } else {
                        item.localId?.let { db.updateLocalPickupStatus(it, nextPicked, markPendingSync = true) }
                        if (!PickupCodePipeline.syncPendingPickupCodes(context)) SyncWorker.enqueueNow(context)
                    }
                }
            },
            onDelete = {
                pickupCodes = pickupCodes.filterNot { it.stableKey() == item.stableKey() }
                scope.launch(Dispatchers.IO) {
                    if (item.id > 0L) {
                        BackendClient(prefs).deletePickupCode(item.id)
                    }
                    item.localId?.let { db.deleteLocalPickupCode(it) }
                    withContext(Dispatchers.Main) {
                        Toast.makeText(context, "已删除取件码 ${item.code}", Toast.LENGTH_SHORT).show()
                    }
                }
            }
        )
    }

    if (showQuickAddSheet) {
        QuickAddActionSheet(
            isSubscriptionsTab = currentPage == 2,
            onDismiss = { showQuickAddSheet = false },
            onManualExpense = {
                showQuickAddSheet = false
                showManualAddMode = if (selectedOwner == "custody") "custody_expense" else "me_expense"
            },
            onScreenshotHub = {
                showQuickAddSheet = false
                unifiedHubUris = emptyList()
                unifiedHubMode = UnifiedScanMode.AUTO
                unifiedHubAutoStart = false
                showUnifiedHubSheet = true
            },
            onPickupCode = {
                showQuickAddSheet = false
                showAddPickupDialog = true
            },
            onAddSubscriptionOrLiability = {
                showQuickAddSheet = false
                subAddTrigger++
            }
        )
    }

    if (showUnifiedHubSheet) {
        UnifiedScreenshotHubSheet(
            prefs = prefs,
            db = db,
            defaultOwner = selectedOwner,
            custodyName = overview?.custodySummary?.name ?: "亲属卡",
            initialUris = unifiedHubUris,
            initialMode = unifiedHubMode,
            autoStart = unifiedHubAutoStart,
            onDismiss = {
                showUnifiedHubSheet = false
                unifiedHubUris = emptyList()
                unifiedHubAutoStart = false
            },
            onCompleted = { refreshSchedule, refreshPickups ->
                showUnifiedHubSheet = false
                unifiedHubUris = emptyList()
                unifiedHubAutoStart = false
                scope.launch(Dispatchers.IO) {
                    val freshBundle = if (refreshSchedule) scheduleCache.loadBundle(currentUserId) else null
                    val freshPickups = if (refreshPickups) db.listLocalPickupCodes() else null
                    withContext(Dispatchers.Main) {
                        if (freshBundle != null) scheduleBundle = freshBundle
                        if (freshPickups != null) pickupCodes = freshPickups
                        refreshTrigger++
                    }
                }
            }
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun QuickAddActionSheet(
    isSubscriptionsTab: Boolean,
    onDismiss: () -> Unit,
    onManualExpense: () -> Unit,
    onScreenshotHub: () -> Unit,
    onPickupCode: () -> Unit,
    onAddSubscriptionOrLiability: () -> Unit
) {
    val sem = LocalLedgerColors.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = sem.cardBg,
        contentColor = sem.textPrimary
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 18.dp)
                .padding(bottom = 20.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(
                text = "快速记录与识别",
                style = PulseType.titleSmall,
                fontWeight = FontWeight.SemiBold,
                color = sem.textPrimary
            )
            Text(
                text = "手动记账（支持多人 AA 自动分摊）与截图统一识图入口已收拢于此",
                style = PulseType.meta,
                color = sem.textMuted
            )
            Spacer(Modifier.height(2.dp))
            QuickAddSheetRow(
                title = "记一笔账单",
                subtitle = "支出 / 收入 / 亲属卡充值 · 支持多人 AA 拆分",
                accentTag = "记账",
                highlighted = false,
                onClick = onManualExpense
            )
            QuickAddSheetRow(
                title = "截图识图导入",
                subtitle = "账单流水 / 教务课表与考试 / 会员订阅 / 取件码一站识别",
                accentTag = "AI 识图",
                highlighted = true,
                onClick = onScreenshotHub
            )
            QuickAddSheetRow(
                title = "记录快递取件码",
                subtitle = "手动粘贴驿站短信或输入取件码",
                accentTag = "取件",
                highlighted = false,
                onClick = onPickupCode
            )
            if (isSubscriptionsTab) {
                QuickAddSheetRow(
                    title = "添加白条 / 借账 / 话费 / 会员",
                    subtitle = "新增订阅会员、话费套餐、信用账单或朋友往来",
                    accentTag = "会员",
                    highlighted = false,
                    onClick = onAddSubscriptionOrLiability
                )
            }
        }
    }
}

@Composable
private fun QuickAddSheetRow(
    title: String,
    subtitle: String,
    accentTag: String,
    highlighted: Boolean,
    onClick: () -> Unit
) {
    val sem = LocalLedgerColors.current
    val shape = RoundedCornerShape(14.dp)
    Surface(
        onClick = onClick,
        shape = shape,
        color = if (highlighted) sem.selectedBg else sem.pageBg,
        border = BorderStroke(0.75.dp, if (highlighted) sem.accent.copy(alpha = 0.45f) else sem.border),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .background(if (highlighted) sem.accent else sem.cardBg)
                    .border(
                        width = if (highlighted) 0.dp else 0.75.dp,
                        color = if (highlighted) Color.Transparent else sem.border,
                        shape = RoundedCornerShape(8.dp)
                    )
                    .padding(horizontal = 9.dp, vertical = 6.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = accentTag,
                    style = PulseType.caption,
                    fontWeight = FontWeight.SemiBold,
                    color = if (highlighted) sem.onAccent else sem.textSecondary,
                    maxLines = 1,
                    softWrap = false
                )
            }
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Text(
                    text = title,
                    style = PulseType.tab,
                    fontWeight = FontWeight.SemiBold,
                    color = sem.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = subtitle,
                    style = PulseType.caption,
                    color = sem.textMuted,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Icon(
                imageVector = LedgerIcons.ChevronRight,
                contentDescription = null,
                tint = sem.textMuted,
                modifier = Modifier.size(18.dp)
            )
        }
    }
}

@Composable
private fun PulseBottomNavItem(
    label: String,
    icon: ImageVector,
    selected: Boolean,
    badgeCount: Int,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    val sem = LocalLedgerColors.current
    val bounce = remember { Animatable(1f) }
    LaunchedEffect(selected) {
        if (selected) {
            bounce.snapTo(0.80f)
            bounce.animateTo(
                targetValue = 1f,
                animationSpec = spring(dampingRatio = 0.58f, stiffness = 520f)
            )
        }
    }
    val pillBg by animateColorAsState(
        targetValue = if (selected) sem.selectedBg else Color.Transparent,
        animationSpec = PulseMotion.interactiveSpring(),
        label = "nav_pill_bg"
    )
    val iconTint by animateColorAsState(
        targetValue = if (selected) sem.onAccentContainer else sem.textMuted,
        animationSpec = tween(durationMillis = 180),
        label = "nav_icon_tint"
    )
    val textTint by animateColorAsState(
        targetValue = if (selected) sem.textPrimary else sem.textMuted,
        animationSpec = tween(durationMillis = 180),
        label = "nav_text_tint"
    )

    Column(
        modifier = modifier
            .fillMaxHeight()
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onClick
            ),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Box(
            modifier = Modifier
                .width(56.dp)
                .height(28.dp)
                .clip(CircleShape)
                .background(pillBg),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = icon,
                contentDescription = label,
                tint = iconTint,
                modifier = Modifier
                    .size(20.dp)
                    .graphicsLayer {
                        scaleX = bounce.value
                        scaleY = bounce.value
                    }
            )
            if (badgeCount > 0) {
                Box(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .offset(x = (-6).dp, y = 0.dp)
                        .defaultMinSize(minWidth = 16.dp)
                        .height(16.dp)
                        .clip(CircleShape)
                        .background(sem.dangerText)
                        .padding(horizontal = 4.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = if (badgeCount > 9) "9+" else "$badgeCount",
                        style = PulseType.caption,
                        color = sem.onDanger,
                        maxLines = 1,
                        softWrap = false
                    )
                }
            }
        }
        Spacer(Modifier.height(3.dp))
        Text(
            text = label,
            style = PulseType.label,
            color = textTint,
            maxLines = 1,
            softWrap = false
        )
    }
}
