package com.autoledger.ui

import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.abs
import kotlin.math.roundToInt
import com.autoledger.data.BackendClient
import com.autoledger.data.CreditBillItem
import com.autoledger.data.FriendLoanItem
import com.autoledger.data.MonthlyCommitmentSummary
import com.autoledger.data.OverviewParser
import com.autoledger.data.PhonePlanItem
import com.autoledger.data.PlannedExpenseItem
import com.autoledger.data.Prefs
import com.autoledger.data.RecurringRuleItem
import com.autoledger.data.SubscriptionCandidateBill
import com.autoledger.data.SubscriptionItem
import com.autoledger.parser.SubscriptionOcrParser
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Calendar
import java.util.Locale
import kotlin.math.roundToLong

data class SubscriptionDraft(
    val editingId: Long? = null,
    val name: String = "",
    val amountCents: Long = 0L,
    val priceEstimated: Boolean = false,
    val priceSource: String = "",
    val billingCycle: String = "monthly",
    val expireDate: String = defaultExpireDate(),
    val renewMode: String = "auto", // auto | manual
    val renewModeNeedsChoice: Boolean = false,
    val planRenew: Boolean = true,
    val remindDaysBefore: Int = 5,
    val category: String = "娱乐",
    val owner: String = "me",
    val note: String = "",
    val recognizedBy: String = "",
    val ocrPreview: String = ""
)

internal fun defaultSubscriptionExpireDate(): String {
    val cal = Calendar.getInstance().apply { add(Calendar.DAY_OF_MONTH, 30) }
    return String.format(
        Locale.US,
        "%04d-%02d-%02d",
        cal.get(Calendar.YEAR),
        cal.get(Calendar.MONTH) + 1,
        cal.get(Calendar.DAY_OF_MONTH)
    )
}

private fun defaultExpireDate(): String = defaultSubscriptionExpireDate()

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun SubscriptionsTab(
    prefs: Prefs,
    selectedOwner: String,
    commitmentYm: String,
    commitmentSummary: MonthlyCommitmentSummary?,
    isLoadingCommitment: Boolean,
    onRefresh: () -> Unit = {},
    onToggleHideAmounts: () -> Unit = {},
    subscriptions: List<SubscriptionItem>,
    phonePlans: List<PhonePlanItem>,
    creditBills: List<CreditBillItem>,
    friendLoans: List<FriendLoanItem>,
    recurringRules: List<RecurringRuleItem>,
    plannedExpenses: List<PlannedExpenseItem>,
    custodyName: String,
    incomingSubscriptionDraft: SubscriptionDraft? = null,
    incomingDraftBanner: (@Composable () -> Unit)? = null,
    onConsumeSubscriptionDraft: () -> Unit = {},
    onScanSubscriptionImage: ((Uri) -> Unit)? = null,
    scanImageTrigger: Int = 0,
    addSubTrigger: Int = 0,
    onShiftCommitmentMonth: (Int) -> Unit,
    onResetCommitmentMonth: () -> Unit,
    onOpenCalendarSubTab: (Int) -> Unit,
    onCreateSubscription: (SubscriptionDraft) -> Unit,
    onUpdateSubscription: (Long, SubscriptionDraft) -> Unit,
    onSwitchRenewMode: (Long, String, Boolean) -> Unit,
    onTogglePlanRenew: (Long, Boolean) -> Unit,
    onRenewSubscription: (Long, Long?, String?, Long?, Boolean, String) -> Unit,
    onDeleteSubscription: (Long) -> Unit,
    onCreatePhonePlan: (PhonePlanDraft) -> Unit,
    onUpdatePhonePlan: (Long, PhonePlanDraft) -> Unit,
    onRechargePhonePlan: (Long, Long, Long?, Boolean) -> Unit,
    onDeletePhonePlan: (Long) -> Unit,
    onCreateCreditBill: (CreditBillDraft) -> Unit,
    onUpdateCreditBill: (Long, CreditBillDraft) -> Unit,
    onPayCreditBill: (Long, String, Long, Boolean) -> Unit,
    onDeleteCreditBill: (Long) -> Unit,
    onCreateFriendLoan: (FriendLoanDraft) -> Unit,
    onUpdateFriendLoan: (Long, FriendLoanDraft) -> Unit,
    onSetFriendLoanStatus: (Long, Boolean, Boolean) -> Unit,
    onDeleteFriendLoan: (Long) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val sem = LocalLedgerColors.current

    var draftDialog by remember { mutableStateOf<SubscriptionDraft?>(null) }
    var draftDialogBanner by remember { mutableStateOf<(@Composable () -> Unit)?>(null) }
    var renewingSub by remember { mutableStateOf<SubscriptionItem?>(null) }
    var loadingMessage by remember { mutableStateOf<String?>(null) }
    var scanStepIndex by remember { mutableIntStateOf(0) }
    var scanJob by remember { mutableStateOf<Job?>(null) }
    var batchScanUris by remember { mutableStateOf<List<Uri>>(emptyList()) }
    var phoneDraftDialog by remember { mutableStateOf<PhonePlanDraft?>(null) }
    var rechargingPhonePlan by remember { mutableStateOf<PhonePlanItem?>(null) }
    var deletingPhonePlan by remember { mutableStateOf<PhonePlanItem?>(null) }
    var creditDraftDialog by remember { mutableStateOf<CreditBillDraft?>(null) }
    var payingCreditBill by remember { mutableStateOf<Pair<CreditBillItem, String?>?>(null) }
    var deletingCreditBill by remember { mutableStateOf<CreditBillItem?>(null) }
    var friendLoanDraftDialog by remember { mutableStateOf<FriendLoanDraft?>(null) }
    var repayingFriendLoan by remember { mutableStateOf<FriendLoanItem?>(null) }
    var deletingFriendLoan by remember { mutableStateOf<FriendLoanItem?>(null) }
    var filterMode by remember { mutableIntStateOf(0) } // 0=全部, 1=白条/月付, 2=朋友借账, 3=电话费, 4=会员
    var expandedSubId by remember { mutableStateOf<Long?>(null) }

    fun scanImageUri(uri: Uri) {
        scanJob?.cancel()
        scanStepIndex = 0
        loadingMessage = "正在本机离线 OCR 提取截图文字..."
        scanJob = scope.launch {
            try {
                val ocrLines = withTimeoutOrNull(5000L) { recognizeScreenshotVisualLines(context, uri) }.orEmpty()
                scanStepIndex = 1
                loadingMessage = "正在使用 DeepSeek Flash 视觉分析会员信息并核对预估价格..."
                val base64Jpeg = withContext(Dispatchers.IO) { encodeImageUriToCompressedBase64(context, uri) }

                val hybridRes = withContext(Dispatchers.IO) {
                    if (base64Jpeg.isNotBlank() || ocrLines.isNotEmpty()) {
                        BackendClient(prefs).parseSubscriptionScreenshotHybrid(
                            imageBase64 = base64Jpeg,
                            mimeType = "image/jpeg",
                            ocrLines = ocrLines
                        )
                    } else {
                        null
                    }
                }

                scanStepIndex = 2
                loadingMessage = null
                draftDialogBanner = null
                if (hybridRes != null) {
                    val hintIsAuto = hybridRes.renewModeHint == "auto"
                    val needsChoice = hybridRes.renewModeHint == "unknown"
                    draftDialog = SubscriptionDraft(
                        name = hybridRes.name,
                        amountCents = hybridRes.amountCents,
                        priceEstimated = hybridRes.priceEstimated,
                        priceSource = hybridRes.priceSource,
                        billingCycle = hybridRes.billingCycle,
                        expireDate = hybridRes.expireDate.ifBlank { defaultExpireDate() },
                        renewMode = if (hintIsAuto) "auto" else "manual",
                        renewModeNeedsChoice = needsChoice,
                        planRenew = hintIsAuto,
                        remindDaysBefore = 5,
                        category = hybridRes.category,
                        note = hybridRes.note,
                        recognizedBy = hybridRes.recognizedBy,
                        ocrPreview = ocrLines.take(6).joinToString(" | ").take(180)
                    )
                } else {
                    val local = SubscriptionOcrParser.parse(ocrLines)
                    val hintIsAuto = local.renewModeHint == "auto"
                    draftDialog = SubscriptionDraft(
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
                        note = local.note,
                        recognizedBy = "本地离线 OCR（未连 DeepSeek）",
                        ocrPreview = local.rawPreview
                    )
                }
            } catch (_: CancellationException) {
                loadingMessage = null
            } catch (e: Exception) {
                loadingMessage = null
                Toast.makeText(context, "截图识别失败：${e.message}", Toast.LENGTH_SHORT).show()
                draftDialogBanner = null
                draftDialog = SubscriptionDraft()
            }
        }
    }

    LaunchedEffect(incomingSubscriptionDraft) {
        if (incomingSubscriptionDraft != null) {
            draftDialog = incomingSubscriptionDraft
            draftDialogBanner = incomingDraftBanner
            onConsumeSubscriptionDraft()
        }
    }

    val photoPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.PickMultipleVisualMedia(10)
    ) { uris ->
        val cleanUris = uris.distinct().take(10)
        when {
            cleanUris.isEmpty() -> Unit
            cleanUris.size == 1 -> {
                val uri = cleanUris.first()
                if (onScanSubscriptionImage != null) {
                    onScanSubscriptionImage(uri)
                } else {
                    scanImageUri(uri)
                }
            }
            else -> {
                batchScanUris = cleanUris
            }
        }
    }

    LaunchedEffect(scanImageTrigger) {
        if (scanImageTrigger > 0 && loadingMessage == null) {
            photoPicker.launch(
                PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
            )
        }
    }

    LaunchedEffect(addSubTrigger) {
        if (addSubTrigger > 0) {
            when (filterMode) {
                1 -> creditDraftDialog = CreditBillDraft(owner = selectedOwner)
                2 -> friendLoanDraftDialog = FriendLoanDraft(owner = selectedOwner)
                3 -> phoneDraftDialog = PhonePlanDraft(owner = selectedOwner)
                else -> draftDialog = SubscriptionDraft(renewMode = "manual", planRenew = false, owner = selectedOwner)
            }
        }
    }

    val dueSoonList = remember(subscriptions) { subscriptions.filter { it.enabled && it.isDueSoon } }
    val dueSoonPhones = remember(phonePlans) { phonePlans.filter { it.enabled && it.isDueSoon } }
    val dueSoonCredits = remember(creditBills) { creditBills.filter { it.enabled && it.isDueSoon } }
    val dueSoonFriendLoans = remember(friendLoans) { friendLoans.filter { it.enabled && !it.isPaid && it.isDueSoon } }
    val totalCreditOutstanding = remember(creditBills) { creditBills.filter { it.enabled }.sumOf { it.totalOutstandingCents } }
    val totalFriendLoanOutstanding = remember(friendLoans) { friendLoans.filter { it.enabled && !it.isPaid }.sumOf { it.amountCents } }
    val unpaidFriendLoanCount = remember(friendLoans) { friendLoans.count { it.enabled && !it.isPaid } }
    val totalPhoneBalance = remember(phonePlans) { phonePlans.filter { it.enabled }.sumOf { it.balanceCents } }
    val plannedCount = remember(subscriptions) { subscriptions.count { it.enabled && it.planRenew } }
    val estMonthlyCents = remember(subscriptions) {
        subscriptions.filter { it.enabled && it.planRenew }.sumOf { sub ->
            when (sub.billingCycle) {
                "monthly" -> sub.amountCents
                "quarterly" -> sub.amountCents / 3L
                "yearly" -> sub.amountCents / 12L
                else -> 0L
            }
        }
    }
    val sortedSubs = remember(subscriptions) { subscriptions.sortedBy { it.daysLeft } }
    val sortedFriendLoans = remember(friendLoans) {
        friendLoans.sortedWith(
            compareBy<FriendLoanItem> { it.isPaid }
                .thenBy { it.dueDate.ifBlank { "9999-99-99" } }
                .thenByDescending { it.id }
        )
    }
    val activeCommitmentSummary = remember(
        commitmentSummary,
        commitmentYm,
        selectedOwner,
        creditBills,
        friendLoans,
        phonePlans,
        subscriptions,
        recurringRules,
        plannedExpenses
    ) {
        if (commitmentSummary != null && commitmentSummary.ym == commitmentYm && commitmentSummary.owner == selectedOwner) {
            commitmentSummary
        } else {
            buildFallbackCommitmentSummary(
                ym = commitmentYm,
                owner = selectedOwner,
                creditBills = creditBills,
                friendLoans = friendLoans,
                phonePlans = phonePlans,
                subscriptions = subscriptions,
                recurringRules = recurringRules,
                plannedExpenses = plannedExpenses
            )
        }
    }

    val listState = rememberLazyListState()
    val currentYm = remember { OverviewParser.currentYm() }
    val (_, commitmentMonthNum, _) = remember(commitmentYm) { OverviewParser.parseYmInfo(commitmentYm) }
    val commitmentRelHint = remember(commitmentYm, currentYm) { relativeMonthHint(commitmentYm, currentYm) }
    val nonZeroBreakdown = remember(activeCommitmentSummary.breakdown) {
        activeCommitmentSummary.breakdown.filter { it.amountCents > 0L }
    }
    var commitmentItemsExpanded by remember(commitmentYm) { mutableStateOf(false) }
    var dueSoonExpanded by remember { mutableStateOf(false) }

    val totalWarnCount = dueSoonCredits.size + dueSoonFriendLoans.size + dueSoonPhones.size + dueSoonList.size
    val totalManagedCount = creditBills.size + friendLoans.size + phonePlans.size + subscriptions.size

    val topUrgentPreview = remember(dueSoonCredits, dueSoonFriendLoans, dueSoonPhones, dueSoonList) {
        when {
            dueSoonCredits.isNotEmpty() -> {
                val c = dueSoonCredits.first()
                val dayDesc = when {
                    c.isOverdue -> "逾期 ${-c.daysUntilRepay} 天"
                    c.daysUntilRepay == 0 -> "今日还款"
                    else -> "${c.daysUntilRepay} 天后还款"
                }
                "${c.name} · $dayDesc" to (c.isOverdue || c.daysUntilRepay <= 3)
            }
            dueSoonFriendLoans.isNotEmpty() -> {
                val loan = dueSoonFriendLoans.first()
                val dayDesc = when {
                    loan.isOverdue -> "逾期 ${-loan.daysUntilDue} 天"
                    loan.daysUntilDue == 0 -> "今日归还"
                    else -> "${loan.daysUntilDue} 天后归还"
                }
                "还 ${loan.friendName} · $dayDesc" to (loan.isOverdue || loan.daysUntilDue <= 3)
            }
            dueSoonPhones.isNotEmpty() -> {
                val p = dueSoonPhones.first()
                val dayDesc = when {
                    p.isOverdue -> "已欠费"
                    p.daysUntilRecharge <= 0 -> "需尽快充值"
                    else -> "${p.daysUntilRecharge} 天后充值"
                }
                "${p.name} · $dayDesc" to (p.isOverdue || p.balanceAfterNextBillCents < 0L || p.daysUntilRecharge <= 3)
            }
            dueSoonList.isNotEmpty() -> {
                val sub = dueSoonList.first()
                val dayDesc = if (sub.daysLeft <= 0) "今天到期" else "${sub.daysLeft} 天后到期"
                "${sub.name} · $dayDesc" to (sub.daysLeft <= 3)
            }
            else -> null
        }
    }

    fun jumpToFilter(targetMode: Int) {
        filterMode = targetMode
        scope.launch { listState.animateScrollToItem(1) }
    }

    PullToRefreshBox(
        isRefreshing = isLoadingCommitment,
        onRefresh = onRefresh,
        modifier = Modifier.fillMaxSize()
    ) {
        BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
            val viewportHeight = maxHeight

            LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 0.dp, bottom = 48.dp),
                verticalArrangement = Arrangement.spacedBy(20.dp)
            ) {
                // 0. 首屏全屏大呼吸感仪表盘（与首页布局节奏完全一致：月度应付 Hero + 构成条 + 三列指标 + 双段分组卡片 + 底部上滑引导）
                item(key = "subs_first_screen") {
                    val hasTopNotice = loadingMessage != null || isLoadingCommitment
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = viewportHeight)
                            .padding(top = if (hasTopNotice) 12.dp else 20.dp),
                        verticalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.fillMaxWidth()) {
                            // 顶部紧凑状态区（多条提示 8dp 紧邻排列，无空行）
                            if (hasTopNotice) {
                                Column(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    if (loadingMessage != null) {
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .clip(RoundedCornerShape(10.dp))
                                                .background(sem.selectedBg)
                                                .padding(horizontal = 12.dp, vertical = 8.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                                        ) {
                                            SeverityGlyph(LedgerSeverity.Ok, glyphSize = 8.dp)
                                            Text(
                                                text = loadingMessage!!,
                                                style = PulseType.label,
                                                color = sem.onAccentContainer,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }
                                    }
                                    if (isLoadingCommitment) {
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .clip(RoundedCornerShape(10.dp))
                                                .background(sem.cardBg)
                                                .padding(horizontal = 12.dp, vertical = 8.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                                        ) {
                                            SeverityGlyph(LedgerSeverity.Ok, glyphSize = 8.dp)
                                            Text(
                                                text = "正在同步${commitmentMonthNum}月应付账单与会员状态...",
                                                style = PulseType.label,
                                                color = sem.textMuted,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }
                                    }
                                }
                                Spacer(Modifier.height(26.dp))
                            }

                            // 1. 裸落地面 Hero（月度应付总计 + 切月胶囊 + 构成色带 + 三列核心 KPI）
                            Column(modifier = Modifier.fillMaxWidth()) {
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
                                            text = "${commitmentMonthNum}月应付总计",
                                            style = PulseType.meta,
                                            color = sem.textMuted,
                                            maxLines = 1,
                                            softWrap = false
                                        )
                                        PrivacyEyeToggle(
                                            hidden = LocalPrivacyHideAmounts.current,
                                            onToggle = onToggleHideAmounts,
                                            tint = sem.textMuted
                                        )
                                        PulseStatusPill(text = commitmentRelHint, tone = PulsePillTone.Neutral)
                                    }

                                    // 右上角紧凑切月胶囊：< 11月 >
                                    val monthSwitchShape = RoundedCornerShape(10.dp)
                                    Row(
                                        modifier = Modifier
                                            .height(30.dp)
                                            .clip(monthSwitchShape)
                                            .background(sem.cardBg)
                                            .border(BorderStroke(0.75.dp, sem.border), monthSwitchShape)
                                            .padding(horizontal = 2.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        IconButton(
                                            onClick = { onShiftCommitmentMonth(-1) },
                                            modifier = Modifier.size(26.dp)
                                        ) {
                                            Icon(
                                                LedgerIcons.ChevronLeft,
                                                contentDescription = "上个月",
                                                tint = sem.textSecondary,
                                                modifier = Modifier.size(16.dp)
                                            )
                                        }
                                        AnimatedContent(
                                            targetState = commitmentYm,
                                            transitionSpec = {
                                                PulseMotion.directionalSlide(forward = targetState >= initialState, fraction = 0.28f)
                                            },
                                            label = "sub_month_badge"
                                        ) { ymVal ->
                                            Text(
                                                text = formatCompactMonthBadge(ymVal, currentYm),
                                                style = PulseType.tab,
                                                color = sem.textPrimary,
                                                maxLines = 1,
                                                softWrap = false,
                                                modifier = Modifier
                                                    .clip(RoundedCornerShape(6.dp))
                                                    .clickable(enabled = ymVal != currentYm) { onResetCommitmentMonth() }
                                                    .padding(horizontal = 6.dp, vertical = 2.dp)
                                            )
                                        }
                                        IconButton(
                                            onClick = { onShiftCommitmentMonth(1) },
                                            modifier = Modifier.size(26.dp)
                                        ) {
                                            Icon(
                                                LedgerIcons.ChevronRight,
                                                contentDescription = "下个月",
                                                tint = sem.textSecondary,
                                                modifier = Modifier.size(16.dp)
                                            )
                                        }
                                    }
                                }

                                Spacer(Modifier.height(14.dp))
                                PulseAmountText(
                                    cents = activeCommitmentSummary.totalDueCents,
                                    style = PulseType.amountHero,
                                    color = if (activeCommitmentSummary.totalDueCents > 0L) sem.textPrimary else sem.textMuted,
                                    quietCents = true
                                )
                                Spacer(Modifier.height(10.dp))
                                Text(
                                    text = if (activeCommitmentSummary.itemCount > 0) {
                                        "共 ${activeCommitmentSummary.itemCount} 项待付 · 涵盖 ${nonZeroBreakdown.size} 类周期与信用账单"
                                    } else {
                                        "${commitmentMonthNum}月暂无已排期待付 · 点右上角箭头可预览下月"
                                    },
                                    style = PulseType.meta,
                                    color = sem.textMuted,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )

                                Spacer(Modifier.height(30.dp))
                                // 应付构成色带条 + 图腾摘要（视觉与首页预算进度条呼应）
                                Column(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text(
                                            text = if (nonZeroBreakdown.isNotEmpty()) "${commitmentMonthNum}月应付构成" else "账单构成",
                                            style = PulseType.label,
                                            color = sem.textSecondary
                                        )
                                        Text(
                                            text = "管理中 $totalManagedCount 项 · 续费 $plannedCount 项",
                                            style = PulseType.label,
                                            color = sem.textMuted
                                        )
                                    }

                                    // 8dp 弹簧形变多段构成色带条
                                    val barTotal = activeCommitmentSummary.totalDueCents.coerceAtLeast(1L).toFloat()
                                    val creditFrac by animateFloatAsState(
                                        targetValue = (nonZeroBreakdown.firstOrNull { it.type == "credit_bill" }?.amountCents ?: 0L) / barTotal,
                                        animationSpec = PulseMotion.smoothSpring(),
                                        label = "sub_seg_credit"
                                    )
                                    val loanFrac by animateFloatAsState(
                                        targetValue = (nonZeroBreakdown.firstOrNull { it.type == "friend_loan" }?.amountCents ?: 0L) / barTotal,
                                        animationSpec = PulseMotion.smoothSpring(),
                                        label = "sub_seg_loan"
                                    )
                                    val phoneFrac by animateFloatAsState(
                                        targetValue = (nonZeroBreakdown.firstOrNull { it.type == "phone_plan" }?.amountCents ?: 0L) / barTotal,
                                        animationSpec = PulseMotion.smoothSpring(),
                                        label = "sub_seg_phone"
                                    )
                                    val subFrac by animateFloatAsState(
                                        targetValue = (nonZeroBreakdown.firstOrNull { it.type == "subscription" }?.amountCents ?: 0L) / barTotal,
                                        animationSpec = PulseMotion.smoothSpring(),
                                        label = "sub_seg_sub"
                                    )
                                    val otherFrac by animateFloatAsState(
                                        targetValue = nonZeroBreakdown.filter {
                                            it.type !in setOf("credit_bill", "friend_loan", "phone_plan", "subscription")
                                        }.sumOf { it.amountCents } / barTotal,
                                        animationSpec = PulseMotion.smoothSpring(),
                                        label = "sub_seg_other"
                                    )
                                    Canvas(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .height(8.dp)
                                            .clip(CircleShape)
                                            .background(sem.raisedBg)
                                    ) {
                                        val segs = listOf(
                                            creditFrac to sem.dangerText,
                                            loanFrac to sem.warnText,
                                            phoneFrac to sem.successText,
                                            subFrac to sem.accent,
                                            otherFrac to sem.custodyText
                                        ).filter { it.first > 0.005f }
                                        if (segs.isNotEmpty()) {
                                            val gapPx = 2.dp.toPx()
                                            val totalGap = gapPx * (segs.size - 1)
                                            val availW = (size.width - totalGap).coerceAtLeast(0f)
                                            val sumF = segs.sumOf { it.first.toDouble() }.toFloat().coerceAtLeast(0.0001f)
                                            var x = 0f
                                            segs.forEachIndexed { idx, (f, col) ->
                                                val segW = if (idx == segs.lastIndex) {
                                                    (size.width - x).coerceAtLeast(0f)
                                                } else {
                                                    availW * (f / sumF)
                                                }
                                                drawRect(col, Offset(x, 0f), Size(segW, size.height))
                                                x += segW + gapPx
                                            }
                                        }
                                    }

                                    if (nonZeroBreakdown.isNotEmpty()) {
                                        FlowRow(
                                            horizontalArrangement = Arrangement.spacedBy(14.dp),
                                            verticalArrangement = Arrangement.spacedBy(6.dp)
                                        ) {
                                            nonZeroBreakdown.forEach { b ->
                                                val dotColor = when (b.type) {
                                                    "credit_bill" -> sem.dangerText
                                                    "friend_loan" -> sem.warnText
                                                    "phone_plan" -> sem.successText
                                                    "subscription" -> sem.accent
                                                    else -> sem.custodyText
                                                }
                                                Row(
                                                    verticalAlignment = Alignment.CenterVertically,
                                                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                                                ) {
                                                    Box(
                                                        modifier = Modifier
                                                            .size(7.dp)
                                                            .clip(CircleShape)
                                                            .background(dotColor)
                                                    )
                                                    Text(
                                                        text = b.label,
                                                        style = PulseType.label,
                                                        color = sem.textMuted,
                                                        maxLines = 1,
                                                        softWrap = false
                                                    )
                                                    Text(
                                                        text = displayMoneyYuan(b.amountCents),
                                                        style = PulseType.label,
                                                        fontWeight = FontWeight.SemiBold,
                                                        color = sem.textPrimary,
                                                        maxLines = 1,
                                                        softWrap = false
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }

                                Spacer(Modifier.height(34.dp))
                                // 底部三列核心指标（与首页三列完全同节奏，点击直接筛选并滚至下方清单）
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.Top
                                ) {
                                    Column(
                                        modifier = Modifier.clickable {
                                            val target = if (totalCreditOutstanding <= 0L && totalFriendLoanOutstanding > 0L) 2 else 1
                                            jumpToFilter(target)
                                        }
                                    ) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(5.dp)
                                        ) {
                                            KindGlyph(LedgerKind.Owed, color = sem.textSecondary, glyphSize = 10.dp)
                                            Text(
                                                text = if (totalFriendLoanOutstanding > 0L) "账单待还" else "信用待还",
                                                style = PulseType.label,
                                                color = sem.textMuted,
                                                maxLines = 1
                                            )
                                        }
                                        Spacer(Modifier.height(7.dp))
                                        PulseAmountText(
                                            cents = totalCreditOutstanding + totalFriendLoanOutstanding,
                                            style = PulseType.metric,
                                            color = sem.textPrimary
                                        )
                                        if (totalFriendLoanOutstanding > 0L) {
                                            Spacer(Modifier.height(2.dp))
                                            Text(
                                                text = "含借账 ${displayMoneyYuan(totalFriendLoanOutstanding, whole = true)}",
                                                style = PulseType.caption,
                                                color = sem.textMuted,
                                                maxLines = 1
                                            )
                                        }
                                    }

                                    Column(
                                        modifier = Modifier.clickable { jumpToFilter(3) }
                                    ) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(5.dp)
                                        ) {
                                            KindGlyph(LedgerKind.Prepaid, color = sem.textSecondary, glyphSize = 10.dp)
                                            Text("话费余额", style = PulseType.label, color = sem.textMuted, maxLines = 1)
                                        }
                                        Spacer(Modifier.height(7.dp))
                                        PulseAmountText(cents = totalPhoneBalance, style = PulseType.metric, color = sem.textPrimary)
                                    }

                                    Column(
                                        horizontalAlignment = Alignment.End,
                                        modifier = Modifier.clickable { jumpToFilter(4) }
                                    ) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(5.dp)
                                        ) {
                                            KindGlyph(LedgerKind.Recurring, color = sem.textSecondary, glyphSize = 10.dp)
                                            Text("会员月均", style = PulseType.label, color = sem.textMuted, maxLines = 1)
                                        }
                                        Spacer(Modifier.height(7.dp))
                                        PulseAmountText(cents = estMonthlyCents, style = PulseType.metric, color = sem.textPrimary)
                                    }
                                }
                            }

                            Spacer(Modifier.height(36.dp))

                            // 2. 底部双段 GroupedSurface 分组卡（与首页「本月待扣与预付 / 亲属卡余额」卡片结构 1:1 呼应）
                            PulseGroupedSurface {
                                // 上段：本月待付明细（原地展开，点击直达对应操作）
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .heightIn(min = 56.dp)
                                        .clickable {
                                            if (activeCommitmentSummary.itemCount > 0) {
                                                commitmentItemsExpanded = !commitmentItemsExpanded
                                            } else {
                                                onShiftCommitmentMonth(1)
                                            }
                                        }
                                        .padding(horizontal = 16.dp, vertical = 16.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        modifier = Modifier.weight(1f)
                                    ) {
                                        Text(
                                            text = "${commitmentMonthNum}月待付明细",
                                            style = PulseType.rowTitle,
                                            color = sem.textPrimary,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        if (activeCommitmentSummary.itemCount > 0) {
                                            PulseStatusPill("${activeCommitmentSummary.itemCount} 项", PulsePillTone.Neutral)
                                        }
                                    }
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                                    ) {
                                        if (activeCommitmentSummary.itemCount > 0) {
                                            PulseAmountText(
                                                cents = activeCommitmentSummary.totalDueCents,
                                                style = PulseType.rowAmount,
                                                color = sem.textPrimary
                                            )
                                            PulseRotatingChevron(
                                                expanded = commitmentItemsExpanded,
                                                tint = sem.textMuted,
                                                size = 18.dp
                                            )
                                        } else {
                                            Text("看下月 >", style = PulseType.tab, color = sem.accent)
                                        }
                                    }
                                }

                                PulseExpandableContent(
                                    visible = commitmentItemsExpanded && activeCommitmentSummary.items.isNotEmpty()
                                ) {
                                    activeCommitmentSummary.items.forEach { item ->
                                        PulseInsetDivider(start = 40.dp)
                                        MonthlyCommitmentItemRow(
                                            item = item,
                                            onClick = {
                                                when (item.actionTarget) {
                                                    "credit_bill" -> {
                                                        val target = creditBills.firstOrNull { it.id == item.refId }
                                                        if (target != null) {
                                                            payingCreditBill = target to commitmentYm
                                                        } else {
                                                            jumpToFilter(1)
                                                        }
                                                    }
                                                    "friend_loan" -> {
                                                        val target = friendLoans.firstOrNull { it.id == item.refId }
                                                        if (target != null && !target.isPaid) {
                                                            repayingFriendLoan = target
                                                        } else {
                                                            jumpToFilter(2)
                                                        }
                                                    }
                                                    "phone_plan" -> {
                                                        val target = phonePlans.firstOrNull { it.id == item.refId }
                                                        if (target != null) {
                                                            rechargingPhonePlan = target
                                                        } else {
                                                            jumpToFilter(3)
                                                        }
                                                    }
                                                    "subscription" -> {
                                                        val target = subscriptions.firstOrNull { it.id == item.refId }
                                                        if (target != null) {
                                                            renewingSub = target
                                                        } else {
                                                            jumpToFilter(4)
                                                        }
                                                    }
                                                    "recurring" -> onOpenCalendarSubTab(5)
                                                    "planned" -> onOpenCalendarSubTab(3)
                                                }
                                            }
                                        )
                                    }
                                }

                                HorizontalDivider(thickness = 0.75.dp, color = sem.divider)

                                // 下段：近 7 天需关注（有临期时展示最紧迫摘要并支持原地展开全部；无临期时显示安心状态）
                                if (totalWarnCount > 0) {
                                    val isCritical = topUrgentPreview?.second == true
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .heightIn(min = 64.dp)
                                            .clickable { dueSoonExpanded = !dueSoonExpanded }
                                            .padding(horizontal = 16.dp, vertical = 16.dp),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                                            modifier = Modifier.weight(1f)
                                        ) {
                                            SeverityGlyph(
                                                level = if (isCritical) LedgerSeverity.Critical else LedgerSeverity.Watch,
                                                glyphSize = 10.dp
                                            )
                                            Column(modifier = Modifier.weight(1f)) {
                                                Row(
                                                    verticalAlignment = Alignment.CenterVertically,
                                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                                ) {
                                                    Text(
                                                        text = "近期需关注",
                                                        style = PulseType.rowTitle,
                                                        color = sem.textPrimary,
                                                        maxLines = 1
                                                    )
                                                    PulseStatusPill(
                                                        text = "$totalWarnCount 项",
                                                        tone = if (isCritical) PulsePillTone.Crit else PulsePillTone.Warn
                                                    )
                                                }
                                                Spacer(Modifier.height(3.dp))
                                                Text(
                                                    text = topUrgentPreview?.first ?: "近 7 天内有账单或会员到期",
                                                    style = PulseType.meta,
                                                    color = sem.textMuted,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                            }
                                        }
                                        Spacer(Modifier.width(8.dp))
                                        PulseRotatingChevron(
                                            expanded = dueSoonExpanded,
                                            tint = sem.textMuted,
                                            size = 18.dp
                                        )
                                    }

                                    PulseExpandableContent(visible = dueSoonExpanded) {
                                        dueSoonCredits.forEach { c ->
                                            PulseInsetDivider(start = 40.dp)
                                            val lvl = if (c.isOverdue || c.daysUntilRepay <= 3) LedgerSeverity.Critical else LedgerSeverity.Watch
                                            val rightTxt = when {
                                                c.isOverdue -> "逾期 ${-c.daysUntilRepay} 天"
                                                c.daysUntilRepay == 0 -> "今日还款"
                                                else -> "${c.daysUntilRepay} 天"
                                            }
                                            Row(
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .background(sem.subCardBg.copy(alpha = 0.45f))
                                                    .clickable { payingCreditBill = c to c.nextBillYm }
                                                    .padding(horizontal = 16.dp, vertical = 11.dp),
                                                verticalAlignment = Alignment.CenterVertically
                                            ) {
                                                SeverityGlyph(lvl, glyphSize = 10.dp)
                                                Spacer(Modifier.width(12.dp))
                                                Column(modifier = Modifier.weight(1f)) {
                                                    Text(c.name, style = PulseType.rowTitle, color = sem.textPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                                    Text("下期应还 ${displayMoneyYuan(c.nextBillAmountCents)} · ${c.nextRepayDate.takeLast(5)}", style = PulseType.meta, color = sem.textMuted, maxLines = 1)
                                                }
                                                Text(rightTxt, style = PulseType.tab, color = if (lvl == LedgerSeverity.Critical) sem.dangerText else sem.warnText)
                                            }
                                        }
                                        dueSoonFriendLoans.forEach { loan ->
                                            PulseInsetDivider(start = 40.dp)
                                            val lvl = if (loan.isOverdue || loan.daysUntilDue <= 3) LedgerSeverity.Critical else LedgerSeverity.Watch
                                            val rightTxt = when {
                                                loan.isOverdue -> "逾期 ${-loan.daysUntilDue} 天"
                                                loan.daysUntilDue == 0 -> "今日归还"
                                                else -> "${loan.daysUntilDue} 天"
                                            }
                                            Row(
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .background(sem.subCardBg.copy(alpha = 0.45f))
                                                    .clickable { repayingFriendLoan = loan }
                                                    .padding(horizontal = 16.dp, vertical = 11.dp),
                                                verticalAlignment = Alignment.CenterVertically
                                            ) {
                                                SeverityGlyph(lvl, glyphSize = 10.dp)
                                                Spacer(Modifier.width(12.dp))
                                                Column(modifier = Modifier.weight(1f)) {
                                                    Text(
                                                        text = "还 ${loan.friendName}" + if (loan.title.isNotBlank()) " · ${loan.title}" else "",
                                                        style = PulseType.rowTitle,
                                                        color = sem.textPrimary,
                                                        maxLines = 1,
                                                        overflow = TextOverflow.Ellipsis
                                                    )
                                                    Text(
                                                        text = "朋友借账 ${displayMoneyYuan(loan.amountCents)} · ${loan.dueDate.takeLast(5).ifBlank { loan.dueYm }}",
                                                        style = PulseType.meta,
                                                        color = sem.textMuted,
                                                        maxLines = 1
                                                    )
                                                }
                                                Text(rightTxt, style = PulseType.tab, color = if (lvl == LedgerSeverity.Critical) sem.dangerText else sem.warnText)
                                            }
                                        }
                                        dueSoonPhones.forEach { p ->
                                            PulseInsetDivider(start = 40.dp)
                                            val lvl = if (p.isOverdue || p.balanceAfterNextBillCents < 0L || p.daysUntilRecharge <= 3) LedgerSeverity.Critical else LedgerSeverity.Watch
                                            val rightTxt = when {
                                                p.isOverdue -> "已欠费"
                                                p.daysUntilRecharge <= 0 -> "需充值"
                                                else -> "${p.daysUntilRecharge} 天"
                                            }
                                            Row(
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .background(sem.subCardBg.copy(alpha = 0.45f))
                                                    .clickable { rechargingPhonePlan = p }
                                                    .padding(horizontal = 16.dp, vertical = 11.dp),
                                                verticalAlignment = Alignment.CenterVertically
                                            ) {
                                                SeverityGlyph(lvl, glyphSize = 10.dp)
                                                Spacer(Modifier.width(12.dp))
                                                Column(modifier = Modifier.weight(1f)) {
                                                    Text(p.name, style = PulseType.rowTitle, color = sem.textPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                                    Text("余额 ${displayMoneyYuan(p.balanceCents)} · 预计充 ${displayMoneyYuan(p.rechargeAmountCents, whole = true)}", style = PulseType.meta, color = sem.textMuted, maxLines = 1)
                                                }
                                                Text(rightTxt, style = PulseType.tab, color = if (lvl == LedgerSeverity.Critical) sem.dangerText else sem.warnText)
                                            }
                                        }
                                        dueSoonList.forEach { item ->
                                            PulseInsetDivider(start = 40.dp)
                                            val lvl = if (item.daysLeft <= 3) LedgerSeverity.Critical else LedgerSeverity.Watch
                                            val rightTxt = if (item.daysLeft <= 0) "今天到期" else "${item.daysLeft} 天"
                                            Row(
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .background(sem.subCardBg.copy(alpha = 0.45f))
                                                    .clickable {
                                                        renewingSub = item
                                                    }
                                                    .padding(horizontal = 16.dp, vertical = 11.dp),
                                                verticalAlignment = Alignment.CenterVertically
                                            ) {
                                                SeverityGlyph(lvl, glyphSize = 10.dp)
                                                Spacer(Modifier.width(12.dp))
                                                Column(modifier = Modifier.weight(1f)) {
                                                    Text(item.name, style = PulseType.rowTitle, color = sem.textPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                                    Text("${item.expireDate.takeLast(5)} 到期 · ${if (item.renewMode == "auto") "自动续费" else "手动续费"}", style = PulseType.meta, color = sem.textMuted, maxLines = 1)
                                                }
                                                Text(rightTxt, style = PulseType.tab, color = if (lvl == LedgerSeverity.Critical) sem.dangerText else sem.warnText)
                                            }
                                        }
                                    }
                                } else {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .heightIn(min = 64.dp)
                                            .clickable { jumpToFilter(0) }
                                            .padding(horizontal = 16.dp, vertical = 16.dp),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                                            modifier = Modifier.weight(1f)
                                        ) {
                                            SeverityGlyph(LedgerSeverity.Ok, glyphSize = 10.dp)
                                            Column(modifier = Modifier.weight(1f)) {
                                                Text(
                                                    text = "近 7 天无临期账单",
                                                    style = PulseType.rowTitle,
                                                    color = sem.textPrimary,
                                                    maxLines = 1
                                                )
                                                Spacer(Modifier.height(3.dp))
                                                Text(
                                                    text = "信用还款、话费续航与会员续费均正常",
                                                    style = PulseType.meta,
                                                    color = sem.textMuted,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                            }
                                        }
                                        Spacer(Modifier.width(8.dp))
                                        Text("查看全部", style = PulseType.tab, color = sem.accent)
                                    }
                                }
                            }
                        }

                        // 首屏底部轻量上滑引导（点击平滑滚动到下方分类与清单区）
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = 20.dp, bottom = 16.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(999.dp))
                                    .clickable {
                                        scope.launch { listState.animateScrollToItem(1) }
                                    }
                                    .padding(horizontal = 6.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(5.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.KeyboardArrowDown,
                                    contentDescription = "下滑查看清单",
                                    tint = sem.accent,
                                    modifier = Modifier.size(16.dp)
                                )
                                Text(
                                    text = "上滑查看全部账单与会员（$totalManagedCount 项）· 分类筛选",
                                    style = PulseType.label,
                                    color = sem.textMuted,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                }

                // 1. 下滑区顶部：细分隔标题 + iOS 弹簧滑动筛选胶囊行（保持横向可滑，选中底块按弹簧平滑跟随）
                item(key = "filter_pills") {
                    val density = LocalDensity.current
                    val pillBounds = remember { mutableStateMapOf<Int, Pair<Float, Float>>() }
                    val activeBounds = pillBounds[filterMode]
                    val thumbX by animateFloatAsState(
                        targetValue = activeBounds?.first ?: 0f,
                        animationSpec = PulseMotion.snappySpring(),
                        label = "subs_filter_thumb_x"
                    )
                    val thumbW by animateFloatAsState(
                        targetValue = activeBounds?.second ?: 0f,
                        animationSpec = PulseMotion.snappySpring(),
                        label = "subs_filter_thumb_w"
                    )
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(14.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            HorizontalDivider(modifier = Modifier.weight(1f), thickness = 0.75.dp, color = sem.divider)
                            Text("分类与清单", style = PulseType.caption, color = sem.faint)
                            HorizontalDivider(modifier = Modifier.weight(1f), thickness = 0.75.dp, color = sem.divider)
                        }
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState())
                        ) {
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(sem.subCardBg)
                                    .padding(3.dp)
                            ) {
                                if (activeBounds != null && thumbW > 1f) {
                                    Box(
                                        modifier = Modifier
                                            .offset { IntOffset(thumbX.roundToInt(), 0) }
                                            .width(with(density) { thumbW.toDp() })
                                            .height(30.dp)
                                            .clip(RoundedCornerShape(9.dp))
                                            .background(sem.cardBg)
                                            .border(0.5.dp, sem.border.copy(alpha = 0.7f), RoundedCornerShape(9.dp))
                                    )
                                }
                                Row(
                                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    val tabs = listOf(
                                        "全部" to null,
                                        "白条·月付" to creditBills.size,
                                        "朋友借账" to friendLoans.size,
                                        "话费" to phonePlans.size,
                                        "会员" to subscriptions.size
                                    )
                                    tabs.forEachIndexed { idx, (lbl, cnt) ->
                                        val active = filterMode == idx
                                        val labelColor by animateColorAsState(
                                            targetValue = if (active) sem.textPrimary else sem.textMuted,
                                            animationSpec = tween(durationMillis = 170),
                                            label = "subs_filter_fg_$idx"
                                        )
                                        Box(
                                            modifier = Modifier
                                                .height(30.dp)
                                                .onGloballyPositioned { coords ->
                                                    val x = coords.positionInParent().x
                                                    val w = coords.size.width.toFloat()
                                                    val prev = pillBounds[idx]
                                                    if (prev == null || abs(prev.first - x) > 0.5f || abs(prev.second - w) > 0.5f) {
                                                        pillBounds[idx] = x to w
                                                    }
                                                }
                                                .clip(RoundedCornerShape(9.dp))
                                                .clickable(
                                                    interactionSource = remember { MutableInteractionSource() },
                                                    indication = null
                                                ) { filterMode = idx }
                                                .padding(horizontal = 11.dp),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            Row(
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(4.dp)
                                            ) {
                                                Text(
                                                    text = lbl,
                                                    style = PulseType.tab,
                                                    color = labelColor,
                                                    maxLines = 1,
                                                    softWrap = false
                                                )
                                                if (cnt != null) {
                                                    Text(
                                                        text = "$cnt",
                                                        style = PulseType.caption,
                                                        color = if (active) sem.accent else sem.textMuted,
                                                        maxLines = 1,
                                                        softWrap = false
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                // 2. 筛选结果区（固定单槽 + 最小视口托底高度，彻底杜绝下滑后切白条/借账/话费/会员时的列表跳变！）
                item(key = "subs_filtered_content") {
                    AnimatedContent(
                        targetState = filterMode,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = (viewportHeight - 142.dp).coerceAtLeast(320.dp)),
                        transitionSpec = {
                            PulseMotion.directionalSlide(forward = targetState >= initialState, fraction = 0.08f)
                        },
                        label = "subs_filter_content"
                    ) { activeFilter ->
                        Column(
                            modifier = Modifier.fillMaxWidth(),
                            verticalArrangement = Arrangement.spacedBy(20.dp)
                        ) {
                            // 白条与信用账单区块
                            if (activeFilter == 0 || activeFilter == 1) {
                                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    PulseSectionHeader(
                                        title = "白条与信用账单",
                                        kind = LedgerKind.Owed,
                                        count = creditBills.size,
                                        action = "添加账单",
                                        onAction = { creditDraftDialog = CreditBillDraft(owner = selectedOwner) }
                                    )
                                    if (creditBills.isEmpty()) {
                                        PulseGroupedSurface(modifier = Modifier.clickable { creditDraftDialog = CreditBillDraft(owner = selectedOwner) }) {
                                            Box(Modifier.fillMaxWidth().padding(20.dp), contentAlignment = Alignment.Center) {
                                                Text("暂未添加京东白条、抖音月付等信用账单，点击添加", style = PulseType.meta, color = sem.textMuted)
                                            }
                                        }
                                    } else {
                                        creditBills.forEach { bill ->
                                            CreditBillCard(
                                                bill = bill,
                                                onPayClick = { payingCreditBill = bill to null },
                                                onEditClick = {
                                                    creditDraftDialog = CreditBillDraft(
                                                        editingId = bill.id,
                                                        name = bill.name,
                                                        provider = bill.provider,
                                                        repayDay = bill.repayDay,
                                                        autoRepay = bill.autoRepay,
                                                        repayAccount = bill.repayAccount,
                                                        creditLimitCents = bill.creditLimitCents,
                                                        availableLimitCents = bill.availableLimitCents,
                                                        monthlyBills = bill.monthlyBills,
                                                        remindDaysBefore = bill.remindDaysBefore,
                                                        category = bill.category,
                                                        owner = bill.owner,
                                                        note = bill.note
                                                    )
                                                },
                                                onDeleteClick = { deletingCreditBill = bill }
                                            )
                                        }
                                    }
                                }
                            }

                            // 朋友借账区块（单期待还，卡片内直接切换「未还 / 已还」）
                            if (activeFilter == 0 || activeFilter == 2) {
                                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    PulseSectionHeader(
                                        title = if (unpaidFriendLoanCount > 0) "朋友借账（$unpaidFriendLoanCount 笔未还）" else "朋友借账",
                                        kind = LedgerKind.Owed,
                                        count = sortedFriendLoans.size,
                                        action = "记一笔",
                                        onAction = { friendLoanDraftDialog = FriendLoanDraft(owner = selectedOwner) }
                                    )
                                    if (sortedFriendLoans.isEmpty()) {
                                        PulseGroupedSurface(modifier = Modifier.clickable { friendLoanDraftDialog = FriendLoanDraft(owner = selectedOwner) }) {
                                            Box(Modifier.fillMaxWidth().padding(20.dp), contentAlignment = Alignment.Center) {
                                                Text("暂无朋友借账记录，点击记一笔单期借账", style = PulseType.meta, color = sem.textMuted)
                                            }
                                        }
                                    } else {
                                        sortedFriendLoans.forEach { loan ->
                                            FriendLoanCard(
                                                loan = loan,
                                                onRequestMarkPaid = { repayingFriendLoan = loan },
                                                onRevertUnpaid = { onSetFriendLoanStatus(loan.id, false, false) },
                                                onEditClick = {
                                                    friendLoanDraftDialog = FriendLoanDraft(
                                                        editingId = loan.id,
                                                        friendName = loan.friendName,
                                                        title = loan.title,
                                                        amountCents = loan.amountCents,
                                                        dueYm = loan.dueYm,
                                                        dueDate = loan.dueDate,
                                                        isPaid = loan.isPaid,
                                                        remindDaysBefore = loan.remindDaysBefore,
                                                        category = loan.category,
                                                        owner = loan.owner,
                                                        note = loan.note
                                                    )
                                                },
                                                onDeleteClick = { deletingFriendLoan = loan }
                                            )
                                        }
                                    }
                                }
                            }

                            // 电话费与套餐区块
                            if (activeFilter == 0 || activeFilter == 3) {
                                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    PulseSectionHeader(
                                        title = "电话费与套餐",
                                        kind = LedgerKind.Prepaid,
                                        count = phonePlans.size,
                                        action = "添加电话卡",
                                        onAction = { phoneDraftDialog = PhonePlanDraft(owner = selectedOwner) }
                                    )
                                    if (phonePlans.isEmpty()) {
                                        PulseGroupedSurface(modifier = Modifier.clickable { phoneDraftDialog = PhonePlanDraft(owner = selectedOwner) }) {
                                            Box(Modifier.fillMaxWidth().padding(20.dp), contentAlignment = Alignment.Center) {
                                                Text("暂未添加电话卡，点击添加以追踪余额与续航期数", style = PulseType.meta, color = sem.textMuted)
                                            }
                                        }
                                    } else {
                                        phonePlans.forEach { plan ->
                                            PhonePlanCard(
                                                plan = plan,
                                                onRechargeClick = { rechargingPhonePlan = plan },
                                                onEditClick = {
                                                    phoneDraftDialog = PhonePlanDraft(
                                                        editingId = plan.id,
                                                        name = plan.name,
                                                        carrier = plan.carrier,
                                                        phoneTail = plan.phoneTail,
                                                        planDescription = plan.planDescription,
                                                        monthlyFeeCents = plan.monthlyFeeCents,
                                                        rechargeAmountCents = plan.rechargeAmountCents,
                                                        balanceCents = plan.balanceCents,
                                                        billingDay = plan.billingDay,
                                                        deductMode = plan.deductMode,
                                                        lowBalanceThresholdCents = plan.lowBalanceThresholdCents,
                                                        remindDaysBefore = plan.remindDaysBefore,
                                                        category = plan.category,
                                                        owner = plan.owner,
                                                        note = plan.note
                                                    )
                                                },
                                                onDeleteClick = { deletingPhonePlan = plan }
                                            )
                                        }
                                    }
                                }
                            }

                            // 会员订阅（按剩余天数严格排序 + 40dp 剩余天数左列 + 68dp 内缩分割线）
                            if (activeFilter == 0 || activeFilter == 4) {
                                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    PulseSectionHeader(
                                        title = "会员订阅（按剩余天数排序）",
                                        kind = LedgerKind.Recurring,
                                        count = sortedSubs.size,
                                        action = "添加会员",
                                        onAction = { draftDialog = SubscriptionDraft(renewMode = "manual", planRenew = false) }
                                    )
                                    if (sortedSubs.isEmpty()) {
                                        PulseGroupedSurface {
                                            Column(
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .padding(24.dp),
                                                horizontalAlignment = Alignment.CenterHorizontally,
                                                verticalArrangement = Arrangement.spacedBy(4.dp)
                                            ) {
                                                Text("暂未登记会员订阅", style = PulseType.rowTitle, color = sem.textSecondary)
                                                Text("点右上角「AI 识图」可直接识别会员截屏并估价", style = PulseType.meta, color = sem.textMuted)
                                            }
                                        }
                                    } else {
                                        PulseGroupedSurface {
                                            sortedSubs.forEachIndexed { idx, sub ->
                                                if (idx > 0) PulseInsetDivider(start = 68.dp)
                                                SubscriptionCompactRow(
                                                    sub = sub,
                                                    expanded = expandedSubId == sub.id,
                                                    onToggleExpand = {
                                                        expandedSubId = if (expandedSubId == sub.id) null else sub.id
                                                    },
                                                    onClickEdit = {
                                                        draftDialog = SubscriptionDraft(
                                                            editingId = sub.id,
                                                            name = sub.name,
                                                            amountCents = sub.amountCents,
                                                            priceEstimated = sub.priceEstimated,
                                                            priceSource = sub.priceSource,
                                                            billingCycle = sub.billingCycle,
                                                            expireDate = sub.expireDate,
                                                            renewMode = sub.renewMode,
                                                            renewModeNeedsChoice = false,
                                                            planRenew = sub.planRenew,
                                                            remindDaysBefore = sub.remindDaysBefore,
                                                            category = sub.category,
                                                            owner = sub.owner,
                                                            note = sub.note
                                                        )
                                                    },
                                                    onClickRenew = { renewingSub = sub },
                                                    onSwitchRenewMode = { newMode ->
                                                        onSwitchRenewMode(sub.id, newMode, newMode == "auto")
                                                    },
                                                    onTogglePlanRenew = { plan -> onTogglePlanRenew(sub.id, plan) }
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    // 会员一键「我已续费」确认弹窗（支持智能关联近期已入账账单 / 仅手动顺延周期 / 可选补记支出）
    renewingSub?.let { targetSub ->
        SubscriptionRenewDialog(
            prefs = prefs,
            sub = targetSub,
            onDismiss = { renewingSub = null },
            onOpenEdit = {
                renewingSub = null
                draftDialog = SubscriptionDraft(
                    editingId = targetSub.id,
                    name = targetSub.name,
                    amountCents = targetSub.amountCents,
                    priceEstimated = targetSub.priceEstimated,
                    priceSource = targetSub.priceSource,
                    billingCycle = targetSub.billingCycle,
                    expireDate = targetSub.expireDate,
                    renewMode = targetSub.renewMode,
                    renewModeNeedsChoice = false,
                    planRenew = targetSub.planRenew,
                    remindDaysBefore = targetSub.remindDaysBefore,
                    category = targetSub.category,
                    owner = targetSub.owner,
                    note = targetSub.note
                )
            },
            onConfirm = { amountCents, newExpireDate, matchedTxId, recordExpense, note ->
                renewingSub = null
                onRenewSubscription(targetSub.id, amountCents, newExpireDate, matchedTxId, recordExpense, note)
            }
        )
    }

    // DeepSeek 会员识图醒目动态加载弹窗
    loadingMessage?.let { msg ->
        DeepSeekLoadingDialog(
            title = "DeepSeek 正在识别会员截图",
            stageDetail = msg,
            activeStepIndex = scanStepIndex,
            steps = listOf("本机离线 OCR 扫字", "DeepSeek Flash 视觉分析与联网核价", "生成会员续费草稿"),
            engineBadge = "DeepSeek Flash",
            onCancel = {
                scanJob?.cancel()
                scanJob = null
                loadingMessage = null
            }
        )
    }

    if (batchScanUris.isNotEmpty()) {
        BatchSubscriptionImportDialog(
            prefs = prefs,
            uris = batchScanUris,
            selectedOwner = selectedOwner,
            custodyName = custodyName,
            onDismiss = { batchScanUris = emptyList() },
            onImported = {
                batchScanUris = emptyList()
                onRefresh()
            }
        )
    }

    // 会员新增 / 编辑确认弹窗
    draftDialog?.let { initial ->
        SubscriptionEditorDialog(
            prefs = prefs,
            initial = initial,
            custodyName = custodyName,
            headerBanner = draftDialogBanner,
            onDismiss = {
                draftDialog = null
                draftDialogBanner = null
            },
            onDelete = initial.editingId?.let { id ->
                {
                    draftDialog = null
                    draftDialogBanner = null
                    onDeleteSubscription(id)
                }
            },
            onSave = { finalDraft ->
                draftDialog = null
                draftDialogBanner = null
                if (finalDraft.editingId != null) {
                    onUpdateSubscription(finalDraft.editingId, finalDraft)
                } else {
                    onCreateSubscription(finalDraft)
                }
            }
        )
    }

    // 电话卡新增 / 编辑校准弹窗
    phoneDraftDialog?.let { initialPhone ->
        PhonePlanEditorDialog(
            initial = initialPhone,
            custodyName = custodyName,
            onDismiss = { phoneDraftDialog = null },
            onSave = { finalDraft ->
                phoneDraftDialog = null
                if (finalDraft.editingId != null) {
                    onUpdatePhonePlan(finalDraft.editingId, finalDraft)
                } else {
                    onCreatePhonePlan(finalDraft)
                }
            }
        )
    }

    // 电话卡充值确认弹窗
    rechargingPhonePlan?.let { targetPlan ->
        PhoneRechargeConfirmDialog(
            prefs = prefs,
            plan = targetPlan,
            onDismiss = { rechargingPhonePlan = null },
            onConfirm = { amountCents, matchedTxId, recordExpense ->
                rechargingPhonePlan = null
                onRechargePhonePlan(targetPlan.id, amountCents, matchedTxId, recordExpense)
            }
        )
    }

    // 删除电话卡二次确认弹窗
    deletingPhonePlan?.let { targetPlan ->
        AlertDialog(
            onDismissRequest = { deletingPhonePlan = null },
            title = { Text("删除电话卡", fontSize = 16.sp, fontWeight = FontWeight.Bold) },
            text = {
                Text(
                    "确定要删除「${targetPlan.name}」吗？删除后将不再自动扣月租或参与本月待扣预警。",
                    fontSize = 13.sp
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        val id = targetPlan.id
                        deletingPhonePlan = null
                        onDeletePhonePlan(id)
                    }
                ) { Text("确认删除") }
            },
            dismissButton = {
                TextButton(onClick = { deletingPhonePlan = null }) { Text("取消") }
            }
        )
    }

    // 信用账单新增 / 编辑弹窗（京东白条 / 抖音月付等）
    creditDraftDialog?.let { initialBill ->
        CreditBillEditorDialog(
            initial = initialBill,
            custodyName = custodyName,
            onDismiss = { creditDraftDialog = null },
            onSave = { finalDraft ->
                creditDraftDialog = null
                if (finalDraft.editingId != null) {
                    onUpdateCreditBill(finalDraft.editingId, finalDraft)
                } else {
                    onCreateCreditBill(finalDraft)
                }
            }
        )
    }

    // 信用账单标记已还弹窗
    payingCreditBill?.let { (targetBill, initYm) ->
        CreditBillPayDialog(
            bill = targetBill,
            initialYm = initYm,
            onDismiss = { payingCreditBill = null },
            onConfirm = { ym, amountCents, recordExpense ->
                payingCreditBill = null
                onPayCreditBill(targetBill.id, ym, amountCents, recordExpense)
            }
        )
    }

    // 删除信用账单二次确认弹窗
    deletingCreditBill?.let { targetBill ->
        AlertDialog(
            onDismissRequest = { deletingCreditBill = null },
            title = { Text("删除信用账单", fontSize = 16.sp, fontWeight = FontWeight.Bold) },
            text = {
                Text(
                    "确定要删除「${targetBill.name}」吗？删除后将不再参与月账单待扣汇总。",
                    fontSize = 13.sp
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        val id = targetBill.id
                        deletingCreditBill = null
                        onDeleteCreditBill(id)
                    }
                ) { Text("确认删除") }
            },
            dismissButton = {
                TextButton(onClick = { deletingCreditBill = null }) { Text("取消") }
            }
        )
    }

    // 朋友借账新增 / 编辑弹窗
    friendLoanDraftDialog?.let { initialLoan ->
        FriendLoanEditorDialog(
            initial = initialLoan,
            custodyName = custodyName,
            onDismiss = { friendLoanDraftDialog = null },
            onSave = { finalDraft ->
                friendLoanDraftDialog = null
                if (finalDraft.editingId != null) {
                    onUpdateFriendLoan(finalDraft.editingId, finalDraft)
                } else {
                    onCreateFriendLoan(finalDraft)
                }
            }
        )
    }

    // 朋友借账标记已还弹窗
    repayingFriendLoan?.let { targetLoan ->
        FriendLoanRepayDialog(
            loan = targetLoan,
            onDismiss = { repayingFriendLoan = null },
            onConfirm = { recordExpense ->
                repayingFriendLoan = null
                onSetFriendLoanStatus(targetLoan.id, true, recordExpense)
            }
        )
    }

    // 删除朋友借账二次确认弹窗
    deletingFriendLoan?.let { targetLoan ->
        AlertDialog(
            onDismissRequest = { deletingFriendLoan = null },
            title = { Text("删除朋友借账", fontSize = 16.sp, fontWeight = FontWeight.Bold) },
            text = {
                Text(
                    "确定要删除「${targetLoan.friendName}」（${formatMoneyYuan(targetLoan.amountCents)}）这条借账记录吗？",
                    fontSize = 13.sp
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        val id = targetLoan.id
                        deletingFriendLoan = null
                        onDeleteFriendLoan(id)
                    }
                ) { Text("确认删除") }
            },
            dismissButton = {
                TextButton(onClick = { deletingFriendLoan = null }) { Text("取消") }
            }
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SubscriptionCompactRow(
    sub: SubscriptionItem,
    expanded: Boolean,
    onToggleExpand: () -> Unit,
    onClickEdit: () -> Unit,
    onClickRenew: () -> Unit,
    onSwitchRenewMode: (String) -> Unit,
    onTogglePlanRenew: (Boolean) -> Unit
) {
    val sem = LocalLedgerColors.current
    val cycleLabel = when (sub.billingCycle) {
        "yearly" -> "年"
        "quarterly" -> "季"
        "once" -> "次"
        else -> "月"
    }
    val isAuto = sub.renewMode == "auto"

    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(onClick = onToggleExpand)
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            // 40dp 剩余天数左列（决定性信息置前，仅 ≤ 7 天着色）
            PulseDaysLeftColumn(days = sub.daysLeft, isExpired = sub.isExpired)
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = sub.name,
                    style = PulseType.rowTitle,
                    color = sem.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = "${sub.expireDate.takeLast(5)} · ${if (isAuto) "自动续费" else "手动续费"} · ${if (sub.planRenew) "已入预算" else "未入预算"}",
                    style = PulseType.meta,
                    color = sem.textMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Spacer(Modifier.width(10.dp))
            Column(horizontalAlignment = Alignment.End) {
                if (sub.amountCents > 0L) {
                    PulseAmountText(
                        cents = sub.amountCents,
                        style = PulseType.rowAmount,
                        color = sem.textPrimary,
                        prefix = if (sub.priceEstimated) "≈" else ""
                    )
                } else {
                    Text("待定", style = PulseType.rowAmount, color = sem.textMuted)
                }
                Text(
                    text = "/$cycleLabel",
                    style = PulseType.caption,
                    color = sem.textMuted,
                    maxLines = 1,
                    softWrap = false
                )
            }
        }

        // 临期或已过期时，直接提供一键「我已续费」快捷决策条（手动续费保留「计入预扣 / 不续」快捷操作）
        if (sub.isDueSoon || sub.isExpired) {
            val stripBg = if (sub.isExpired) sem.dangerBg else sem.warnBg
            val stripFg = if (sub.isExpired) sem.dangerText else sem.warnText
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 68.dp, end = 16.dp, bottom = 12.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(stripBg)
                    .padding(horizontal = 12.dp, vertical = 9.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = when {
                            sub.isExpired -> "已过期，已经手动续费了吗？"
                            !isAuto -> "即将到期，本期已续费吗？"
                            else -> "即将到期，若已手动续费可一键更新"
                        },
                        style = PulseType.label,
                        color = stripFg,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    Spacer(Modifier.width(8.dp))
                    Box(
                        modifier = Modifier
                            .height(28.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .background(sem.accent)
                            .clickable(onClick = onClickRenew)
                            .padding(horizontal = 10.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = "我已续费",
                            style = PulseType.caption,
                            color = sem.onAccent,
                            maxLines = 1,
                            softWrap = false
                        )
                    }
                }
                if (!isAuto) {
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Box(
                            modifier = Modifier
                                .height(26.dp)
                                .clip(RoundedCornerShape(8.dp))
                                .background(sem.selectedBg)
                                .clickable { if (!sub.planRenew) onTogglePlanRenew(true) }
                                .padding(horizontal = 10.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = if (sub.planRenew) "已入预扣" else "计入预扣",
                                style = PulseType.caption,
                                color = sem.onAccentContainer
                            )
                        }
                        Box(
                            modifier = Modifier
                                .height(26.dp)
                                .clip(RoundedCornerShape(8.dp))
                                .border(0.75.dp, stripFg.copy(alpha = 0.35f), RoundedCornerShape(8.dp))
                                .clickable { if (sub.planRenew) onTogglePlanRenew(false) }
                                .padding(horizontal = 10.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = if (!sub.planRenew) "已不续" else "本期不续",
                                style = PulseType.caption,
                                color = stripFg
                            )
                        }
                    }
                }
            }
        }

        // 点击展开的操作行（苹果临界弹簧展开，内缩 68dp 对齐正文）
        PulseExpandableContent(visible = expanded) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 68.dp, end = 16.dp, bottom = 12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (sub.note.isNotBlank() || sub.priceSource.isNotBlank()) {
                    val infoLine = buildList {
                        if (sub.priceSource.isNotBlank()) add("价格：${sub.priceSource}")
                        if (sub.note.isNotBlank()) add("备注：${sub.note}")
                    }.joinToString(" · ")
                    Text(
                        text = infoLine,
                        style = PulseType.caption,
                        color = sem.textMuted,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .height(32.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(sem.accent)
                            .clickable(onClick = onClickRenew)
                            .padding(horizontal = 12.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = "我已续费",
                            style = PulseType.caption,
                            color = sem.onAccent,
                            maxLines = 1,
                            softWrap = false
                        )
                    }
                    Box(
                        modifier = Modifier
                            .height(32.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .border(0.75.dp, sem.borderStrong, RoundedCornerShape(10.dp))
                            .clickable { onSwitchRenewMode(if (isAuto) "manual" else "auto") }
                            .padding(horizontal = 10.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = if (isAuto) "切为手动" else "切为自动",
                            style = PulseType.caption,
                            color = sem.textSecondary
                        )
                    }
                    Box(
                        modifier = Modifier
                            .height(32.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(sem.selectedBg)
                            .clickable { onTogglePlanRenew(!sub.planRenew) }
                            .padding(horizontal = 10.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = if (sub.planRenew) "移出预算" else "加入预算",
                            style = PulseType.caption,
                            color = sem.onAccentContainer
                        )
                    }
                    Box(
                        modifier = Modifier
                            .height(32.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .clickable(onClick = onClickEdit)
                            .padding(horizontal = 8.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = "编辑详情",
                            style = PulseType.tab,
                            color = sem.accent
                        )
                    }
                }
            }
        }
    }
}

private fun estimateNextExpireDateLocal(currentExpire: String, billingCycle: String): String {
    val todayCal = Calendar.getInstance()
    val parsed = Regex("^(\\d{4})-(\\d{2})-(\\d{2})$").find(currentExpire.trim())
    val baseCal = Calendar.getInstance()
    if (parsed != null) {
        val y = parsed.groupValues[1].toIntOrNull()
        val m = parsed.groupValues[2].toIntOrNull()
        val d = parsed.groupValues[3].toIntOrNull()
        if (y != null && m != null && d != null) {
            baseCal.set(y, m - 1, d, 0, 0, 0)
            val diffDays = ((baseCal.timeInMillis - todayCal.timeInMillis) / 86_400_000L)
            if (diffDays < 0L || diffDays > 45L) {
                baseCal.timeInMillis = todayCal.timeInMillis
            }
        }
    }
    when (billingCycle) {
        "yearly" -> baseCal.add(Calendar.MONTH, 12)
        "quarterly" -> baseCal.add(Calendar.MONTH, 3)
        "monthly" -> baseCal.add(Calendar.MONTH, 1)
        else -> baseCal.add(Calendar.DAY_OF_MONTH, 30)
    }
    return String.format(
        Locale.US,
        "%04d-%02d-%02d",
        baseCal.get(Calendar.YEAR),
        baseCal.get(Calendar.MONTH) + 1,
        baseCal.get(Calendar.DAY_OF_MONTH)
    )
}

@Composable
private fun SubscriptionRenewDialog(
    prefs: Prefs,
    sub: SubscriptionItem,
    onDismiss: () -> Unit,
    onOpenEdit: () -> Unit,
    onConfirm: (amountCents: Long?, newExpireDate: String?, matchedTxId: Long?, recordExpense: Boolean, note: String) -> Unit
) {
    val sem = LocalLedgerColors.current
    var loadingCandidates by remember(sub.id) { mutableStateOf(true) }
    var candidates by remember(sub.id) { mutableStateOf<List<SubscriptionCandidateBill>>(emptyList()) }
    var selectedCandidateId by remember(sub.id) { mutableStateOf<Long?>(null) }
    var amountText by remember(sub.id) {
        mutableStateOf(
            if (sub.amountCents > 0L) String.format(Locale.US, "%.2f", sub.amountCents / 100.0) else ""
        )
    }
    var nextExpireText by remember(sub.id) {
        mutableStateOf(estimateNextExpireDateLocal(sub.expireDate, sub.billingCycle))
    }
    var defaultServerExpire by remember(sub.id) {
        mutableStateOf(estimateNextExpireDateLocal(sub.expireDate, sub.billingCycle))
    }
    var recordExpense by remember(sub.id) { mutableStateOf(false) }
    var errorTip by remember(sub.id) { mutableStateOf("") }

    LaunchedEffect(sub.id) {
        loadingCandidates = true
        val res = withContext(Dispatchers.IO) {
            BackendClient(prefs).fetchSubscriptionCandidateBills(sub.id)
        }
        loadingCandidates = false
        if (res != null) {
            if (res.defaultNextExpireDate.isNotBlank()) {
                defaultServerExpire = res.defaultNextExpireDate
                nextExpireText = res.defaultNextExpireDate
            }
            candidates = res.candidates
            val top = res.candidates.firstOrNull()
            if (top != null && (top.strongMatch || top.score >= 45)) {
                selectedCandidateId = top.id
                if (top.amountCents > 0L) {
                    amountText = String.format(Locale.US, "%.2f", top.amountCents / 100.0)
                }
                if (top.suggestedExpireDate.isNotBlank()) {
                    nextExpireText = top.suggestedExpireDate
                }
                recordExpense = false
            }
        }
    }

    val selectedCandidate = candidates.firstOrNull { it.id == selectedCandidateId }
    val cycleLabel = when (sub.billingCycle) {
        "yearly" -> "年付 (+12个月)"
        "quarterly" -> "季付 (+3个月)"
        "once" -> "单次 (+30天)"
        else -> "月付 (+1个月)"
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "确认已续费 · ${sub.name}",
                    style = PulseType.titleSmall,
                    color = sem.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                Text(
                    text = "编辑",
                    style = PulseType.tab,
                    color = sem.accent,
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .clickable(onClick = onOpenEdit)
                        .padding(horizontal = 6.dp, vertical = 2.dp)
                )
            }
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = "当前到期 ${sub.expireDate}（$cycleLabel）。确认后将自动顺延到期日并解除本期「待扣款」状态。",
                    style = PulseType.meta,
                    color = sem.textMuted
                )

                // 智能检索近期疑似已入账账单
                if (loadingCandidates) {
                    Text("正在检索近期疑似已入账的续费账单...", style = PulseType.caption, color = sem.textMuted)
                } else if (candidates.isNotEmpty()) {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "发现近期疑似已入账账单（点击关联）",
                                style = PulseType.label,
                                color = sem.accent
                            )
                            if (selectedCandidateId != null) {
                                Text(
                                    text = "取消关联",
                                    style = PulseType.caption,
                                    color = sem.textMuted,
                                    modifier = Modifier.clickable {
                                        selectedCandidateId = null
                                        nextExpireText = defaultServerExpire
                                        if (sub.amountCents > 0L) {
                                            amountText = String.format(Locale.US, "%.2f", sub.amountCents / 100.0)
                                        }
                                    }
                                )
                            }
                        }
                        candidates.take(3).forEach { bill ->
                            val picked = selectedCandidateId == bill.id
                            val shape = RoundedCornerShape(10.dp)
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
                                            selectedCandidateId = null
                                            nextExpireText = defaultServerExpire
                                        } else {
                                            selectedCandidateId = bill.id
                                            if (bill.amountCents > 0L) {
                                                amountText = String.format(Locale.US, "%.2f", bill.amountCents / 100.0)
                                            }
                                            if (bill.suggestedExpireDate.isNotBlank()) {
                                                nextExpireText = bill.suggestedExpireDate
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
                                        text = bill.merchant.ifBlank { bill.purpose.ifBlank { "消费支出" } },
                                        style = PulseType.label,
                                        fontWeight = FontWeight.SemiBold,
                                        color = if (picked) sem.onAccentContainer else sem.textPrimary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        text = "${bill.dateStr} · ${bill.matchReason}",
                                        style = PulseType.caption,
                                        color = if (picked) sem.onAccentContainer.copy(alpha = 0.85f) else sem.textMuted,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                Spacer(Modifier.width(8.dp))
                                Text(
                                    text = formatMoneyYuan(bill.amountCents),
                                    style = PulseType.tab,
                                    color = if (picked) sem.accent else sem.textPrimary
                                )
                            }
                        }
                    }
                }

                OutlinedTextField(
                    value = amountText,
                    onValueChange = { amountText = it; errorTip = "" },
                    label = { Text("本次实付金额（元，用于校准下次预估）") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    modifier = Modifier.fillMaxWidth()
                )

                OutlinedTextField(
                    value = nextExpireText,
                    onValueChange = { nextExpireText = it; errorTip = "" },
                    label = { Text("续费后新到期日（YYYY-MM-DD）") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                if (selectedCandidate != null) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .background(sem.successBg)
                            .padding(horizontal = 10.dp, vertical = 7.dp)
                    ) {
                        Text(
                            text = "已关联「${selectedCandidate.merchant.ifBlank { "近期账单" }}」(${selectedCandidate.dateStr})，仅校准价格并推进到期日，不会重复记账。",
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
                            text = "同时补记一笔消费账单（若微信/支付宝已自动记账请保持不勾选，避免重复）",
                            style = PulseType.caption,
                            color = sem.textSecondary
                        )
                    }
                }

                if (errorTip.isNotBlank()) {
                    Text(errorTip, style = PulseType.caption, color = sem.dangerText)
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val trimmedDate = nextExpireText.trim()
                    if (!Regex("^\\d{4}-\\d{2}-\\d{2}$").matches(trimmedDate)) {
                        errorTip = "新到期日格式需为 YYYY-MM-DD"
                        return@Button
                    }
                    val parsedCents = amountText.trim().toDoubleOrNull()?.let { (it * 100.0).roundToLong() }
                    if (amountText.trim().isNotEmpty() && (parsedCents == null || parsedCents < 0L)) {
                        errorTip = "请输入有效金额"
                        return@Button
                    }
                    onConfirm(
                        parsedCents,
                        trimmedDate,
                        selectedCandidateId,
                        if (selectedCandidateId != null) false else recordExpense,
                        ""
                    )
                }
            ) {
                Text("确认已续费")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        }
    )
}

@Composable
private fun ModePillButton(
    label: String,
    selected: Boolean,
    activeBg: Color,
    activeFg: Color,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    val sem = LocalLedgerColors.current
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(8.dp))
            .background(if (selected) activeBg else sem.subCardBg)
            .border(
                width = if (selected) 1.2.dp else 0.75.dp,
                color = if (selected) activeFg else sem.border,
                shape = RoundedCornerShape(8.dp)
            )
            .clickable(onClick = onClick)
            .padding(vertical = 7.dp, horizontal = 6.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            fontSize = 11.sp,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
            color = if (selected) activeFg else sem.textMuted,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SubscriptionEditorDialog(
    prefs: Prefs,
    initial: SubscriptionDraft,
    custodyName: String,
    headerBanner: (@Composable () -> Unit)? = null,
    onDismiss: () -> Unit,
    onDelete: (() -> Unit)?,
    onSave: (SubscriptionDraft) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val sem = LocalLedgerColors.current

    var name by remember(initial) { mutableStateOf(initial.name) }
    var amountText by remember(initial) {
        mutableStateOf(
            if (initial.amountCents > 0L) String.format(Locale.US, "%.2f", initial.amountCents / 100.0) else ""
        )
    }
    var priceEstimated by remember(initial) { mutableStateOf(initial.priceEstimated) }
    var priceSource by remember(initial) { mutableStateOf(initial.priceSource) }
    var isFetchingPrice by remember { mutableStateOf(false) }

    var expireDate by remember(initial) { mutableStateOf(initial.expireDate) }
    var billingCycle by remember(initial) { mutableStateOf(initial.billingCycle) }
    var renewMode by remember(initial) { mutableStateOf(initial.renewMode) }
    var planRenew by remember(initial) { mutableStateOf(initial.planRenew) }
    var remindDaysText by remember(initial) { mutableStateOf(initial.remindDaysBefore.toString()) }
    var category by remember(initial) { mutableStateOf(initial.category) }
    var owner by remember(initial) { mutableStateOf(initial.owner) }
    var note by remember(initial) { mutableStateOf(initial.note) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                text = if (initial.editingId != null) "编辑会员提醒" else "确认会员续费信息",
                fontSize = 16.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                softWrap = false
            )
        },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                headerBanner?.invoke()
                if (headerBanner == null && initial.recognizedBy.isNotBlank()) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .background(sem.selectedBg)
                            .padding(horizontal = 10.dp, vertical = 6.dp)
                    ) {
                        Text(
                            text = "识别来源：${initial.recognizedBy}",
                            fontSize = 11.sp,
                            color = sem.accent,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }

                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("会员名称（如 淘宝88VIP / 百度网盘SVIP）", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                OutlinedTextField(
                    value = expireDate,
                    onValueChange = { expireDate = it },
                    label = { Text("到期日期（YYYY-MM-DD）", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    OutlinedTextField(
                        value = amountText,
                        onValueChange = {
                            amountText = it
                            priceEstimated = false
                            priceSource = "手动填写"
                        },
                        label = {
                            Text(
                                if (priceEstimated) "续费金额(预估·续后自动改)" else "续费金额（元，留空自动估）",
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                    OutlinedButton(
                        enabled = !isFetchingPrice && name.isNotBlank(),
                        onClick = {
                            isFetchingPrice = true
                            scope.launch(Dispatchers.IO) {
                                val (cents, src) = BackendClient(prefs).estimateSubscriptionPrice(name.trim(), billingCycle)
                                withContext(Dispatchers.Main) {
                                    isFetchingPrice = false
                                    if (cents > 0L) {
                                        amountText = String.format(Locale.US, "%.2f", cents / 100.0)
                                        priceEstimated = true
                                        priceSource = src
                                    } else {
                                        Toast.makeText(context, "未查到公开参考价，可留空待续费后自动校准", Toast.LENGTH_SHORT).show()
                                    }
                                }
                            }
                        },
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 14.dp)
                    ) {
                        Text(
                            if (isFetchingPrice) "抓取中" else "估价",
                            fontSize = 11.sp,
                            maxLines = 1,
                            softWrap = false
                        )
                    }
                }

                if (priceSource.isNotBlank()) {
                    Text(
                        text = (if (priceEstimated) "预估价说明：" else "价格来源：") + priceSource +
                            (if (priceEstimated) "（下次真实付款记账后会自动改为实付价）" else ""),
                        fontSize = 11.sp,
                        color = if (priceEstimated) sem.warnText else sem.textMuted,
                        lineHeight = 15.sp
                    )
                }

                Text(
                    text = if (initial.renewModeNeedsChoice) "请选择该会员是自动续费还是手动续费：" else "续费方式：",
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = if (initial.renewModeNeedsChoice) sem.warnText else sem.textPrimary
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    ModePillButton(
                        label = "自动续费",
                        selected = renewMode == "auto",
                        activeBg = sem.selectedBg,
                        activeFg = sem.accent,
                        modifier = Modifier.weight(1f),
                        onClick = {
                            renewMode = "auto"
                            planRenew = true
                        }
                    )
                    ModePillButton(
                        label = "手动续费",
                        selected = renewMode == "manual",
                        activeBg = sem.warnBg,
                        activeFg = sem.warnText,
                        modifier = Modifier.weight(1f),
                        onClick = {
                            renewMode = "manual"
                            planRenew = false
                        }
                    )
                }

                if (renewMode == "manual") {
                    Text("手动续费本期/下月需要加入预扣账单吗？", fontSize = 11.sp, color = sem.textSecondary)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        ModePillButton(
                            label = "准备续费(入预扣)",
                            selected = planRenew,
                            activeBg = sem.successBg,
                            activeFg = sem.successText,
                            modifier = Modifier.weight(1f),
                            onClick = { planRenew = true }
                        )
                        ModePillButton(
                            label = "暂不续(不入账)",
                            selected = !planRenew,
                            activeBg = sem.tagBg,
                            activeFg = sem.textSecondary,
                            modifier = Modifier.weight(1f),
                            onClick = { planRenew = false }
                        )
                    }
                } else {
                    Text(
                        "自动续费将默认计入对应月份待扣预付款，并在到期前提醒防忘关。",
                        fontSize = 11.sp,
                        color = sem.textMuted
                    )
                }

                Text("续费周期：", fontSize = 12.sp, color = sem.textMuted)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf("monthly" to "按月", "quarterly" to "按季", "yearly" to "按年", "once" to "单次").forEach { (k, lbl) ->
                        FilterChip(
                            selected = billingCycle == k,
                            onClick = { billingCycle = k },
                            label = { Text(lbl, fontSize = 11.sp, maxLines = 1, softWrap = false) }
                        )
                    }
                }

                OutlinedTextField(
                    value = remindDaysText,
                    onValueChange = { remindDaysText = it },
                    label = { Text("提前提醒天数（默认 5 天）", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                Text("分类：", fontSize = 12.sp, color = sem.textMuted)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf("娱乐", "数码", "购物", "交通", "学习", "餐饮", "居家", "其他").forEach { cat ->
                        FilterChip(
                            selected = category == cat,
                            onClick = { category = cat },
                            label = { Text(cat, fontSize = 11.sp, maxLines = 1, softWrap = false) }
                        )
                    }
                }

                Text("归属账本：", fontSize = 12.sp, color = sem.textMuted)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = owner == "me",
                        onClick = { owner = "me" },
                        label = { Text("我的账单", fontSize = 11.sp, maxLines = 1, softWrap = false) }
                    )
                    FilterChip(
                        selected = owner == "custody",
                        onClick = { owner = "custody" },
                        label = { Text(custodyName.take(8), fontSize = 11.sp, maxLines = 1, softWrap = false) }
                    )
                }

                OutlinedTextField(
                    value = note,
                    onValueChange = { note = it },
                    label = { Text("备注（如：待生效30天卡 / 支付宝免密）", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = {
            Button(onClick = {
                val trimmedName = name.trim()
                val trimmedDate = expireDate.trim()
                if (trimmedName.isBlank()) {
                    Toast.makeText(context, "请填写会员名称", Toast.LENGTH_SHORT).show()
                    return@Button
                }
                if (!Regex("^\\d{4}-\\d{2}-\\d{2}$").matches(trimmedDate)) {
                    Toast.makeText(context, "到期日格式应为 YYYY-MM-DD", Toast.LENGTH_SHORT).show()
                    return@Button
                }
                val cents = amountText.trim().toDoubleOrNull()?.takeIf { it >= 0.0 }?.let { (it * 100.0).roundToLong() } ?: 0L
                val rDays = remindDaysText.trim().toIntOrNull()?.coerceIn(1, 60) ?: 5
                onSave(
                    SubscriptionDraft(
                        editingId = initial.editingId,
                        name = trimmedName,
                        amountCents = cents,
                        priceEstimated = priceEstimated,
                        priceSource = priceSource,
                        billingCycle = billingCycle,
                        expireDate = trimmedDate,
                        renewMode = renewMode,
                        planRenew = if (renewMode == "auto") true else planRenew,
                        remindDaysBefore = rDays,
                        category = category,
                        owner = owner,
                        note = note.trim()
                    )
                )
            }) { Text("保存", maxLines = 1, softWrap = false) }
        },
        dismissButton = {
            Row {
                if (onDelete != null) {
                    TextButton(onClick = onDelete) {
                        Text("删除", color = sem.dangerText, maxLines = 1, softWrap = false)
                    }
                }
                TextButton(onClick = onDismiss) {
                    Text("取消", maxLines = 1, softWrap = false)
                }
            }
        }
    )
}

@Composable
private fun BatchSubscriptionImportDialog(
    prefs: Prefs,
    uris: List<Uri>,
    selectedOwner: String,
    custodyName: String,
    onDismiss: () -> Unit,
    onImported: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val sem = LocalLedgerColors.current
    val client = remember(prefs) { BackendClient(prefs) }

    var isScanning by remember { mutableStateOf(true) }
    var progressText by remember { mutableStateOf("准备批量识别 ${uris.size} 张会员截图...") }
    var drafts by remember { mutableStateOf<List<SubscriptionDraft>>(emptyList()) }
    var selectedIndices by remember { mutableStateOf<Set<Int>>(emptySet()) }
    var editingIndex by remember { mutableStateOf<Int?>(null) }
    var isSaving by remember { mutableStateOf(false) }

    LaunchedEffect(uris) {
        isScanning = true
        val parsedList = mutableListOf<SubscriptionDraft>()
        uris.forEachIndexed { idx, uri ->
            progressText = "正在批量识别第 ${idx + 1} / ${uris.size} 张会员截图..."
            val ocrLines = withTimeoutOrNull(5000L) {
                recognizeScreenshotVisualLines(context, uri)
            }.orEmpty()
            val b64 = withContext(Dispatchers.IO) {
                encodeImageUriToCompressedBase64(context, uri)
            }
            val hybridRes = withContext(Dispatchers.IO) {
                if (b64.isNotBlank() || ocrLines.isNotEmpty()) {
                    runCatching {
                        client.parseSubscriptionScreenshotHybrid(
                            imageBase64 = b64,
                            mimeType = "image/jpeg",
                            ocrLines = ocrLines
                        )
                    }.getOrNull()
                } else {
                    null
                }
            }
            val draft = if (hybridRes != null) {
                val hintIsAuto = hybridRes.renewModeHint == "auto"
                SubscriptionDraft(
                    name = hybridRes.name.ifBlank { "会员订阅 #${idx + 1}" },
                    amountCents = hybridRes.amountCents,
                    priceEstimated = hybridRes.priceEstimated,
                    priceSource = hybridRes.priceSource,
                    billingCycle = hybridRes.billingCycle,
                    expireDate = hybridRes.expireDate.ifBlank { defaultExpireDate() },
                    renewMode = if (hintIsAuto) "auto" else "manual",
                    renewModeNeedsChoice = hybridRes.renewModeHint == "unknown",
                    planRenew = hintIsAuto,
                    remindDaysBefore = 5,
                    category = hybridRes.category,
                    owner = selectedOwner,
                    note = hybridRes.note,
                    recognizedBy = hybridRes.recognizedBy,
                    ocrPreview = ocrLines.take(6).joinToString(" | ").take(180)
                )
            } else {
                val local = SubscriptionOcrParser.parse(ocrLines)
                val hintIsAuto = local.renewModeHint == "auto"
                SubscriptionDraft(
                    name = local.name.ifBlank { "会员订阅 #${idx + 1}" },
                    amountCents = local.amountCents,
                    priceEstimated = local.priceEstimated,
                    priceSource = local.priceSource,
                    billingCycle = local.billingCycle,
                    expireDate = local.expireDate.ifBlank { defaultExpireDate() },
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
            parsedList.add(draft)
            drafts = parsedList.toList()
            selectedIndices = drafts.indices.toSet()
        }
        isScanning = false
        progressText = ""
    }

    val maxDialogHeight = (LocalConfiguration.current.screenHeightDp * 0.86f).dp.coerceAtLeast(400.dp)

    Dialog(
        onDismissRequest = { if (!isScanning && !isSaving) onDismiss() },
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth(0.94f)
                .heightIn(max = maxDialogHeight)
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
                    Column(modifier = Modifier.weight(1f)) {
                        Text("批量识别会员截图", style = PulseType.titleSmall, color = sem.textPrimary)
                        Text(
                            text = "已选 ${uris.size} 张截图，点击任一项可微调后一键批量添加",
                            style = PulseType.caption,
                            color = sem.textMuted
                        )
                    }
                    TextButton(enabled = !isScanning && !isSaving, onClick = onDismiss) {
                        Text("关闭")
                    }
                }

                if (isScanning) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(sem.subCardBg)
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        CircularProgressIndicator(strokeWidth = 2.dp, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(10.dp))
                        Text(progressText, style = PulseType.caption, color = sem.textSecondary)
                    }
                }

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f, fill = false)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    drafts.forEachIndexed { idx, d ->
                        val checked = idx in selectedIndices
                        val cycleText = when (d.billingCycle) {
                            "monthly" -> "月度"
                            "quarterly" -> "季度"
                            "yearly" -> "年度"
                            else -> "一次性"
                        }
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .background(sem.subCardBg)
                                .clickable { editingIndex = idx }
                                .padding(horizontal = 8.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Checkbox(
                                checked = checked,
                                onCheckedChange = {
                                    selectedIndices = if (it) selectedIndices + idx else selectedIndices - idx
                                }
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = d.name.ifBlank { "未命名会员" },
                                    style = PulseType.label,
                                    fontWeight = FontWeight.SemiBold,
                                    color = sem.textPrimary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                val modeStr = if (d.renewMode == "auto") "自动续费" else "手动续费"
                                Text(
                                    text = "$cycleText · $modeStr · ${d.expireDate}到期",
                                    style = PulseType.caption,
                                    color = sem.textMuted,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                if (d.recognizedBy.isNotBlank()) {
                                    Text(
                                        text = "${d.recognizedBy} · 点击条目可修改",
                                        style = PulseType.caption,
                                        color = sem.accent,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                            Spacer(Modifier.width(8.dp))
                            Column(horizontalAlignment = Alignment.End) {
                                Text(
                                    text = formatMoneyYuan(d.amountCents),
                                    style = PulseType.label,
                                    fontWeight = FontWeight.Bold,
                                    color = sem.textPrimary
                                )
                                if (d.priceEstimated) {
                                    Text("预估", style = PulseType.caption, color = sem.warnText)
                                }
                            }
                        }
                    }
                }

                HorizontalDivider(thickness = 0.75.dp, color = sem.divider)
                Button(
                    enabled = !isScanning && !isSaving && selectedIndices.isNotEmpty(),
                    onClick = {
                        val toSubmit = drafts.filterIndexed { i, _ -> i in selectedIndices }
                        if (toSubmit.isEmpty()) return@Button
                        isSaving = true
                        scope.launch(Dispatchers.IO) {
                            var okCount = 0
                            toSubmit.forEach { d ->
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
                                if (ok) okCount++
                            }
                            withContext(Dispatchers.Main) {
                                isSaving = false
                                Toast.makeText(
                                    context,
                                    "已批量添加 $okCount / ${toSubmit.size} 项会员订阅",
                                    Toast.LENGTH_SHORT
                                ).show()
                                if (okCount > 0) {
                                    onImported()
                                }
                            }
                        }
                    },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        if (isSaving) "正在批量写入会员库..." else "批量添加已选（${selectedIndices.size} 项）"
                    )
                }
            }
        }
    }

    editingIndex?.let { idx ->
        val targetDraft = drafts.getOrNull(idx)
        if (targetDraft != null) {
            SubscriptionEditorDialog(
                prefs = prefs,
                initial = targetDraft,
                custodyName = custodyName,
                onDismiss = { editingIndex = null },
                onDelete = null,
                onSave = { updated ->
                    drafts = drafts.mapIndexed { i, item -> if (i == idx) updated else item }
                    selectedIndices = selectedIndices + idx
                    editingIndex = null
                }
            )
        }
    }
}
