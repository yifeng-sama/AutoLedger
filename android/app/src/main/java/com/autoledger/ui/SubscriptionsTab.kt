package com.autoledger.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.Base64
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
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
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.autoledger.data.BackendClient
import com.autoledger.data.CreditBillItem
import com.autoledger.data.FriendLoanItem
import com.autoledger.data.MonthlyCommitmentSummary
import com.autoledger.data.PhonePlanItem
import com.autoledger.data.PlannedExpenseItem
import com.autoledger.data.Prefs
import com.autoledger.data.RecurringRuleItem
import com.autoledger.data.SubscriptionItem
import com.autoledger.parser.SubscriptionOcrParser
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.chinese.ChineseTextRecognizerOptions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.ByteArrayOutputStream
import java.util.Calendar
import java.util.Locale
import kotlin.coroutines.resume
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

private fun defaultExpireDate(): String {
    val cal = Calendar.getInstance().apply { add(Calendar.DAY_OF_MONTH, 30) }
    return String.format(
        Locale.US,
        "%04d-%02d-%02d",
        cal.get(Calendar.YEAR),
        cal.get(Calendar.MONTH) + 1,
        cal.get(Calendar.DAY_OF_MONTH)
    )
}

@Composable
fun SubscriptionsTab(
    prefs: Prefs,
    selectedOwner: String,
    commitmentYm: String,
    commitmentSummary: MonthlyCommitmentSummary?,
    isLoadingCommitment: Boolean,
    subscriptions: List<SubscriptionItem>,
    phonePlans: List<PhonePlanItem>,
    creditBills: List<CreditBillItem>,
    friendLoans: List<FriendLoanItem>,
    recurringRules: List<RecurringRuleItem>,
    plannedExpenses: List<PlannedExpenseItem>,
    custodyName: String,
    incomingSharedImageUri: Uri?,
    onConsumeSharedImage: () -> Unit,
    scanImageTrigger: Int = 0,
    addSubTrigger: Int = 0,
    onShiftCommitmentMonth: (Int) -> Unit,
    onResetCommitmentMonth: () -> Unit,
    onOpenCalendarSubTab: (Int) -> Unit,
    onCreateSubscription: (SubscriptionDraft) -> Unit,
    onUpdateSubscription: (Long, SubscriptionDraft) -> Unit,
    onSwitchRenewMode: (Long, String, Boolean) -> Unit,
    onTogglePlanRenew: (Long, Boolean) -> Unit,
    onDeleteSubscription: (Long) -> Unit,
    onCreatePhonePlan: (PhonePlanDraft) -> Unit,
    onUpdatePhonePlan: (Long, PhonePlanDraft) -> Unit,
    onRechargePhonePlan: (Long, Long, Boolean) -> Unit,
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
    var loadingMessage by remember { mutableStateOf<String?>(null) }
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
        loadingMessage = "正在用 DeepSeek Flash 识图并核对预估价格..."
        scope.launch {
            try {
                val ocrLines = withTimeoutOrNull(4500L) { runLocalOcrSuspend(context, uri) }.orEmpty()
                val base64Jpeg = withContext(Dispatchers.IO) { encodeUriToCompressedBase64(context, uri) }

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

                loadingMessage = null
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
            } catch (e: Exception) {
                loadingMessage = null
                Toast.makeText(context, "截图识别失败：${e.message}", Toast.LENGTH_SHORT).show()
                draftDialog = SubscriptionDraft()
            }
        }
    }

    LaunchedEffect(incomingSharedImageUri) {
        if (incomingSharedImageUri != null) {
            val uri = incomingSharedImageUri
            onConsumeSharedImage()
            scanImageUri(uri)
        }
    }

    val photoPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        if (uri != null) scanImageUri(uri)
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

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 36.dp),
        verticalArrangement = Arrangement.spacedBy(24.dp)
    ) {
        // 1. 筛选胶囊行（全圆角 32dp，支持横向轻滑避免小屏换行，选中反色 inverseBg / onInverse）
        item(key = "filter_pills") {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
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
                    Box(
                        modifier = Modifier
                            .height(32.dp)
                            .clip(CircleShape)
                            .background(if (active) sem.inverseBg else sem.cardBg)
                            .border(
                                width = if (active) 0.dp else 0.75.dp,
                                color = if (active) Color.Transparent else sem.border,
                                shape = CircleShape
                            )
                            .clickable { filterMode = idx }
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
                                color = if (active) sem.onInverse else sem.textPrimary,
                                maxLines = 1,
                                softWrap = false
                            )
                            if (cnt != null) {
                                Text(
                                    text = "$cnt",
                                    style = PulseType.caption,
                                    color = if (active) sem.onInverse.copy(alpha = 0.75f) else sem.textMuted,
                                    maxLines = 1,
                                    softWrap = false
                                )
                            }
                        }
                    }
                }
            }
        }

        // 1.5 「全部」大类顶部：本月/下月全量应付汇总块（右上角切月，块内原地展开各项待付明细）
        if (filterMode == 0) {
            item(key = "monthly_commitment_summary") {
                MonthlyCommitmentSummaryCard(
                    ym = commitmentYm,
                    summary = activeCommitmentSummary,
                    isLoading = isLoadingCommitment,
                    onShiftMonth = onShiftCommitmentMonth,
                    onResetCurrentMonth = onResetCommitmentMonth,
                    onClickItem = { item ->
                        when (item.actionTarget) {
                            "credit_bill" -> {
                                val target = creditBills.firstOrNull { it.id == item.refId }
                                if (target != null) {
                                    payingCreditBill = target to commitmentYm
                                } else {
                                    filterMode = 1
                                }
                            }
                            "friend_loan" -> {
                                val target = friendLoans.firstOrNull { it.id == item.refId }
                                if (target != null && !target.isPaid) {
                                    repayingFriendLoan = target
                                } else {
                                    filterMode = 2
                                }
                            }
                            "phone_plan" -> {
                                val target = phonePlans.firstOrNull { it.id == item.refId }
                                if (target != null) {
                                    rechargingPhonePlan = target
                                } else {
                                    filterMode = 3
                                }
                            }
                            "subscription" -> {
                                val target = subscriptions.firstOrNull { it.id == item.refId }
                                if (target != null) {
                                    draftDialog = SubscriptionDraft(
                                        editingId = target.id,
                                        name = target.name,
                                        amountCents = target.amountCents,
                                        priceEstimated = target.priceEstimated,
                                        priceSource = target.priceSource,
                                        billingCycle = target.billingCycle,
                                        expireDate = target.expireDate,
                                        renewMode = target.renewMode,
                                        renewModeNeedsChoice = false,
                                        planRenew = target.planRenew,
                                        remindDaysBefore = target.remindDaysBefore,
                                        category = target.category,
                                        owner = target.owner,
                                        note = target.note
                                    )
                                } else {
                                    filterMode = 4
                                }
                            }
                            "recurring" -> onOpenCalendarSubTab(4)
                            "planned" -> onOpenCalendarSubTab(2)
                        }
                    }
                )
            }
        }

        // 2. 地面三栏概览（无外框，全部墨色数值 + 形状图腾，绝不误用主题色）
        item(key = "top_kpi_summary") {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 2.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.Top
                ) {
                    Column(
                        modifier = Modifier.clickable {
                            filterMode = when {
                                filterMode == 1 || filterMode == 2 -> 0
                                totalCreditOutstanding <= 0L && totalFriendLoanOutstanding > 0L -> 2
                                else -> 1
                            }
                        },
                        verticalArrangement = Arrangement.spacedBy(3.dp)
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                            KindGlyph(LedgerKind.Owed, color = sem.textSecondary, glyphSize = 10.dp)
                            Text(
                                text = if (totalFriendLoanOutstanding > 0L) "账单待还" else "信用待还",
                                style = PulseType.label,
                                color = sem.textMuted,
                                maxLines = 1
                            )
                        }
                        PulseAmountText(
                            cents = totalCreditOutstanding + totalFriendLoanOutstanding,
                            style = PulseType.title,
                            color = sem.textPrimary
                        )
                        if (totalFriendLoanOutstanding > 0L) {
                            Text(
                                text = "含借账 ${formatMoneyYuan(totalFriendLoanOutstanding, whole = true)}",
                                style = PulseType.caption,
                                color = sem.textMuted,
                                maxLines = 1
                            )
                        }
                    }
                    Column(
                        modifier = Modifier.clickable { filterMode = if (filterMode == 3) 0 else 3 },
                        verticalArrangement = Arrangement.spacedBy(3.dp)
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                            KindGlyph(LedgerKind.Prepaid, color = sem.textSecondary, glyphSize = 10.dp)
                            Text("话费余额", style = PulseType.label, color = sem.textMuted, maxLines = 1)
                        }
                        PulseAmountText(cents = totalPhoneBalance, style = PulseType.title, color = sem.textPrimary)
                    }
                    Column(
                        horizontalAlignment = Alignment.End,
                        modifier = Modifier.clickable { filterMode = if (filterMode == 4) 0 else 4 },
                        verticalArrangement = Arrangement.spacedBy(3.dp)
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                            KindGlyph(LedgerKind.Recurring, color = sem.textSecondary, glyphSize = 10.dp)
                            Text("会员月均", style = PulseType.label, color = sem.textMuted, maxLines = 1)
                        }
                        PulseAmountText(cents = estMonthlyCents, style = PulseType.title, color = sem.textPrimary)
                    }
                }

                if (loadingMessage != null) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(sem.selectedBg)
                            .padding(horizontal = 14.dp, vertical = 9.dp)
                    ) {
                        Text(
                            text = loadingMessage!!,
                            style = PulseType.label,
                            color = sem.onAccentContainer
                        )
                    }
                }
            }
        }

        // 3. 近 7 天需关注（无叠层预警底色/无左侧红轨：白底 GroupedSurface + 紧急度图腾 + 仅剩余天数着色）
        val totalWarnCount = dueSoonCredits.size + dueSoonFriendLoans.size + dueSoonPhones.size + dueSoonList.size
        if (filterMode == 0 && totalWarnCount > 0) {
            item(key = "warn_banner") {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    PulseSectionHeader(title = "近期需关注", count = totalWarnCount)
                    PulseGroupedSurface {
                        var rowIndex = 0
                        dueSoonCredits.forEach { c ->
                            if (rowIndex++ > 0) PulseInsetDivider(start = 40.dp)
                            val lvl = if (c.isOverdue || c.daysUntilRepay <= 3) LedgerSeverity.Critical else LedgerSeverity.Watch
                            val rightTxt = when {
                                c.isOverdue -> "逾期 ${-c.daysUntilRepay} 天"
                                c.daysUntilRepay == 0 -> "今日还款"
                                else -> "${c.daysUntilRepay} 天"
                            }
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { payingCreditBill = c to c.nextBillYm }
                                    .padding(horizontal = 16.dp, vertical = 11.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                SeverityGlyph(lvl, glyphSize = 10.dp)
                                Spacer(Modifier.width(12.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(c.name, style = PulseType.rowTitle, color = sem.textPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Text("下期应还 ${formatMoneyYuan(c.nextBillAmountCents)} · ${c.nextRepayDate.takeLast(5)}", style = PulseType.meta, color = sem.textMuted, maxLines = 1)
                                }
                                Text(rightTxt, style = PulseType.tab, color = if (lvl == LedgerSeverity.Critical) sem.dangerText else sem.warnText)
                            }
                        }
                        dueSoonFriendLoans.forEach { loan ->
                            if (rowIndex++ > 0) PulseInsetDivider(start = 40.dp)
                            val lvl = if (loan.isOverdue || loan.daysUntilDue <= 3) LedgerSeverity.Critical else LedgerSeverity.Watch
                            val rightTxt = when {
                                loan.isOverdue -> "逾期 ${-loan.daysUntilDue} 天"
                                loan.daysUntilDue == 0 -> "今日归还"
                                else -> "${loan.daysUntilDue} 天"
                            }
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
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
                                        text = "朋友借账 ${formatMoneyYuan(loan.amountCents)} · ${loan.dueDate.takeLast(5).ifBlank { loan.dueYm }}",
                                        style = PulseType.meta,
                                        color = sem.textMuted,
                                        maxLines = 1
                                    )
                                }
                                Text(rightTxt, style = PulseType.tab, color = if (lvl == LedgerSeverity.Critical) sem.dangerText else sem.warnText)
                            }
                        }
                        dueSoonPhones.forEach { p ->
                            if (rowIndex++ > 0) PulseInsetDivider(start = 40.dp)
                            val lvl = if (p.isOverdue || p.balanceAfterNextBillCents < 0L || p.daysUntilRecharge <= 3) LedgerSeverity.Critical else LedgerSeverity.Watch
                            val rightTxt = when {
                                p.isOverdue -> "已欠费"
                                p.daysUntilRecharge <= 0 -> "需充值"
                                else -> "${p.daysUntilRecharge} 天"
                            }
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { rechargingPhonePlan = p }
                                    .padding(horizontal = 16.dp, vertical = 11.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                SeverityGlyph(lvl, glyphSize = 10.dp)
                                Spacer(Modifier.width(12.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(p.name, style = PulseType.rowTitle, color = sem.textPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Text("余额 ${formatMoneyYuan(p.balanceCents)} · 预计充 ${formatMoneyYuan(p.rechargeAmountCents, whole = true)}", style = PulseType.meta, color = sem.textMuted, maxLines = 1)
                                }
                                Text(rightTxt, style = PulseType.tab, color = if (lvl == LedgerSeverity.Critical) sem.dangerText else sem.warnText)
                            }
                        }
                        dueSoonList.forEach { item ->
                            if (rowIndex++ > 0) PulseInsetDivider(start = 40.dp)
                            val lvl = if (item.daysLeft <= 3) LedgerSeverity.Critical else LedgerSeverity.Watch
                            val rightTxt = if (item.daysLeft <= 0) "今天到期" else "${item.daysLeft} 天"
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { filterMode = 4; expandedSubId = item.id }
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
                }
            }
        }

        // 4. 白条与信用账单区块
        if (filterMode == 0 || filterMode == 1) {
            item(key = "credit_section") {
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
        }

        // 4.5 朋友借账区块（单期待还，卡片内直接切换「未还 / 已还」）
        if (filterMode == 0 || filterMode == 2) {
            item(key = "friend_loan_section") {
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
        }

        // 5. 电话费与套餐区块
        if (filterMode == 0 || filterMode == 3) {
            item(key = "phone_section") {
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
        }

        // 6. 会员订阅（按剩余天数严格排序 + 40dp 剩余天数左列 + 68dp 内缩分割线）
        if (filterMode == 0 || filterMode == 4) {
            item(key = "subs_section") {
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

    // 会员新增 / 编辑确认弹窗
    draftDialog?.let { initial ->
        SubscriptionEditorDialog(
            prefs = prefs,
            initial = initial,
            custodyName = custodyName,
            onDismiss = { draftDialog = null },
            onDelete = initial.editingId?.let { id ->
                {
                    draftDialog = null
                    onDeleteSubscription(id)
                }
            },
            onSave = { finalDraft ->
                draftDialog = null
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
            plan = targetPlan,
            onDismiss = { rechargingPhonePlan = null },
            onConfirm = { amountCents, recordExpense ->
                rechargingPhonePlan = null
                onRechargePhonePlan(targetPlan.id, amountCents, recordExpense)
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

@Composable
private fun SubscriptionCompactRow(
    sub: SubscriptionItem,
    expanded: Boolean,
    onToggleExpand: () -> Unit,
    onClickEdit: () -> Unit,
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

        // 仅在「手动续费 + 3 天内临期（或 isDueSoon）」时展示单层 warnBg 决策条
        if (!isAuto && sub.isDueSoon) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 68.dp, end = 16.dp, bottom = 12.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(sem.warnBg)
                    .padding(horizontal = 12.dp, vertical = 9.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "即将到期，本期续费吗？",
                    style = PulseType.label,
                    color = sem.warnText,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                Spacer(Modifier.width(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Box(
                        modifier = Modifier
                            .height(28.dp)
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
                            .height(28.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .border(0.75.dp, sem.warnText.copy(alpha = 0.35f), RoundedCornerShape(8.dp))
                            .clickable { if (sub.planRenew) onTogglePlanRenew(false) }
                            .padding(horizontal = 10.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = if (!sub.planRenew) "已不续" else "本期不续",
                            style = PulseType.caption,
                            color = sem.warnText
                        )
                    }
                }
            }
        }

        // 点击展开的操作行（内缩 68dp 对齐正文）
        if (expanded) {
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
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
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
                    Spacer(Modifier.weight(1f))
                    Text(
                        text = "编辑详情",
                        style = PulseType.tab,
                        color = sem.accent,
                        modifier = Modifier.clickable(onClick = onClickEdit)
                    )
                }
            }
        }
    }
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
    onDismiss: () -> Unit,
    onDelete: (() -> Unit)?,
    onSave: (SubscriptionDraft) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val sem = LocalLedgerColors.current

    var name by remember { mutableStateOf(initial.name) }
    var amountText by remember {
        mutableStateOf(
            if (initial.amountCents > 0L) String.format(Locale.US, "%.2f", initial.amountCents / 100.0) else ""
        )
    }
    var priceEstimated by remember { mutableStateOf(initial.priceEstimated) }
    var priceSource by remember { mutableStateOf(initial.priceSource) }
    var isFetchingPrice by remember { mutableStateOf(false) }

    var expireDate by remember { mutableStateOf(initial.expireDate) }
    var billingCycle by remember { mutableStateOf(initial.billingCycle) }
    var renewMode by remember { mutableStateOf(initial.renewMode) }
    var planRenew by remember { mutableStateOf(initial.planRenew) }
    var remindDaysText by remember { mutableStateOf(initial.remindDaysBefore.toString()) }
    var category by remember { mutableStateOf(initial.category) }
    var owner by remember { mutableStateOf(initial.owner) }
    var note by remember { mutableStateOf(initial.note) }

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
                if (initial.recognizedBy.isNotBlank()) {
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

private suspend fun runLocalOcrSuspend(context: Context, uri: Uri): List<String> =
    suspendCancellableCoroutine { cont ->
        try {
            val image = InputImage.fromFilePath(context, uri)
            val recognizer = TextRecognition.getClient(ChineseTextRecognizerOptions.Builder().build())
            recognizer.process(image)
                .addOnSuccessListener { visionText ->
                    val lines = visionText.textBlocks.flatMap { b -> b.lines.map { it.text } }
                    if (cont.isActive) cont.resume(lines)
                }
                .addOnFailureListener {
                    if (cont.isActive) cont.resume(emptyList())
                }
        } catch (_: Exception) {
            if (cont.isActive) cont.resume(emptyList())
        }
    }

private fun encodeUriToCompressedBase64(context: Context, uri: Uri): String {
    return try {
        val resolver = context.contentResolver
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        val maxSide = maxOf(bounds.outWidth, bounds.outHeight).coerceAtLeast(1)
        var sample = 1
        while (maxSide / (sample * 2) >= 1280) {
            sample *= 2
        }
        val opts = BitmapFactory.Options().apply { inSampleSize = sample }
        val bmp = resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) }
            ?: return ""
        val baos = ByteArrayOutputStream()
        bmp.compress(Bitmap.CompressFormat.JPEG, 82, baos)
        bmp.recycle()
        Base64.encodeToString(baos.toByteArray(), Base64.NO_WRAP)
    } catch (_: Exception) {
        ""
    }
}
