package com.autoledger

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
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
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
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
import com.autoledger.data.OtpStatusData
import com.autoledger.data.OverviewCache
import com.autoledger.data.OverviewParser
import com.autoledger.data.PhonePlanItem
import com.autoledger.data.PickupCodeItem
import com.autoledger.data.PlannedExpenseItem
import com.autoledger.data.Prefs
import com.autoledger.data.RecurringRuleItem
import com.autoledger.data.ServerTransactionItem
import com.autoledger.data.SubscriptionItem
import com.autoledger.data.SyncState
import com.autoledger.notification.LedgerNotificationHelper
import com.autoledger.service.OtpArrivalWatcher
import com.autoledger.service.PickupCodePipeline
import com.autoledger.service.SmsInboxObserver
import com.autoledger.service.SyncWorker
import com.autoledger.ui.AppOtaUpdateDialog
import com.autoledger.ui.AutoLedgerTheme
import com.autoledger.ui.BudgetAndCustodyDialog
import com.autoledger.ui.CalendarAndToolsTab
import com.autoledger.ui.EditTransactionFullDialog
import com.autoledger.ui.HistoryImportDialog
import com.autoledger.ui.LedgerIcons
import com.autoledger.ui.LocalLedgerColors
import com.autoledger.ui.ManualAddDialog
import com.autoledger.ui.MonthlyHomeTab
import com.autoledger.ui.OtpVaultDialog
import com.autoledger.ui.PersonalBalanceDialog
import com.autoledger.ui.PickupCodeAddDialog
import com.autoledger.ui.PickupCodeDetailDialog
import com.autoledger.ui.PulseType
import com.autoledger.ui.SettingsAndSystemTab
import com.autoledger.ui.SubscriptionsTab
import com.autoledger.ui.fmtCents
import com.autoledger.ui.formatYmLabel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.withContext
import java.util.Locale
import java.util.UUID

class MainActivity : ComponentActivity() {

    private var incomingSharedImageUri by mutableStateOf<Uri?>(null)
    private var requestedTabIndex by mutableStateOf<Int?>(null)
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
                    incomingSharedImageUri = incomingSharedImageUri,
                    onConsumeSharedImage = { incomingSharedImageUri = null },
                    requestedTabIndex = requestedTabIndex,
                    onConsumeRequestedTab = { requestedTabIndex = null },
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
                incomingSharedImageUri = uri
                requestedTabIndex = 2
            }
            return
        }
        if (intent.getBooleanExtra(LedgerNotificationHelper.EXTRA_OPEN_OTP_VAULT, false)) {
            requestedOpenOtpVault = true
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
    incomingSharedImageUri: Uri?,
    onConsumeSharedImage: () -> Unit,
    requestedTabIndex: Int?,
    onConsumeRequestedTab: () -> Unit,
    requestedOpenOtpVault: Boolean,
    onConsumeRequestedOtpVault: () -> Unit
) {
    val context = LocalContext.current
    val sem = LocalLedgerColors.current
    val db = remember { LedgerDbHelper.getInstance(context) }
    val cache = remember { OverviewCache(context) }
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
    var showBudgetDialog by remember { mutableStateOf(false) }
    var showMyBalanceDialog by remember { mutableStateOf(false) }
    var showHistoryImportDialog by remember { mutableStateOf(false) }
    var editingTx by remember { mutableStateOf<ServerTransactionItem?>(null) }
    var availableUpdate by remember { mutableStateOf<AppUpdateInfo?>(null) }
    var showUpdateDialog by remember { mutableStateOf(false) }
    var notifyAppUpdate by remember { mutableStateOf(prefs.notifyAppUpdate) }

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
        pagerState.animateScrollToPage(target.coerceIn(0, 3))
        onConsumeRequestedTab()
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
            OverviewParser.overlayLocalUnsynced(cached, selectedYm, selectedOwner, unsynced)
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
                    if (fresh != null && rawJson != null) {
                        val merged = OverviewParser.overlayLocalUnsynced(fresh, selectedYm, selectedOwner, unsynced)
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
            }
        }
        isLoadingOverview = false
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
            SyncWorker.enqueueNow(context, forceAllAwaiting = true)
        }
        refreshTrigger++
        Toast.makeText(
            context,
            if (pendingCount > 0) "已触发上传并刷新账单" else "正在刷新最新账单",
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
                    when (currentPage) {
                        0 -> {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                IconButton(
                                    onClick = { selectedYm = OverviewParser.shiftYm(selectedYm, -1) },
                                    modifier = Modifier.size(34.dp)
                                ) {
                                    Icon(LedgerIcons.ChevronLeft, contentDescription = "上月", tint = sem.textMuted, modifier = Modifier.size(20.dp))
                                }
                                Text(
                                    text = formatYmLabel(selectedYm),
                                    style = PulseType.titleSmall,
                                    color = sem.textPrimary,
                                    maxLines = 1,
                                    softWrap = false
                                )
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
                },
                actions = {
                    if (currentPage == 0) {
                        val custodyFullName = overview?.custodySummary?.name ?: "亲属卡"
                        val custodyLabel = custodyFullName.take(3)
                        val isCustodyOwner = selectedOwner == "custody"
                        val ownerPillShape = RoundedCornerShape(10.dp)
                        Box {
                            Row(
                                modifier = Modifier
                                    .height(32.dp)
                                    .clip(ownerPillShape)
                                    .background(if (isCustodyOwner) sem.custodySoftBg else sem.cardBg)
                                    .border(
                                        BorderStroke(
                                            0.75.dp,
                                            if (isCustodyOwner) sem.custodyText.copy(alpha = 0.42f) else sem.border
                                        ),
                                        ownerPillShape
                                    )
                                    .clickable { showOwnerDropdown = true }
                                    .padding(start = 10.dp, end = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(2.dp)
                            ) {
                                Text(
                                    text = if (isCustodyOwner) custodyLabel else "我的",
                                    style = PulseType.tab,
                                    color = if (isCustodyOwner) sem.custodyText else sem.textPrimary,
                                    maxLines = 1,
                                    softWrap = false
                                )
                                Icon(
                                    imageVector = if (showOwnerDropdown) Icons.Default.KeyboardArrowUp else Icons.Default.KeyboardArrowDown,
                                    contentDescription = "切换账本",
                                    tint = if (isCustodyOwner) sem.custodyText else sem.textMuted,
                                    modifier = Modifier.size(16.dp)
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
                    if (currentPage == 2) {
                        val subActionPillShape = RoundedCornerShape(10.dp)
                        Row(
                            modifier = Modifier
                                .padding(end = 12.dp)
                                .height(32.dp)
                                .clip(subActionPillShape)
                                .background(sem.cardBg)
                                .border(BorderStroke(0.75.dp, sem.border), subActionPillShape),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Box(
                                modifier = Modifier
                                    .fillMaxHeight()
                                    .clickable { subScanTrigger++ }
                                    .padding(horizontal = 11.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    "AI 识图",
                                    style = PulseType.tab,
                                    color = sem.accent,
                                    maxLines = 1,
                                    softWrap = false
                                )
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
                                    .background(sem.accent)
                                    .clickable { subAddTrigger++ }
                                    .padding(horizontal = 11.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    "+ 添加",
                                    style = PulseType.tab,
                                    color = sem.onAccent,
                                    maxLines = 1,
                                    softWrap = false
                                )
                            }
                        }
                    } else {
                        // 方案 C：一体连体双段胶囊 [🔒 | 🔄•]，与「我的 ▾」等高同描边，两侧均单击直达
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
                }
            )
        },
        floatingActionButton = {
            if (currentPage == 0 || currentPage == 1) {
                FloatingActionButton(
                    onClick = {
                        showManualAddMode = if (selectedOwner == "custody") "custody_expense" else "me_expense"
                    },
                    containerColor = sem.accent,
                    contentColor = sem.onAccent,
                    shape = RoundedCornerShape(16.dp),
                    modifier = Modifier.size(56.dp)
                ) {
                    Icon(Icons.Default.Add, contentDescription = "手动记账")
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
                        onClick = { scope.launch { pagerState.animateScrollToPage(0) } }
                    )
                    PulseBottomNavItem(
                        label = "日历",
                        icon = LedgerIcons.CalendarMonth,
                        selected = currentPage == 1,
                        badgeCount = 0,
                        modifier = Modifier.weight(1f),
                        onClick = { scope.launch { pagerState.animateScrollToPage(1) } }
                    )
                    PulseBottomNavItem(
                        label = "会员",
                        icon = LedgerIcons.CardMembership,
                        selected = currentPage == 2,
                        badgeCount = dueSoonCount,
                        modifier = Modifier.weight(1f),
                        onClick = { scope.launch { pagerState.animateScrollToPage(2) } }
                    )
                    PulseBottomNavItem(
                        label = "设置",
                        icon = Icons.Default.Settings,
                        selected = currentPage == 3,
                        badgeCount = 0,
                        modifier = Modifier.weight(1f),
                        onClick = { scope.launch { pagerState.animateScrollToPage(3) } }
                    )
                }
            }
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(sem.pageBg)
                .padding(innerPadding)
        ) {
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
                            requestedCalendarSubTab = 1
                            scope.launch { pagerState.animateScrollToPage(1) }
                        },
                        onOpenPlannedExpenses = {
                            requestedCalendarSubTab = 2
                            scope.launch { pagerState.animateScrollToPage(1) }
                        },
                        onQuickDepositCustody = { showManualAddMode = "custody_deposit" },
                        onGoToSubscriptions = { scope.launch { pagerState.animateScrollToPage(2) } },
                        onClickTransaction = { editingTx = it },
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
                        incomingSharedImageUri = incomingSharedImageUri,
                        onConsumeSharedImage = onConsumeSharedImage,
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
                            scope.launch { pagerState.animateScrollToPage(1) }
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
                        onOpenHistoryImport = { showHistoryImportDialog = true },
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
            onOpenHistoryImport = {
                showManualAddMode = null
                showHistoryImportDialog = true
            },
            onDismiss = { showManualAddMode = null },
            onSubmit = { res ->
                showManualAddMode = null
                scope.launch(Dispatchers.IO) {
                    val eventId = "manual-${prefs.deviceName.lowercase()}-${UUID.randomUUID().toString().replace("-", "").take(14)}"
                    val localTx = LocalTransaction(
                        clientEventId = eventId,
                        occurredAt = System.currentTimeMillis(),
                        amountCents = res.amountCents,
                        direction = res.direction,
                        channel = "manual",
                        paymentMethod = res.paymentMethod,
                        merchant = res.purpose,
                        category = res.category,
                        purpose = res.purpose,
                        purposeSource = "user",
                        deviceName = prefs.deviceName,
                        owner = res.owner,
                        txKind = res.txKind,
                        reimburseStatus = res.reimburseStatus,
                        reimburseAmountCents = res.reimburseAmountCents,
                        reimburseNote = res.reimburseNote,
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
                        db.markDeleted(tx.clientEventId)
                        LedgerNotificationHelper.cancelNotification(context, tx.clientEventId)
                    }
                    val ok = if (tx.serverId != null) {
                        BackendClient(prefs).deleteServerTransaction(tx.serverId)
                    } else {
                        SyncWorker.enqueueNow(context)
                        true
                    }
                    withContext(Dispatchers.Main) {
                        Toast.makeText(context, if (ok) "已删除账单" else "本地已删除，联网后同步", Toast.LENGTH_SHORT).show()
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
            onSave = { purpose, cat, owner, reimbStatus, reimbCents, reimbNote ->
                editingTx = null
                scope.launch(Dispatchers.IO) {
                    if (tx.clientEventId.isNotBlank()) {
                        db.updatePurposeByUser(
                            clientEventId = tx.clientEventId,
                            newPurpose = purpose,
                            newCategory = cat,
                            newOwner = owner,
                            newReimburseStatus = reimbStatus,
                            newReimburseAmountCents = reimbCents
                        )
                        LedgerNotificationHelper.cancelNotification(context, tx.clientEventId)
                    }
                    val ok = if (tx.serverId != null) {
                        BackendClient(prefs).updateServerTransaction(
                            txId = tx.serverId,
                            purpose = purpose,
                            category = cat,
                            owner = owner,
                            reimburseStatus = reimbStatus,
                            reimburseAmountCents = reimbCents,
                            reimburseNote = reimbNote
                        )
                    } else {
                        SyncWorker.syncImmediateOrEnqueue(context, tx.clientEventId)
                        true
                    }
                    withContext(Dispatchers.Main) {
                        Toast.makeText(context, if (ok) "已保存更新" else "已保存本地，联网后同步", Toast.LENGTH_SHORT).show()
                        refreshTrigger++
                    }
                }
            }
        )
    }

    if (showHistoryImportDialog) {
        HistoryImportDialog(
            prefs = prefs,
            defaultOwner = selectedOwner,
            custodyName = overview?.custodySummary?.name ?: "亲属卡",
            onDismiss = { showHistoryImportDialog = false },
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
            onDismiss = { showAddPickupDialog = false },
            onConfirm = { code, station, carrier, rawText, note ->
                showAddPickupDialog = false
                scope.launch(Dispatchers.IO) {
                    val now = System.currentTimeMillis()
                    val savedLocal = db.insertLocalPickupCode(
                        code = code,
                        station = station,
                        carrier = carrier,
                        rawText = rawText,
                        sender = "手动录入",
                        sourceDevice = prefs.deviceName,
                        receivedAt = now,
                        note = note
                    )
                    val (remote, _) = BackendClient(prefs).createPickupCode(
                        code = code,
                        station = station,
                        carrier = carrier,
                        rawText = rawText,
                        sender = "手动录入",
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
                .background(if (selected) sem.selectedBg else Color.Transparent),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = icon,
                contentDescription = label,
                tint = if (selected) sem.onAccentContainer else sem.textMuted,
                modifier = Modifier.size(20.dp)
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
            color = if (selected) sem.textPrimary else sem.textMuted,
            maxLines = 1,
            softWrap = false
        )
    }
}
