package com.autoledger.ui

import android.net.Uri
import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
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
import kotlinx.coroutines.launch
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.autoledger.data.BudgetPlanData
import com.autoledger.data.MonthlyOverviewData
import com.autoledger.data.OverviewParser
import com.autoledger.data.PlannedExpenseItem
import com.autoledger.data.Prefs
import com.autoledger.data.RecurringRuleItem
import com.autoledger.data.ScheduleBundle
import com.autoledger.data.ServerTransactionItem
import com.autoledger.data.UpcomingPrechargeItem
import java.util.Calendar
import kotlin.math.roundToLong

@Composable
fun CalendarAndToolsTab(
    overview: MonthlyOverviewData?,
    selectedYm: String,
    selectedOwner: String,
    recurringRules: List<RecurringRuleItem>,
    budgetPlan: BudgetPlanData?,
    budgetPlanYm: String,
    plannedExpenses: List<PlannedExpenseItem>,
    scheduleBundle: ScheduleBundle = ScheduleBundle(),
    prefs: Prefs? = null,
    onScheduleChanged: () -> Unit = {},
    onOpenWidgetConfig: () -> Unit = {},
    incomingScheduleImportUris: List<Uri> = emptyList(),
    onConsumeIncomingScheduleImportUris: () -> Unit = {},
    requestedSubTab: Int?,
    onConsumeRequestedSubTab: () -> Unit,
    onShiftMonth: (Int) -> Unit,
    onClickTransaction: (ServerTransactionItem) -> Unit,
    onSelectBudgetPlanYm: (String) -> Unit,
    onApplyBudgetSuggestion: () -> Unit,
    onSaveBudgetPlan: (List<Pair<String, Long>>) -> Unit,
    onCreatePlannedExpense: (title: String, amountCents: Long, groupKey: String, targetYm: String, autoRollover: Boolean, note: String) -> Unit,
    onUpdatePlannedExpense: (id: Long, title: String, amountCents: Long, groupKey: String, targetYm: String, autoRollover: Boolean, note: String) -> Unit,
    onSettlePlannedExpense: (id: Long, createTransaction: Boolean) -> Unit,
    onRolloverPlannedExpenseNext: (id: Long) -> Unit,
    onDeletePlannedExpense: (id: Long) -> Unit,
    onSettleReimburse: (Long) -> Unit,
    onSettleReimbursePartial: (txId: Long, settlePeople: Int, settleAmountCents: Long) -> Unit = { _, _, _ -> },
    onSettleReimburseBatch: (List<Long>) -> Unit = {},
    onOpenUnifiedScheduleImport: (() -> Unit)? = null,
    onAddRecurring: (name: String, amountCents: Long, dayOfMonth: Int, category: String, owner: String) -> Unit,
    onToggleRecurring: (Long, Boolean) -> Unit,
    onDeleteRecurring: (Long) -> Unit,
    onTriggerRecurring: (Long) -> Unit,
    onGoToSubscriptions: () -> Unit = {}
) {
    val sem = LocalLedgerColors.current
    val scope = rememberCoroutineScope()
    val subPagerState = rememberPagerState(initialPage = 0, pageCount = { 6 }) // 0=日历, 1=课表, 2=预算, 3=预付, 4=报销, 5=固定
    var selectedDay by remember(selectedYm) {
        mutableStateOf<Int?>(Calendar.getInstance().get(Calendar.DAY_OF_MONTH))
    }
    var showAddRecDialog by remember { mutableStateOf(false) }

    LaunchedEffect(requestedSubTab) {
        val target = requestedSubTab ?: return@LaunchedEffect
        subPagerState.scrollToPage(target.coerceIn(0, 5))
        onConsumeRequestedSubTab()
    }

    val pendingReimb = overview?.pendingReimburseItems.orEmpty()
    val pendingPlannedCnt = remember(plannedExpenses) { plannedExpenses.count { it.status == "pending" } }
    val pendingExamCnt = remember(scheduleBundle.memos) { scheduleBundle.memos.count { !it.isDone } }
    val custodyName = overview?.custodySummary?.name ?: "亲属卡/代管"
    val dueItemsByDay = remember(overview?.upcomingPrecharges, selectedYm) {
        overview?.upcomingPrecharges.orEmpty()
            .filter { it.chargeDate.startsWith(selectedYm) && it.day > 0 }
            .groupBy { it.day }
    }
    val dueDays = remember(dueItemsByDay) { dueItemsByDay.keys }
    val examDays = remember(scheduleBundle.memos, selectedYm) {
        scheduleBundle.memos
            .filter { !it.isDone && it.examDate.startsWith(selectedYm) }
            .mapNotNull { it.examDate.takeLast(2).toIntOrNull() }
            .toSet()
    }

    Column(modifier = Modifier.fillMaxSize()) {
        // 顶部固定 44dp 单层六栏导航（日历 | 课表 | 预算 | 预付 | 报销 | 固定），支持左右滑动切换小页面
        PulseSubTabRow(
            tabs = listOf(
                "日历" to null,
                "课表" to (pendingExamCnt.takeIf { it > 0 }),
                "预算" to null,
                "预付" to (pendingPlannedCnt.takeIf { it > 0 }),
                "报销" to (pendingReimb.size.takeIf { it > 0 }),
                "固定" to null
            ),
            selected = subPagerState.currentPage,
            onSelect = { idx -> scope.launch { subPagerState.animateScrollToPage(idx) } }
        )

        HorizontalPager(
            state = subPagerState,
            beyondViewportPageCount = 1,
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
        ) { activeSubTab ->
            when (activeSubTab) {
                0 -> {
                    val dayTxs = remember(overview?.transactions, selectedDay) {
                        val d = selectedDay ?: return@remember emptyList()
                        overview?.transactions.orEmpty().filter { tx ->
                            val cal = Calendar.getInstance().apply { timeInMillis = tx.occurredAt }
                            cal.get(Calendar.DAY_OF_MONTH) == d
                        }
                    }
                    val dayStat = overview?.byDay?.firstOrNull { it.day == selectedDay }

                    LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 104.dp),
                        verticalArrangement = Arrangement.spacedBy(24.dp)
                    ) {
                        item {
                            PulseGroupedSurface {
                                Column(
                                    modifier = Modifier.padding(16.dp),
                                    verticalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            IconButton(onClick = { onShiftMonth(-1) }, modifier = Modifier.size(30.dp)) {
                                                Icon(LedgerIcons.ChevronLeft, contentDescription = "上月", tint = sem.textSecondary)
                                            }
                                            AnimatedContent(
                                                targetState = selectedYm,
                                                transitionSpec = {
                                                    PulseMotion.directionalSlide(forward = targetState >= initialState, fraction = 0.25f)
                                                },
                                                label = "cal_ym_slide"
                                            ) { ymText ->
                                                Text(
                                                    text = formatYmLabel(ymText),
                                                    style = PulseType.titleSmall,
                                                    color = sem.textPrimary,
                                                    maxLines = 1,
                                                    softWrap = false
                                                )
                                            }
                                            IconButton(onClick = { onShiftMonth(1) }, modifier = Modifier.size(30.dp)) {
                                                Icon(LedgerIcons.ChevronRight, contentDescription = "下月", tint = sem.textSecondary)
                                            }
                                        }
                                        Text(
                                            text = "月净支 ${displayMoneyYuan(overview?.summary?.netExpenseCents ?: 0L)}",
                                            style = PulseType.label,
                                            color = sem.textSecondary,
                                            maxLines = 1,
                                            softWrap = false
                                        )
                                    }
                                    val monthlyBudgetCents = overview?.summary?.monthlyBudgetCents ?: 0L
                                    MonthlyCalendarGrid(
                                        ym = selectedYm,
                                        days = overview?.byDay.orEmpty(),
                                        selectedDay = selectedDay,
                                        onSelectDay = { selectedDay = it },
                                        dueDays = dueDays,
                                        examDays = examDays,
                                        monthlyBudgetCents = monthlyBudgetCents
                                    )
                                }
                            }
                        }

                        item {
                            AnimatedContent(
                                targetState = selectedDay,
                                transitionSpec = {
                                    PulseMotion.directionalSlide(
                                        forward = (targetState ?: 0) >= (initialState ?: 0),
                                        fraction = 0.07f
                                    )
                                },
                                label = "calendar_day_detail"
                            ) { activeDay ->
                                val activeDayTxs = remember(overview?.transactions, activeDay) {
                                    val d = activeDay ?: return@remember emptyList()
                                    overview?.transactions.orEmpty().filter { tx ->
                                        val cal = Calendar.getInstance().apply { timeInMillis = tx.occurredAt }
                                        cal.get(Calendar.DAY_OF_MONTH) == d
                                    }
                                }
                                val activeDayStat = overview?.byDay?.firstOrNull { it.day == activeDay }
                                val activeDayDueItems = remember(dueItemsByDay, activeDay) {
                                    activeDay?.let { dueItemsByDay[it].orEmpty() }.orEmpty()
                                }
                                val monthNumLabel = selectedYm.takeLast(2).toIntOrNull()?.toString() ?: selectedYm
                                Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                                    // 当日有红点（到期/待付款）时，优先在明细上方清晰提示具体需要付款的项目
                                    if (activeDayDueItems.isNotEmpty()) {
                                        val dayDueTotal = activeDayDueItems.sumOf { it.amountCents }
                                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                            Row(
                                                modifier = Modifier.fillMaxWidth(),
                                                horizontalArrangement = Arrangement.SpaceBetween,
                                                verticalAlignment = Alignment.CenterVertically
                                            ) {
                                                Row(
                                                    verticalAlignment = Alignment.CenterVertically,
                                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                                ) {
                                                    SeverityGlyph(LedgerSeverity.Critical, glyphSize = 8.dp)
                                                    Text(
                                                        text = "${monthNumLabel}月${activeDay ?: 1}日 待付款提醒",
                                                        style = PulseType.section,
                                                        color = sem.dangerText,
                                                        maxLines = 1,
                                                        softWrap = false
                                                    )
                                                    PulseStatusPill(
                                                        text = "${activeDayDueItems.size} 项",
                                                        tone = PulsePillTone.Crit
                                                    )
                                                }
                                                PulseAmountText(
                                                    cents = dayDueTotal,
                                                    style = PulseType.label,
                                                    color = sem.dangerText
                                                )
                                            }
                                            PulseGroupedSurface(borderColor = sem.dangerText.copy(alpha = 0.35f)) {
                                                activeDayDueItems.forEachIndexed { idx, dueItem ->
                                                    if (idx > 0) PulseInsetDivider(start = 40.dp)
                                                    CalendarDuePaymentRow(
                                                        item = dueItem,
                                                        onClick = onGoToSubscriptions
                                                    )
                                                }
                                            }
                                        }
                                    }

                                    // 点击日期后，在下方直接呈现当日考试备忘与当日课表课程
                                    val (calYr, calMo, _) = OverviewParser.parseYmInfo(selectedYm)
                                    CalendarDayScheduleBlock(
                                        bundle = scheduleBundle,
                                        year = calYr,
                                        month1to12 = calMo,
                                        day = activeDay ?: 1,
                                        onJumpToTimetable = { scope.launch { subPagerState.animateScrollToPage(1) } }
                                    )

                                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Text(
                                                text = "${monthNumLabel}月${activeDay ?: 1}日 明细",
                                                style = PulseType.section,
                                                color = sem.textMuted
                                            )
                                            val expCents = activeDayStat?.expenseCents ?: 0L
                                            val incCents = activeDayStat?.incomeCents ?: 0L
                                            val monthlyBudgetCents = overview?.summary?.monthlyBudgetCents ?: 0L
                                            val (_, _, daysInMonth) = OverviewParser.parseYmInfo(selectedYm)
                                            val dailyBudgetCents = if (monthlyBudgetCents > 0L) {
                                                (monthlyBudgetCents.toDouble() / daysInMonth.coerceAtLeast(1)).roundToLong().coerceAtLeast(1L)
                                            } else {
                                                0L
                                            }
                                            val isDayOverBudget = dailyBudgetCents > 0L && expCents > dailyBudgetCents
                                            val expText = displayMoneyYuan(expCents)
                                            val incText = displayMoneyYuan(incCents)
                                            val summaryText = buildString {
                                                append("支 $expText")
                                                if (dailyBudgetCents > 0L && expCents > 0L) {
                                                    val pct = (expCents.toDouble() * 100.0 / dailyBudgetCents.toDouble()).roundToLong()
                                                    append(if (isDayOverBudget) " (超日均 ${pct}%)" else " (日均 ${pct}%)")
                                                }
                                                if (incCents > 0L) append(" · 收 $incText")
                                                append(" · ${activeDayTxs.size} 笔")
                                            }
                                            Text(
                                                text = summaryText,
                                                style = PulseType.label,
                                                color = if (isDayOverBudget) sem.dangerText else sem.textSecondary,
                                                maxLines = 1,
                                                softWrap = false,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }
                                        if (activeDayTxs.isEmpty()) {
                                            PulseGroupedSurface {
                                                Box(
                                                    Modifier
                                                        .fillMaxWidth()
                                                        .padding(24.dp),
                                                    contentAlignment = Alignment.Center
                                                ) {
                                                    Text(
                                                        text = if (activeDayDueItems.isNotEmpty()) "当日暂无已入账消费" else "当日无消费记录",
                                                        style = PulseType.meta,
                                                        color = sem.textMuted
                                                    )
                                                }
                                            }
                                        } else {
                                            TransactionGroupCard(
                                                transactions = activeDayTxs,
                                                onClickTransaction = onClickTransaction
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                1 -> if (prefs != null) {
                    TimetableSubTabContent(
                        bundle = scheduleBundle,
                        prefs = prefs,
                        onScheduleChanged = onScheduleChanged,
                        onOpenWidgetConfig = onOpenWidgetConfig,
                        onOpenUnifiedScheduleImport = onOpenUnifiedScheduleImport,
                        incomingImportUris = incomingScheduleImportUris,
                        onConsumeIncomingImportUris = onConsumeIncomingScheduleImportUris
                    )
                }

                2 -> BudgetPlanSection(
                    budgetPlan = budgetPlan,
                    planYm = budgetPlanYm,
                    onSelectPlanYm = onSelectBudgetPlanYm,
                    onApplySuggestion = onApplyBudgetSuggestion,
                    onSavePlan = onSaveBudgetPlan
                )

                3 -> PlannedExpensesSection(
                    items = plannedExpenses,
                    selectedYm = selectedYm,
                    owner = selectedOwner,
                    onCreate = onCreatePlannedExpense,
                    onUpdate = onUpdatePlannedExpense,
                    onSettle = onSettlePlannedExpense,
                    onRolloverNext = onRolloverPlannedExpenseNext,
                    onDelete = onDeletePlannedExpense
                )

                4 -> {
                    val totalPendingCents = pendingReimb.sumOf { it.pendingReimburseRemainingCents() }
                    val settleableTxs = remember(pendingReimb) { pendingReimb.filter { it.serverId != null } }
                    val settleableIds = remember(settleableTxs) { settleableTxs.mapNotNull { it.serverId }.toSet() }
                    var batchReimbMode by remember { mutableStateOf(false) }
                    var selectedReimbIds by remember(pendingReimb) { mutableStateOf<Set<Long>>(emptySet()) }
                    var settlingAaTx by remember { mutableStateOf<ServerTransactionItem?>(null) }
                    LaunchedEffect(settleableIds.size) {
                        if (settleableIds.size < 2) {
                            batchReimbMode = false
                            selectedReimbIds = emptySet()
                        } else {
                            selectedReimbIds = selectedReimbIds.intersect(settleableIds)
                        }
                    }
                    val selectedSumCents = remember(pendingReimb, selectedReimbIds) {
                        pendingReimb.filter { it.serverId != null && it.serverId in selectedReimbIds }.sumOf {
                            it.pendingReimburseRemainingCents()
                        }
                    }
                    LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 104.dp),
                        verticalArrangement = Arrangement.spacedBy(20.dp)
                    ) {
                        item {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.Top
                            ) {
                                Column(
                                    modifier = Modifier.weight(1f),
                                    verticalArrangement = Arrangement.spacedBy(2.dp)
                                ) {
                                    Text("待报销 / AA 应收", style = PulseType.label, color = sem.textMuted)
                                    PulseAmountText(cents = totalPendingCents, style = PulseType.amountLarge)
                                    Text(
                                        text = if (batchReimbMode) {
                                            "勾选多笔后一键批量核销并冲抵本月净支出"
                                        } else {
                                            "共 ${pendingReimb.size} 笔待核销，收款后点击核销自动冲抵本月净支出"
                                        },
                                        style = PulseType.meta,
                                        color = sem.textMuted
                                    )
                                }
                                if (settleableIds.size >= 2) {
                                    Spacer(Modifier.width(10.dp))
                                    val toggleShape = RoundedCornerShape(10.dp)
                                    Box(
                                        modifier = Modifier
                                            .height(32.dp)
                                            .clip(toggleShape)
                                            .background(if (batchReimbMode) sem.cardBg else sem.selectedBg)
                                            .border(
                                                BorderStroke(
                                                    0.75.dp,
                                                    if (batchReimbMode) sem.border else sem.accent.copy(alpha = 0.35f)
                                                ),
                                                toggleShape
                                            )
                                            .clickable {
                                                if (batchReimbMode) {
                                                    batchReimbMode = false
                                                    selectedReimbIds = emptySet()
                                                } else {
                                                    batchReimbMode = true
                                                    selectedReimbIds = settleableIds
                                                }
                                            }
                                            .padding(horizontal = 12.dp),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Text(
                                            text = if (batchReimbMode) "取消多选" else "批量核销",
                                            style = PulseType.tab,
                                            color = if (batchReimbMode) sem.textSecondary else sem.onAccentContainer
                                        )
                                    }
                                }
                            }
                        }

                        if (batchReimbMode && settleableIds.isNotEmpty()) {
                            item {
                                val allSelected = selectedReimbIds.size == settleableIds.size
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(12.dp))
                                        .background(sem.cardBg)
                                        .border(BorderStroke(0.75.dp, sem.border), RoundedCornerShape(12.dp))
                                        .padding(horizontal = 12.dp, vertical = 10.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = if (allSelected) "取消全选" else "全选 (${settleableIds.size})",
                                        style = PulseType.tab,
                                        color = sem.accent,
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(8.dp))
                                            .clickable {
                                                selectedReimbIds = if (allSelected) emptySet() else settleableIds
                                            }
                                            .padding(horizontal = 6.dp, vertical = 4.dp)
                                    )
                                    val canSubmit = selectedReimbIds.isNotEmpty()
                                    Box(
                                        modifier = Modifier
                                            .height(34.dp)
                                            .clip(RoundedCornerShape(10.dp))
                                            .background(if (canSubmit) sem.accent else sem.subCardBg)
                                            .clickable(enabled = canSubmit) {
                                                val ids = selectedReimbIds.toList()
                                                batchReimbMode = false
                                                selectedReimbIds = emptySet()
                                                onSettleReimburseBatch(ids)
                                            }
                                            .padding(horizontal = 14.dp),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Text(
                                            text = if (canSubmit) {
                                                "核销已选 ${selectedReimbIds.size} 笔 · ${displayMoneyYuan(selectedSumCents)}"
                                            } else {
                                                "请选择要核销的账单"
                                            },
                                            style = PulseType.tab,
                                            color = if (canSubmit) sem.onAccent else sem.textMuted,
                                            maxLines = 1,
                                            softWrap = false
                                        )
                                    }
                                }
                            }
                        }

                        if (pendingReimb.isEmpty()) {
                            item {
                                PulseGroupedSurface {
                                    Box(Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) {
                                        Text("当前无待报销或 AA 待收款账单", style = PulseType.meta, color = sem.textMuted)
                                    }
                                }
                            }
                        } else {
                            item {
                                PulseGroupedSurface {
                                    pendingReimb.forEachIndexed { idx, tx ->
                                        if (idx > 0) HorizontalDivider(thickness = 0.75.dp, color = sem.divider)
                                        val recCents = tx.pendingReimburseRemainingCents()
                                        val sid = tx.serverId
                                        val isChecked = sid != null && sid in selectedReimbIds
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .clickable {
                                                    if (batchReimbMode && sid != null) {
                                                        selectedReimbIds = if (isChecked) selectedReimbIds - sid else selectedReimbIds + sid
                                                    } else {
                                                        onClickTransaction(tx)
                                                    }
                                                }
                                                .padding(horizontal = 16.dp, vertical = 14.dp),
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            if (batchReimbMode && sid != null) {
                                                Checkbox(
                                                    checked = isChecked,
                                                    onCheckedChange = { checked ->
                                                        selectedReimbIds = if (checked) selectedReimbIds + sid else selectedReimbIds - sid
                                                    }
                                                )
                                                Spacer(Modifier.width(4.dp))
                                            }
                                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                                Text(
                                                    text = tx.purpose.ifBlank { tx.merchant.ifBlank { tx.category } },
                                                    style = PulseType.rowTitle,
                                                    color = sem.textPrimary,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                                val origAmtText = if (LocalPrivacyHideAmounts.current) MASKED_MONEY_YUAN else "¥${tx.formattedAmount()}"
                                                Text(
                                                    text = "原付 $origAmtText · ${fmtShortDate(tx.occurredAt)}",
                                                    style = PulseType.meta,
                                                    color = sem.textMuted,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                                if (tx.aaOwedPeople > 0) {
                                                    val modeLbl = if (tx.aaIncludeSelf) "${tx.aaTotalPeople}人AA" else "${tx.aaTotalPeople}人代垫"
                                                    val perStr = if (LocalPrivacyHideAmounts.current) MASKED_MONEY_YUAN else "¥${formatYuanInput(tx.aaPerPersonCents)}"
                                                    Text(
                                                        text = "$modeLbl · 已收 ${tx.aaSettledPeople}/${tx.aaOwedPeople} 人 · 每人 $perStr",
                                                        style = PulseType.caption,
                                                        color = sem.accent,
                                                        maxLines = 1,
                                                        overflow = TextOverflow.Ellipsis
                                                    )
                                                }
                                                if (tx.reimburseNote.isNotBlank()) {
                                                    Text(
                                                        text = tx.reimburseNote,
                                                        style = PulseType.label,
                                                        color = sem.textSecondary,
                                                        maxLines = 1,
                                                        overflow = TextOverflow.Ellipsis
                                                    )
                                                }
                                            }
                                            Spacer(Modifier.width(10.dp))
                                            Column(
                                                horizontalAlignment = Alignment.End,
                                                verticalArrangement = Arrangement.spacedBy(6.dp)
                                            ) {
                                                PulseAmountText(cents = recCents, style = PulseType.rowAmount)
                                                if (!batchReimbMode && sid != null) {
                                                    Box(
                                                        modifier = Modifier
                                                            .height(32.dp)
                                                            .clip(RoundedCornerShape(10.dp))
                                                            .background(sem.selectedBg)
                                                            .clickable {
                                                                if (tx.aaRemainingPeople > 1) {
                                                                    settlingAaTx = tx
                                                                } else {
                                                                    onSettleReimburse(sid)
                                                                }
                                                            }
                                                            .padding(horizontal = 12.dp),
                                                        contentAlignment = Alignment.Center
                                                    ) {
                                                        Text(
                                                            text = if (tx.aaRemainingPeople > 1) "核销人数" else "标记已收",
                                                            style = PulseType.tab,
                                                            color = sem.onAccentContainer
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
                    settlingAaTx?.let { targetTx ->
                        val targetSid = targetTx.serverId
                        if (targetSid != null) {
                            AaPartialSettleDialog(
                                tx = targetTx,
                                onDismiss = { settlingAaTx = null },
                                onSettlePeople = { people, cents ->
                                    settlingAaTx = null
                                    onSettleReimbursePartial(targetSid, people, cents)
                                },
                                onSettleAll = {
                                    settlingAaTx = null
                                    onSettleReimburse(targetSid)
                                }
                            )
                        }
                    }
                }

                else -> {
                    val monthlyFixedTotal = recurringRules.filter { it.enabled && it.direction == "expense" }.sumOf { it.amountCents }
                    LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 104.dp),
                        verticalArrangement = Arrangement.spacedBy(24.dp)
                    ) {
                        item {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column {
                                    Text("每月固定周期账单", style = PulseType.label, color = sem.textMuted)
                                    Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                        PulseAmountText(cents = monthlyFixedTotal, style = PulseType.amountLarge)
                                        Text("/ 月", style = PulseType.meta, color = sem.textMuted, modifier = Modifier.padding(bottom = 3.dp))
                                    }
                                }
                                Box(
                                    modifier = Modifier
                                        .height(32.dp)
                                        .clip(RoundedCornerShape(10.dp))
                                        .background(sem.selectedBg)
                                        .clickable { showAddRecDialog = true }
                                        .padding(horizontal = 12.dp),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text("+ 新增规则", style = PulseType.tab, color = sem.onAccentContainer)
                                }
                            }
                        }

                        if (recurringRules.isEmpty()) {
                            item {
                                PulseGroupedSurface {
                                    Box(Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) {
                                        Text("暂无固定账单规则", style = PulseType.meta, color = sem.textMuted)
                                    }
                                }
                            }
                        } else {
                            item {
                                PulseGroupedSurface {
                                    recurringRules.forEachIndexed { idx, rule ->
                                        if (idx > 0) HorizontalDivider(thickness = 0.75.dp, color = sem.divider)
                                        Column(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(horizontal = 16.dp, vertical = 14.dp),
                                            verticalArrangement = Arrangement.spacedBy(10.dp)
                                        ) {
                                            Row(
                                                modifier = Modifier.fillMaxWidth(),
                                                verticalAlignment = Alignment.CenterVertically
                                            ) {
                                                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                                    Text(
                                                        text = rule.name,
                                                        style = PulseType.rowTitle,
                                                        color = sem.textPrimary,
                                                        maxLines = 1,
                                                        overflow = TextOverflow.Ellipsis
                                                    )
                                                    Text(
                                                        text = "每月 ${rule.dayOfMonth} 日 · ${rule.category} · ${if (rule.owner == "custody") custodyName.take(6) else "我的"}",
                                                        style = PulseType.meta,
                                                        color = sem.textMuted,
                                                        maxLines = 1,
                                                        overflow = TextOverflow.Ellipsis
                                                    )
                                                }
                                                Switch(
                                                    checked = rule.enabled,
                                                    onCheckedChange = { onToggleRecurring(rule.id, it) }
                                                )
                                            }
                                            Row(
                                                modifier = Modifier.fillMaxWidth(),
                                                horizontalArrangement = Arrangement.SpaceBetween,
                                                verticalAlignment = Alignment.CenterVertically
                                            ) {
                                                PulseAmountText(cents = rule.amountCents, style = PulseType.metric)
                                                Row(
                                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                                    verticalAlignment = Alignment.CenterVertically
                                                ) {
                                                    OutlinedButton(
                                                        onClick = { onTriggerRecurring(rule.id) },
                                                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp),
                                                        shape = RoundedCornerShape(10.dp),
                                                        modifier = Modifier.height(32.dp)
                                                    ) {
                                                        Text("立即记一笔", style = PulseType.tab, maxLines = 1, softWrap = false)
                                                    }
                                                    TextButton(
                                                        onClick = { onDeleteRecurring(rule.id) },
                                                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                                                        modifier = Modifier.height(32.dp)
                                                    ) {
                                                        Text("删除", style = PulseType.tab, color = sem.dangerText)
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
        }
    }

    if (showAddRecDialog) {
        AddRecurringRuleDialog(
            custodyName = custodyName,
            onDismiss = { showAddRecDialog = false },
            onSubmit = { name, cents, day, cat, owner ->
                onAddRecurring(name, cents, day, cat, owner)
                showAddRecDialog = false
            }
        )
    }
}

@Composable
private fun CalendarDuePaymentRow(
    item: UpcomingPrechargeItem,
    onClick: () -> Unit
) {
    val sem = LocalLedgerColors.current
    val isCredit = item.renewMode == "credit_bill" || item.billingCycle == "credit_bill"
    val isFriendLoan = item.renewMode == "friend_loan" || item.billingCycle == "friend_loan"
    val isPhone = item.renewMode == "phone_recharge" || item.billingCycle == "phone_recharge"

    val kind = when {
        isCredit || isFriendLoan -> LedgerKind.Owed
        isPhone -> LedgerKind.Prepaid
        else -> LedgerKind.Recurring
    }
    val typeLabel = when {
        isCredit -> "白条/信用还款"
        isFriendLoan -> "朋友借账归还"
        isPhone -> "话费充值"
        item.renewMode == "auto" -> "会员自动续费"
        else -> "会员到期续费"
    }
    val dayDesc = when {
        item.daysLeft < 0 -> "已逾期 ${-item.daysLeft} 天"
        item.daysLeft == 0 -> "今天待付"
        else -> "${item.daysLeft} 天后"
    }
    val subLine = buildString {
        append(typeLabel)
        append(" · ")
        append(dayDesc)
        val safeNote = maskMoneyInText(item.note.trim())
        if (safeNote.isNotBlank()) {
            append(" · ")
            append(safeNote)
        }
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        KindGlyph(kind = kind, color = sem.dangerText, glyphSize = 12.dp)
        Spacer(Modifier.width(12.dp))
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Text(
                text = item.name,
                style = PulseType.rowTitle,
                color = sem.textPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = subLine,
                style = PulseType.meta,
                color = sem.textMuted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        Spacer(Modifier.width(10.dp))
        Column(horizontalAlignment = Alignment.End) {
            PulseAmountText(
                cents = item.amountCents,
                style = PulseType.rowAmount,
                color = sem.dangerText
            )
            Text(
                text = "去处理 >",
                style = PulseType.caption,
                color = sem.accent,
                maxLines = 1,
                softWrap = false
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AddRecurringRuleDialog(
    custodyName: String,
    onDismiss: () -> Unit,
    onSubmit: (name: String, amountCents: Long, dayOfMonth: Int, category: String, owner: String) -> Unit
) {
    var name by remember { mutableStateOf("") }
    var amountText by remember { mutableStateOf("") }
    var dayText by remember { mutableStateOf("1") }
    var category by remember { mutableStateOf("居家") }
    var owner by remember { mutableStateOf("me") }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("新增每月固定账单", style = PulseType.titleSmall) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("名称（如：房租、宽带）") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = amountText,
                        onValueChange = { amountText = it },
                        label = { Text("金额(元)") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        singleLine = true,
                        modifier = Modifier.weight(1.2f)
                    )
                    OutlinedTextField(
                        value = dayText,
                        onValueChange = { dayText = it },
                        label = { Text("每月几号") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(selected = owner == "me", onClick = { owner = "me" }, label = { Text("我的账单", fontSize = 12.sp, maxLines = 1) })
                    FilterChip(selected = owner == "custody", onClick = { owner = "custody" }, label = { Text(custodyName.take(6), fontSize = 12.sp, maxLines = 1) })
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf("居家", "数码", "娱乐", "交通", "餐饮", "日用", "其他").forEach { cat ->
                        FilterChip(selected = category == cat, onClick = { category = cat }, label = { Text(cat, fontSize = 11.sp, maxLines = 1) })
                    }
                }
            }
        },
        confirmButton = {
            Button(onClick = {
                val yuan = amountText.trim().toDoubleOrNull() ?: return@Button
                val day = dayText.trim().toIntOrNull()?.coerceIn(1, 31) ?: 1
                if (name.isBlank() || yuan <= 0.0) return@Button
                onSubmit(name.trim(), (yuan * 100.0).roundToLong(), day, category, owner)
            }) { Text("保存") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } }
    )
}
