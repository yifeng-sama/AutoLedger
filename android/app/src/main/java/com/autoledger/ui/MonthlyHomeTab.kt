package com.autoledger.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.rememberSwipeToDismissBoxState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.autoledger.data.MonthlyOverviewData
import com.autoledger.data.MultiMonthTrendData
import com.autoledger.data.OverviewParser
import com.autoledger.data.PickupCodeItem
import com.autoledger.data.PlannedExpenseItem
import com.autoledger.data.ServerTransactionItem
import com.autoledger.data.SyncState
import com.autoledger.data.UpcomingPrechargeItem
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

private data class DayTxGroup(
    val dayKey: String,
    val headerLabel: String,
    val expenseCents: Long,
    val incomeCents: Long,
    val items: List<ServerTransactionItem>
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MonthlyHomeTab(
    overview: MonthlyOverviewData?,
    pickupCodes: List<PickupCodeItem>,
    selectedYm: String,
    selectedOwner: String,
    isLoading: Boolean,
    errorHint: String?,
    onRefresh: () -> Unit = {},
    onToggleHideAmounts: () -> Unit = {},
    onShiftMonth: (Int) -> Unit,
    onSwitchOwner: (String) -> Unit,
    onOpenBudgetDialog: () -> Unit,
    onOpenMyBalanceDialog: () -> Unit = {},
    onOpenBudgetPlanner: () -> Unit,
    onOpenPlannedExpenses: () -> Unit,
    onQuickDepositCustody: () -> Unit,
    onGoToSubscriptions: () -> Unit,
    onClickTransaction: (ServerTransactionItem) -> Unit,
    onConfirmPendingTx: (ServerTransactionItem) -> Unit = {},
    onDismissPendingTx: (ServerTransactionItem) -> Unit = {},
    onConfirmAllPending: () -> Unit = {},
    onOpenGlobalSearch: () -> Unit = {},
    multiMonthTrend: MultiMonthTrendData? = null,
    multiMonthMonths: Int = 6,
    isLoadingMultiMonth: Boolean = false,
    onChangeMultiMonthWindow: (Int) -> Unit = {},
    onJumpToYm: (String) -> Unit = {},
    onTogglePickupPicked: (PickupCodeItem, Boolean) -> Unit,
    onAddPickupCode: () -> Unit,
    onClickPickupDetail: (PickupCodeItem) -> Unit,
    onClearPickedCodes: () -> Unit
) {
    val sem = LocalLedgerColors.current
    var homeView by remember { mutableIntStateOf(0) } // 0=账单明细, 1=分类与趋势, 2=大类预算
    var selectedCategory by remember(selectedYm, selectedOwner) { mutableStateOf<String?>(null) }
    var detailTypeFilter by remember(selectedYm, selectedOwner) { mutableStateOf("all") } // all | expense | income | reimburse
    var detailSortByAmount by remember(selectedYm, selectedOwner) { mutableStateOf(false) }
    var chartSubTab by remember { mutableIntStateOf(0) } // 0=每日趋势, 1=大额 Top 5
    var selectedChartDay by remember(selectedYm, selectedOwner) { mutableStateOf<Int?>(null) }
    var prechargeExpanded by remember { mutableStateOf(false) }

    val summary = overview?.summary
    val custody = overview?.custodySummary
    val precharges = overview?.upcomingPrecharges.orEmpty()
    val plannedList = overview?.plannedExpenses.orEmpty()
    val budgetGroups = overview?.budgetGroups.orEmpty()
    val allTxs = overview?.transactions.orEmpty()
    val pendingConfirmItems = overview?.pendingConfirmItems.orEmpty()

    val filteredTxs = remember(allTxs, selectedCategory, selectedChartDay, detailTypeFilter) {
        allTxs.filter { tx ->
            val catOk = selectedCategory == null || tx.category == selectedCategory
            val dayOk = if (selectedChartDay == null) true else {
                val cal = Calendar.getInstance().apply { timeInMillis = tx.occurredAt }
                cal.get(Calendar.DAY_OF_MONTH) == selectedChartDay
            }
            val typeOk = when (detailTypeFilter) {
                "expense" -> tx.txKind == "normal" && tx.direction == "expense"
                "income" -> tx.txKind == "custody_deposit" || tx.direction == "income"
                "reimburse" -> tx.reimburseStatus == "pending" || tx.reimburseStatus == "settled"
                else -> true
            }
            catOk && dayOk && typeOk
        }
    }

    val amountSortedTxs = remember(filteredTxs, detailSortByAmount) {
        if (!detailSortByAmount) emptyList()
        else filteredTxs.sortedWith(
            compareByDescending<ServerTransactionItem> { it.amountCents }
                .thenByDescending { it.occurredAt }
        )
    }

    val groupedTxs = remember(filteredTxs) {
        val dayFmt = SimpleDateFormat("yyyy-MM-dd", Locale.US)
        val byKey = linkedMapOf<String, MutableList<ServerTransactionItem>>()
        filteredTxs.forEach { tx ->
            val key = dayFmt.format(Date(tx.occurredAt))
            byKey.getOrPut(key) { mutableListOf() }.add(tx)
        }
        byKey.map { (key, list) ->
            val firstMs = list.first().occurredAt
            val exp = list.sumOf { it.effectiveExpenseCents() }
            val inc = list.filter { it.txKind == "custody_deposit" || it.direction == "income" }.sumOf { it.amountCents }
            DayTxGroup(
                dayKey = key,
                headerLabel = fmtDayGroupHeader(firstMs),
                expenseCents = exp,
                incomeCents = inc,
                items = list
            )
        }
    }

    val isMe = selectedOwner == "me"
    val totalPreCount = precharges.size + plannedList.size
    val preCents = summary?.upcomingPrechargeCents ?: 0L
    val netCents = summary?.netExpenseCents ?: 0L
    val budgetCents = summary?.monthlyBudgetCents ?: 0L

    val (ymYear, ymMonth, daysInMonth) = remember(selectedYm) { OverviewParser.parseYmInfo(selectedYm) }
    val todayCal = remember { Calendar.getInstance() }
    val isCurrentMonth = todayCal.get(Calendar.YEAR) == ymYear && (todayCal.get(Calendar.MONTH) + 1) == ymMonth
    val curDayOfMonth = if (isCurrentMonth) todayCal.get(Calendar.DAY_OF_MONTH).coerceIn(1, daysInMonth) else daysInMonth
    val paceFrac: Float? = if (isCurrentMonth) curDayOfMonth.toFloat() / daysInMonth.toFloat() else null

    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val showStatusLine = isLoading || overview?.isFromCache == true || (overview?.overlaidLocalCount ?: 0) > 0 || !errorHint.isNullOrBlank()
    val hasUnpickedPickup = remember(pickupCodes) { pickupCodes.any { !it.isPicked } }
    val hasPendingConfirm = pendingConfirmItems.isNotEmpty()

    PullToRefreshBox(
        isRefreshing = isLoading,
        onRefresh = onRefresh,
        modifier = Modifier.fillMaxSize()
    ) {
        BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
            val viewportHeight = maxHeight

            LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 0.dp, bottom = 104.dp),
                verticalArrangement = Arrangement.spacedBy(20.dp)
            ) {
                // 0~2. 首屏全屏仪表盘（大呼吸感留白）：顶部多条通知紧凑堆叠，本月支出与待扣预付舒展占满首屏
                item(key = "home_first_screen") {
                    val topBannerCount = (if (showStatusLine) 1 else 0) + (if (hasUnpickedPickup) 1 else 0) + (if (hasPendingConfirm) 1 else 0)
                    val topToHeroGap = when {
                        topBannerCount >= 2 -> 22.dp
                        topBannerCount == 1 -> 28.dp
                        else -> 38.dp
                    }
                    val heroToCardGap = if (topBannerCount >= 2) 26.dp else 38.dp

                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = viewportHeight)
                            .padding(top = 14.dp),
                        verticalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.fillMaxWidth()) {
                            // 顶部通知区（同步消息、云端待确认入账、快递取件码紧邻排列）
                            Column(
                                modifier = Modifier.fillMaxWidth(),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                if (showStatusLine) {
                                    val statusText = when {
                                        isLoading -> "正在同步最新月账单..."
                                        overview?.isFromCache == true -> buildString {
                                            append("离线缓存")
                                            if (overview.overlaidLocalCount > 0) append(" · 含本机待传 ${overview.overlaidLocalCount} 笔")
                                            if (!errorHint.isNullOrBlank()) append(" · 联网自动刷新")
                                        }
                                        (overview?.overlaidLocalCount ?: 0) > 0 -> "本机待联网上传 ${overview!!.overlaidLocalCount} 笔"
                                        else -> errorHint.orEmpty()
                                    }
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clip(RoundedCornerShape(10.dp))
                                            .background(if (overview?.isFromCache == true) sem.warnBg else sem.cardBg)
                                            .padding(horizontal = 12.dp, vertical = 8.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        SeverityGlyph(if (isLoading) LedgerSeverity.Ok else LedgerSeverity.Watch, glyphSize = 8.dp)
                                        Text(
                                            text = statusText,
                                            style = PulseType.label,
                                            color = if (overview?.isFromCache == true) sem.warnText else sem.textMuted,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                }

                                PulseExpandableContent(visible = hasPendingConfirm) {
                                    HomePendingConfirmCard(
                                        items = pendingConfirmItems,
                                        onConfirm = onConfirmPendingTx,
                                        onEdit = onClickTransaction,
                                        onDismiss = onDismissPendingTx,
                                        onConfirmAll = onConfirmAllPending
                                    )
                                }

                                HomePickupCodesCard(
                                    items = pickupCodes,
                                    onTogglePicked = onTogglePickupPicked,
                                    onClickAdd = onAddPickupCode,
                                    onClickDetail = onClickPickupDetail,
                                    onClearPicked = onClearPickedCodes
                                )
                            }

                            Spacer(Modifier.height(topToHeroGap))

                            // 1. HeroSpend（个人账本 <-> 亲属卡代管 苹果弹簧高度形变 + 纵向柔滑过渡）
                            AnimatedContent(
                                targetState = isMe,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .animateContentSize(animationSpec = PulseMotion.smoothSpring()),
                                transitionSpec = {
                                    val dir = if (targetState) -1 else 1
                                    (slideInVertically(animationSpec = PulseMotion.interactiveSpring()) { (it * 0.08f * dir).toInt() } +
                                        fadeIn(tween(210))) togetherWith
                                        (slideOutVertically(animationSpec = tween(140)) { (-it * 0.06f * dir).toInt() } +
                                            fadeOut(tween(130)))
                                },
                                label = "home_owner_hero"
                            ) { meMode ->
                            if (meMode) {
                                Column(modifier = Modifier.fillMaxWidth()) {
                                    val hideAmounts = LocalPrivacyHideAmounts.current
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(2.dp)
                                        ) {
                                            Text("本月净支出", style = PulseType.meta, color = sem.textMuted)
                                            PrivacyEyeToggle(
                                                hidden = hideAmounts,
                                                onToggle = onToggleHideAmounts,
                                                tint = sem.textMuted
                                            )
                                        }
                                        val mom = summary?.momPct
                                        val (momText, momTone) = if (mom != null) {
                                            val arrow = if (mom <= 0.0) "↓" else "↑"
                                            val tone = if (mom <= 0.0) PulsePillTone.Ok else PulsePillTone.Warn
                                            "$arrow ${String.format(Locale.US, "%.1f", kotlin.math.abs(mom))}% 较上月" to tone
                                        } else {
                                            "上月 ${displayMoneyYuan(summary?.prevMonthExpenseCents ?: 0L, whole = true)}" to PulsePillTone.Neutral
                                        }
                                        PulseStatusPill(text = momText, tone = momTone)
                                    }

                                    Spacer(Modifier.height(14.dp))
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Column(modifier = Modifier.weight(1f)) {
                                            PulseAmountText(
                                                cents = netCents,
                                                style = PulseType.amountHero,
                                                color = sem.textPrimary,
                                                quietCents = true
                                            )
                                            Spacer(Modifier.height(10.dp))
                                            Text(
                                                text = "${summary?.expenseCount ?: 0} 笔交易 · ${if (isCurrentMonth) "本月第 $curDayOfMonth / $daysInMonth 天" else "共 $daysInMonth 天"}",
                                                style = PulseType.meta,
                                                color = sem.textMuted,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }
                                        Spacer(Modifier.width(12.dp))
                                        // 我的余额：紧贴「较上月」正下方，默认自动核算展示并带轻量「校准」入口，字号与对比度弱于左侧 36sp 支出主数额
                                        val myBalCents = summary?.myBalanceCents ?: 0L
                                        Column(
                                            horizontalAlignment = Alignment.End,
                                            modifier = Modifier
                                                .clip(RoundedCornerShape(10.dp))
                                                .clickable(onClick = onOpenMyBalanceDialog)
                                                .padding(horizontal = 6.dp, vertical = 4.dp)
                                        ) {
                                            Row(
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(4.dp)
                                            ) {
                                                Text(
                                                    text = "我的余额",
                                                    style = PulseType.caption,
                                                    color = sem.textMuted,
                                                    maxLines = 1,
                                                    softWrap = false
                                                )
                                                Text(
                                                    text = "校准",
                                                    style = PulseType.caption,
                                                    color = sem.accent,
                                                    maxLines = 1,
                                                    softWrap = false
                                                )
                                            }
                                            Spacer(Modifier.height(3.dp))
                                            PulseAmountText(
                                                cents = myBalCents,
                                                style = PulseType.metric,
                                                color = if (myBalCents < 0L) sem.dangerText else sem.textSecondary,
                                                quietCents = true
                                            )
                                        }
                                    }

                                    Spacer(Modifier.height(34.dp))
                                    // 双段斜线预算进度条（实心=已花，45°斜线=待扣预付，2dp墨色竖线=月进度）
                                    Column(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clickable(onClick = onOpenBudgetDialog),
                                        verticalArrangement = Arrangement.spacedBy(12.dp)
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
                                                    text = if (budgetCents > 0L) "月预算 ${displayMoneyYuan(budgetCents, whole = true)}" else "尚未设定月预算",
                                                    style = PulseType.label,
                                                    color = sem.textSecondary
                                                )
                                                Text(
                                                    text = if (budgetCents > 0L) "编辑" else "去设置",
                                                    style = PulseType.label,
                                                    color = sem.accent
                                                )
                                            }
                                            if (budgetCents > 0L) {
                                                val pctCommit = ((netCents + preCents) * 100L / budgetCents).coerceIn(0L, 999L)
                                                Text(
                                                    text = "已占用 ${pctCommit}%",
                                                    style = PulseType.label,
                                                    color = if (netCents + preCents > budgetCents) sem.dangerText else sem.textMuted
                                                )
                                            }
                                        }
                                        if (budgetCents > 0L) {
                                            val totalUsed = netCents + preCents
                                            val tone = when {
                                                totalUsed > budgetCents -> sem.dangerText
                                                totalUsed * 10L >= budgetCents * 9L -> sem.warnText
                                                else -> sem.accent
                                            }
                                            PulseBudgetMeter(
                                                spent = netCents.toFloat() / budgetCents.toFloat(),
                                                due = preCents.toFloat() / budgetCents.toFloat(),
                                                pace = paceFrac,
                                                tone = tone
                                            )
                                        }
                                    }

                                    Spacer(Modifier.height(36.dp))
                                    // 底部三列指标图例
                                    val remCents = if (budgetCents > 0L) budgetCents - netCents - preCents else 0L
                                    val hasPendingReimb = (summary?.pendingReimburseCents ?: 0L) > 0L
                                    val hasReimbursed = (summary?.reimbursedCents ?: 0L) > 0L
                                    val col2Label = when {
                                        hasPendingReimb -> "待报销"
                                        hasReimbursed -> "已报销冲抵"
                                        else -> "收入 / 退款"
                                    }
                                    val col2Cents = when {
                                        hasPendingReimb -> summary!!.pendingReimburseCents
                                        hasReimbursed -> summary!!.reimbursedCents
                                        else -> summary?.incomeCents ?: 0L
                                    }
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween
                                    ) {
                                        Column(
                                            modifier = Modifier.clickable {
                                                if (totalPreCount > 0) prechargeExpanded = !prechargeExpanded else onOpenPlannedExpenses()
                                            }
                                        ) {
                                            Row(
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(5.dp)
                                            ) {
                                                HatchLegendSwatch(sem.accent)
                                                Text("待扣预付", style = PulseType.label, color = sem.textMuted)
                                            }
                                            Spacer(Modifier.height(7.dp))
                                            PulseAmountText(cents = preCents, style = PulseType.metric, color = sem.textPrimary)
                                        }
                                        Column {
                                            Text(col2Label, style = PulseType.label, color = sem.textMuted)
                                            Spacer(Modifier.height(7.dp))
                                            PulseAmountText(
                                                cents = col2Cents,
                                                style = PulseType.metric,
                                                color = sem.textPrimary,
                                                signed = !hasPendingReimb && col2Cents > 0L
                                            )
                                        }
                                        Column(
                                            horizontalAlignment = Alignment.End,
                                            modifier = Modifier.clickable(onClick = onOpenBudgetDialog)
                                        ) {
                                            Row(
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(5.dp)
                                            ) {
                                                EmptyLegendSwatch()
                                                Text(
                                                    text = if (budgetCents <= 0L) "月预算" else if (remCents < 0L) "预计超支" else "预计剩余",
                                                    style = PulseType.label,
                                                    color = sem.textMuted
                                                )
                                            }
                                            Spacer(Modifier.height(7.dp))
                                            if (budgetCents <= 0L) {
                                                Text("未设定", style = PulseType.metric, color = sem.accent)
                                            } else {
                                                PulseAmountText(
                                                    cents = remCents,
                                                    style = PulseType.metric,
                                                    color = if (remCents < 0L) sem.dangerText else sem.textPrimary
                                                )
                                            }
                                        }
                                    }
                                }
                            } else {
                                // 亲属卡 / 代管账本 Hero（大呼吸感留白）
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
                                            KindGlyph(LedgerKind.Shared, color = sem.custodyText, glyphSize = 13.dp)
                                            Text(
                                                text = "${custody?.name ?: "亲属卡"} · 代管余额",
                                                style = PulseType.meta,
                                                fontWeight = FontWeight.Medium,
                                                color = sem.custodyText
                                            )
                                            PrivacyEyeToggle(
                                                hidden = LocalPrivacyHideAmounts.current,
                                                onToggle = onToggleHideAmounts,
                                                tint = sem.custodyText
                                            )
                                        }
                                        Box(
                                            modifier = Modifier
                                                .height(32.dp)
                                                .clip(RoundedCornerShape(10.dp))
                                                .background(sem.custodySoftBg)
                                                .clickable(onClick = onQuickDepositCustody)
                                                .padding(horizontal = 12.dp),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            Text("+ 存入资金", style = PulseType.tab, color = sem.custodyText)
                                        }
                                    }
                                    Spacer(Modifier.height(14.dp))
                                    PulseAmountText(
                                        cents = custody?.balanceCents ?: 0L,
                                        style = PulseType.amountHero,
                                        color = sem.textPrimary,
                                        quietCents = true
                                    )
                                    Spacer(Modifier.height(10.dp))
                                    Text(
                                        text = "独立代管核算 · 不计入个人净支出",
                                        style = PulseType.meta,
                                        color = sem.textMuted
                                    )
                                    Spacer(Modifier.height(32.dp))
                                    HorizontalDivider(thickness = 0.75.dp, color = sem.divider)
                                    Spacer(Modifier.height(26.dp))
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween
                                    ) {
                                        Column {
                                            Text("本月代管支出", style = PulseType.label, color = sem.textMuted)
                                            Spacer(Modifier.height(7.dp))
                                            PulseAmountText(cents = netCents, style = PulseType.metric)
                                        }
                                        Column {
                                            Text("本月存入", style = PulseType.label, color = sem.textMuted)
                                            Spacer(Modifier.height(7.dp))
                                            PulseAmountText(cents = custody?.monthDepositCents ?: 0L, style = PulseType.metric, signed = true)
                                        }
                                        Column(horizontalAlignment = Alignment.End) {
                                            Text("上月支出", style = PulseType.label, color = sem.textMuted)
                                            Spacer(Modifier.height(7.dp))
                                            PulseAmountText(cents = summary?.prevMonthExpenseCents ?: 0L, style = PulseType.metric)
                                        }
                                    }
                                }
                            }
                            }

                            // 2. 待扣预付与亲属卡共用同一张 GroupedSurface（更舒展的行内留白）
                            PulseExpandableContent(visible = isMe) {
                                Spacer(Modifier.height(heroToCardGap))
                                PulseGroupedSurface {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .heightIn(min = 56.dp)
                                            .clickable {
                                                if (totalPreCount > 0) prechargeExpanded = !prechargeExpanded else onOpenPlannedExpenses()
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
                                                text = if (totalPreCount > 0) "本月待扣与预付" else "近期预付款备忘",
                                                style = PulseType.rowTitle,
                                                color = sem.textPrimary,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                            if (totalPreCount > 0) {
                                                PulseStatusPill("$totalPreCount 项", PulsePillTone.Neutral)
                                            }
                                        }
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                                        ) {
                                            if (totalPreCount > 0) {
                                                PulseAmountText(cents = preCents, style = PulseType.rowAmount, color = sem.textPrimary)
                                                PulseRotatingChevron(
                                                    expanded = prechargeExpanded,
                                                    tint = sem.textMuted,
                                                    size = 18.dp
                                                )
                                            } else {
                                                Text("+ 记一笔", style = PulseType.tab, color = sem.accent)
                                            }
                                        }
                                    }

                                    PulseExpandableContent(visible = prechargeExpanded && totalPreCount > 0) {
                                        precharges.forEach { item ->
                                            PulseInsetDivider(start = 40.dp)
                                            PrechargeCompactRow(item = item, onClick = onGoToSubscriptions)
                                        }
                                        plannedList.forEach { item ->
                                            PulseInsetDivider(start = 40.dp)
                                            PlannedExpenseCompactRow(item = item, onClick = onOpenPlannedExpenses)
                                        }
                                        PulseInsetDivider(start = 16.dp)
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(horizontal = 16.dp, vertical = 12.dp),
                                            horizontalArrangement = Arrangement.spacedBy(16.dp)
                                        ) {
                                            Text(
                                                text = "+ 记预付款",
                                                style = PulseType.tab,
                                                color = sem.accent,
                                                modifier = Modifier.clickable(onClick = onOpenPlannedExpenses)
                                            )
                                            Text(
                                                text = "规划下月大类预算",
                                                style = PulseType.tab,
                                                color = sem.textSecondary,
                                                modifier = Modifier.clickable(onClick = onOpenBudgetPlanner)
                                            )
                                        }
                                    }

                                    HorizontalDivider(thickness = 0.75.dp, color = sem.divider)

                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .heightIn(min = 64.dp)
                                            .clickable { onSwitchOwner("custody") }
                                            .padding(horizontal = 16.dp, vertical = 16.dp),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                                            modifier = Modifier.weight(1f)
                                        ) {
                                            KindGlyph(LedgerKind.Shared, color = sem.custodyText, glyphSize = 13.dp)
                                            Column(modifier = Modifier.weight(1f)) {
                                                Text(
                                                    text = "${custody?.name ?: "亲属卡"}余额 ${displayMoneyYuan(custody?.balanceCents ?: 0L, whole = true)}",
                                                    style = PulseType.rowTitle,
                                                    color = sem.textPrimary,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                                Spacer(Modifier.height(3.dp))
                                                Text(
                                                    text = "本月代管支出 ${displayMoneyYuan(custody?.monthExpenseCents ?: 0L)}",
                                                    style = PulseType.meta,
                                                    color = sem.textMuted,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                            }
                                        }
                                        Spacer(Modifier.width(8.dp))
                                        Box(
                                            modifier = Modifier
                                                .height(32.dp)
                                                .clip(RoundedCornerShape(10.dp))
                                                .background(sem.custodySoftBg)
                                                .clickable(onClick = onQuickDepositCustody)
                                                .padding(horizontal = 12.dp),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            Text("存入", style = PulseType.tab, color = sem.custodyText)
                                        }
                                    }
                                }
                            }
                        }

                        // 首屏底部轻量上滑引导（避开右下角 + 悬浮按钮，点击平滑滚动到明细区）
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = 20.dp, bottom = 16.dp, end = 68.dp),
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
                                    contentDescription = "下滑查看明细",
                                    tint = sem.accent,
                                    modifier = Modifier.size(16.dp)
                                )
                                Text(
                                    text = "上滑查看账单明细（${allTxs.size} 笔）· 分类与预算",
                                    style = PulseType.label,
                                    color = sem.textMuted,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                }

                // 3. 下滑区：页内视图切换栏（44dp 等宽下划线）
                item(key = "home_view_switcher") {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            HorizontalDivider(modifier = Modifier.weight(1f), thickness = 0.75.dp, color = sem.divider)
                            Text("账单与分析", style = PulseType.caption, color = sem.faint)
                            HorizontalDivider(modifier = Modifier.weight(1f), thickness = 0.75.dp, color = sem.divider)
                        }
                        PulseSubTabRow(
                            tabs = listOf(
                                "账单明细" to filteredTxs.size,
                                "分类与趋势" to null,
                                "大类预算" to null
                            ),
                            selected = homeView,
                            onSelect = { homeView = it }
                        )
                    }
                }

        // 筛选状态条
        if (selectedCategory != null || selectedChartDay != null) {
            item(key = "active_filter_chip") {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (selectedCategory != null) {
                        PulseStatusPill(
                            text = "分类：$selectedCategory ×",
                            tone = PulsePillTone.Neutral,
                            modifier = Modifier.clickable { selectedCategory = null }
                        )
                    }
                    if (selectedChartDay != null) {
                        PulseStatusPill(
                            text = "${selectedChartDay}日 ×",
                            tone = PulsePillTone.Neutral,
                            modifier = Modifier.clickable { selectedChartDay = null }
                        )
                    }
                }
            }
        }

        // 4. 按当前页内视图展示内容（含视口托底防切 Tab 跳变 + 趋势/Top5/多月方向滑切）
        when (homeView) {
            0 -> {
                // 跨月全局搜索入口条（克制单行细描边，点击即刻检索全历史云端账单）
                item(key = "home_global_search_bar") {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(40.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(sem.cardBg)
                            .border(BorderStroke(0.75.dp, sem.border), RoundedCornerShape(12.dp))
                            .clickable(onClick = onOpenGlobalSearch)
                            .padding(horizontal = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Search,
                            contentDescription = "全局搜索账单",
                            tint = sem.textMuted,
                            modifier = Modifier.size(16.dp)
                        )
                        Text(
                            text = "搜索跨月全部账单（商户 / 目的 / 渠道）",
                            style = PulseType.meta,
                            color = sem.textMuted,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
                // 快捷筛选与排序单行条（全部 / 支出 / 收入 / 报销 + 按时间 / 按金额切换）
                item(key = "home_detail_filter_bar") {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            listOf(
                                "all" to "全部",
                                "expense" to "支出",
                                "income" to "收入",
                                "reimburse" to "报销"
                            ).forEach { (key, label) ->
                                val active = detailTypeFilter == key
                                val shape = RoundedCornerShape(9.dp)
                                Box(
                                    modifier = Modifier
                                        .height(30.dp)
                                        .clip(shape)
                                        .background(if (active) sem.selectedBg else sem.cardBg)
                                        .border(
                                            BorderStroke(
                                                0.75.dp,
                                                if (active) sem.accent.copy(alpha = 0.35f) else sem.border
                                            ),
                                            shape
                                        )
                                        .clickable { detailTypeFilter = key }
                                        .padding(horizontal = 10.dp),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text(
                                        text = label,
                                        style = PulseType.caption,
                                        fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                                        color = if (active) sem.onAccentContainer else sem.textSecondary,
                                        maxLines = 1,
                                        softWrap = false
                                    )
                                }
                            }
                        }

                        val sortShape = RoundedCornerShape(9.dp)
                        Box(
                            modifier = Modifier
                                .height(30.dp)
                                .clip(sortShape)
                                .background(if (detailSortByAmount) sem.selectedBg else sem.cardBg)
                                .border(
                                    BorderStroke(
                                        0.75.dp,
                                        if (detailSortByAmount) sem.accent.copy(alpha = 0.35f) else sem.border
                                    ),
                                    sortShape
                                )
                                .clickable { detailSortByAmount = !detailSortByAmount }
                                .padding(horizontal = 10.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = if (detailSortByAmount) "按金额 ▾" else "按时间 ▾",
                                style = PulseType.caption,
                                fontWeight = if (detailSortByAmount) FontWeight.SemiBold else FontWeight.Normal,
                                color = if (detailSortByAmount) sem.onAccentContainer else sem.textSecondary,
                                maxLines = 1,
                                softWrap = false
                            )
                        }
                    }
                }
                if (filteredTxs.isEmpty()) {
                    item(key = "empty_txs") {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = (viewportHeight - 170.dp).coerceAtLeast(300.dp)),
                            contentAlignment = Alignment.TopCenter
                        ) {
                            PulseGroupedSurface {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(28.dp),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text("当前条件下暂无账单记录", style = PulseType.meta, color = sem.textMuted)
                                }
                            }
                        }
                    }
                } else if (detailSortByAmount) {
                    item(key = "amount_sorted_txs") {
                        val totalFilteredCents = amountSortedTxs.sumOf { it.amountCents }
                        Column(
                            modifier = Modifier.animateItem(),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = "按金额从高到低 · ${amountSortedTxs.size} 笔",
                                    style = PulseType.label,
                                    color = sem.textMuted
                                )
                                Text(
                                    text = "合计 ${displayMoneyYuan(totalFilteredCents)}",
                                    style = PulseType.label,
                                    color = sem.textMuted,
                                    maxLines = 1,
                                    softWrap = false
                                )
                            }
                            TransactionGroupCard(
                                transactions = amountSortedTxs,
                                onClickTransaction = onClickTransaction
                            )
                        }
                    }
                    if (amountSortedTxs.size <= 5) {
                        item(key = "home_tx_floor_amt") {
                            Spacer(Modifier.height((viewportHeight - 300.dp).coerceAtLeast(0.dp)))
                        }
                    }
                } else {
                    items(groupedTxs, key = { "day_${it.dayKey}" }) { group ->
                        Column(
                            modifier = Modifier.animateItem(),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = group.headerLabel,
                                    style = PulseType.label,
                                    color = sem.textMuted
                                )
                                val netDay = group.incomeCents - group.expenseCents
                                Text(
                                    text = if (group.expenseCents > 0L && group.incomeCents > 0L) {
                                        "支 ${displayMoneyYuan(group.expenseCents)} · 收 ${displayMoneyYuan(group.incomeCents)}"
                                    } else {
                                        displayMoneyYuan(netDay, signed = true)
                                    },
                                    style = PulseType.label,
                                    color = sem.textMuted,
                                    maxLines = 1,
                                    softWrap = false
                                )
                            }
                            TransactionGroupCard(
                                transactions = group.items,
                                onClickTransaction = onClickTransaction
                            )
                        }
                    }
                    if (groupedTxs.size <= 3) {
                        item(key = "home_tx_floor") {
                            Spacer(Modifier.height((viewportHeight - 300.dp).coerceAtLeast(0.dp)))
                        }
                    }
                }
            }

            else -> {
                item(key = "home_analytics_pane") {
                    AnimatedContent(
                        targetState = homeView,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = (viewportHeight - 170.dp).coerceAtLeast(320.dp)),
                        transitionSpec = {
                            PulseMotion.directionalSlide(forward = targetState >= initialState, fraction = 0.08f)
                        },
                        label = "home_analytics_switch"
                    ) { viewIdx ->
                        if (viewIdx == 1) {
                            Column(
                                modifier = Modifier.fillMaxWidth(),
                                verticalArrangement = Arrangement.spacedBy(20.dp)
                            ) {
                                PulseGroupedSurface {
                                    Column(
                                        modifier = Modifier.padding(16.dp),
                                        verticalArrangement = Arrangement.spacedBy(12.dp)
                                    ) {
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Text("分类占比", style = PulseType.titleSmall, color = sem.textPrimary)
                                            if (selectedCategory != null) {
                                                Text(
                                                    text = "看「$selectedCategory」明细",
                                                    style = PulseType.tab,
                                                    color = sem.accent,
                                                    modifier = Modifier.clickable { homeView = 0 }
                                                )
                                            }
                                        }
                                        CategoryDonutChart(
                                            categories = overview?.byCategory.orEmpty(),
                                            totalExpenseCents = netCents,
                                            selectedCategory = selectedCategory,
                                            onSelectCategory = { selectedCategory = it }
                                        )
                                    }
                                }

                                PulseGroupedSurface {
                                    Column(
                                        modifier = Modifier.padding(16.dp),
                                        verticalArrangement = Arrangement.spacedBy(14.dp)
                                    ) {
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Text(
                                                text = when (chartSubTab) {
                                                    0 -> "每日消费趋势"
                                                    1 -> "大额消费 Top 5"
                                                    else -> "多月趋势复盘"
                                                },
                                                style = PulseType.titleSmall,
                                                color = sem.textPrimary,
                                                maxLines = 1,
                                                softWrap = false
                                            )
                                            PulseSegmentedToggle(
                                                options = listOf("每日", "Top 5", "多月"),
                                                selected = chartSubTab,
                                                onSelect = { chartSubTab = it }
                                            )
                                        }

                                        AnimatedContent(
                                            targetState = chartSubTab,
                                            transitionSpec = {
                                                PulseMotion.directionalSlide(forward = targetState >= initialState, fraction = 0.09f)
                                            },
                                            label = "home_trend_top5_switch"
                                        ) { sub ->
                                            when (sub) {
                                                0 -> {
                                                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                                        if (selectedChartDay != null) {
                                                            Text(
                                                                text = "点击查看 ${selectedChartDay} 日明细 >",
                                                                style = PulseType.tab,
                                                                color = sem.accent,
                                                                modifier = Modifier.clickable { homeView = 0 }
                                                            )
                                                        }
                                                        DailyBarChart(
                                                            days = overview?.byDay.orEmpty(),
                                                            selectedDay = selectedChartDay,
                                                            onSelectDay = { d -> selectedChartDay = if (selectedChartDay == d) null else d }
                                                        )
                                                    }
                                                }
                                                1 -> {
                                                    val top5 = overview?.topExpenses.orEmpty()
                                                    val leader = top5.firstOrNull()?.effectiveExpenseCents()?.coerceAtLeast(1L) ?: 1L
                                                    if (top5.isEmpty()) {
                                                        Text("当月暂无消费排行", style = PulseType.meta, color = sem.textMuted)
                                                    } else {
                                                        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                                            top5.forEach { item ->
                                                                val eff = item.effectiveExpenseCents()
                                                                val frac = (eff.toFloat() / leader.toFloat()).coerceIn(0.05f, 1f)
                                                                Column(
                                                                    modifier = Modifier
                                                                        .fillMaxWidth()
                                                                        .clickable { onClickTransaction(item) },
                                                                    verticalArrangement = Arrangement.spacedBy(5.dp)
                                                                ) {
                                                                    Row(
                                                                        modifier = Modifier.fillMaxWidth(),
                                                                        horizontalArrangement = Arrangement.SpaceBetween,
                                                                        verticalAlignment = Alignment.CenterVertically
                                                                    ) {
                                                                        Text(
                                                                            text = "${item.purpose.ifBlank { item.merchant.ifBlank { item.category } }} · ${item.category}",
                                                                            style = PulseType.body,
                                                                            fontWeight = FontWeight.Medium,
                                                                            color = sem.textPrimary,
                                                                            maxLines = 1,
                                                                            overflow = TextOverflow.Ellipsis,
                                                                            modifier = Modifier.weight(1f)
                                                                        )
                                                                        Spacer(Modifier.width(8.dp))
                                                                        PulseAmountText(cents = eff, style = PulseType.rowAmount)
                                                                    }
                                                                    Box(
                                                                        modifier = Modifier
                                                                            .fillMaxWidth()
                                                                            .height(6.dp)
                                                                            .clip(CircleShape)
                                                                            .background(sem.subCardBg)
                                                                    ) {
                                                                        Box(
                                                                            modifier = Modifier
                                                                                .fillMaxWidth(frac)
                                                                                .height(6.dp)
                                                                                .clip(CircleShape)
                                                                                .background(categoryDotColor(item.category, sem.isDark))
                                                                        )
                                                                    }
                                                                }
                                                            }
                                                        }
                                                    }
                                                }
                                                else -> {
                                                    MultiMonthTrendSection(
                                                        trend = multiMonthTrend,
                                                        monthsWindow = multiMonthMonths,
                                                        isLoading = isLoadingMultiMonth,
                                                        selectedYm = selectedYm,
                                                        onChangeMonthsWindow = onChangeMultiMonthWindow,
                                                        onJumpToYm = { ym ->
                                                            onJumpToYm(ym)
                                                            homeView = 0
                                                        }
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        } else {
                            val activeGroups = budgetGroups.filter { it.plannedBudgetCents > 0L || it.projectedCents > 0L }
                            if (activeGroups.isEmpty()) {
                                PulseGroupedSurface(modifier = Modifier.clickable(onClick = onOpenBudgetPlanner)) {
                                    Column(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(24.dp),
                                        horizontalAlignment = Alignment.CenterHorizontally,
                                        verticalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        Text("本月尚未配置大类预算", style = PulseType.rowTitle, color = sem.textPrimary)
                                        Text("前往「预算规划」，按上月习惯一键生成", style = PulseType.tab, color = sem.accent)
                                    }
                                }
                            } else {
                                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    PulseSectionHeader(
                                        title = "6 大类预算执行",
                                        count = activeGroups.size,
                                        action = "规划微调",
                                        onAction = onOpenBudgetPlanner
                                    )
                                    PulseGroupedSurface {
                                        activeGroups.forEachIndexed { idx, g ->
                                            if (idx > 0) HorizontalDivider(thickness = 0.75.dp, color = sem.divider)
                                            val hasPlan = g.plannedBudgetCents > 0L
                                            val denom = g.plannedBudgetCents.coerceAtLeast(1L).toFloat()
                                            val spentFrac = if (hasPlan) g.currentSpentCents.toFloat() / denom else 0f
                                            val dueFrac = if (hasPlan) g.prechargeCents.toFloat() / denom else 0f
                                            val isWarn = hasPlan && !g.isOver && (g.projectedCents * 10L >= g.plannedBudgetCents * 9L)
                                            val tone = when {
                                                g.isOver -> sem.dangerText
                                                isWarn -> sem.warnText
                                                else -> sem.accent
                                            }
                                            Column(
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .clickable(onClick = onOpenBudgetPlanner)
                                                    .padding(horizontal = 16.dp, vertical = 14.dp),
                                                verticalArrangement = Arrangement.spacedBy(6.dp)
                                            ) {
                                                Row(
                                                    modifier = Modifier.fillMaxWidth(),
                                                    horizontalArrangement = Arrangement.SpaceBetween,
                                                    verticalAlignment = Alignment.CenterVertically
                                                ) {
                                                    Row(
                                                        verticalAlignment = Alignment.CenterVertically,
                                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                                        modifier = Modifier.weight(1f)
                                                    ) {
                                                        Box(
                                                            modifier = Modifier
                                                                .size(8.dp)
                                                                .clip(RoundedCornerShape(2.dp))
                                                                .background(groupKeyColor(g.groupKey, sem.isDark))
                                                        )
                                                        Text(g.label, style = PulseType.rowTitle, color = sem.textPrimary, maxLines = 1)
                                                    }
                                                    Text(
                                                        text = if (hasPlan) "${displayMoneyYuan(g.projectedCents, whole = true)} / ${displayMoneyYuan(g.plannedBudgetCents, whole = true)}"
                                                        else displayMoneyYuan(g.projectedCents, whole = true),
                                                        style = PulseType.body,
                                                        fontWeight = FontWeight.SemiBold,
                                                        color = sem.textPrimary
                                                    )
                                                }
                                                if (hasPlan) {
                                                    PulseBudgetMeter(spent = spentFrac, due = dueFrac, pace = null, tone = tone)
                                                    Row(
                                                        modifier = Modifier.fillMaxWidth(),
                                                        horizontalArrangement = Arrangement.SpaceBetween
                                                    ) {
                                                        val spentTxt = displayMoneyYuan(g.currentSpentCents, whole = true)
                                                        val preTxt = displayMoneyYuan(g.prechargeCents, whole = true)
                                                        Text(
                                                            text = buildString {
                                                                append("已花 $spentTxt")
                                                                if (g.prechargeCents > 0L) append(" · 待扣 $preTxt")
                                                            },
                                                            style = PulseType.label,
                                                            color = sem.textMuted
                                                        )
                                                        Text(
                                                            text = if (g.isOver) "超支 ${displayMoneyYuan(-g.remainingCents)}" else "剩 ${displayMoneyYuan(g.remainingCents, whole = true)}",
                                                            style = PulseType.label,
                                                            fontWeight = if (g.isOver || isWarn) FontWeight.SemiBold else FontWeight.Medium,
                                                            color = if (g.isOver) sem.dangerText else if (isWarn) sem.warnText else sem.textMuted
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
        }
    }
        }
    }
}

@Composable
private fun PrechargeCompactRow(item: UpcomingPrechargeItem, onClick: () -> Unit) {
    val sem = LocalLedgerColors.current
    val isPhone = item.renewMode == "phone_recharge" || item.billingCycle == "phone_recharge"
    val isCredit = item.renewMode == "credit_bill" || item.billingCycle == "credit_bill"
    val kind = when {
        isCredit -> LedgerKind.Owed
        isPhone -> LedgerKind.Prepaid
        else -> LedgerKind.Recurring
    }
    val dayColor = when (severityForDays(item.daysLeft)) {
        LedgerSeverity.Critical -> sem.dangerText
        LedgerSeverity.Watch -> sem.warnText
        LedgerSeverity.Ok -> sem.textMuted
    }
    val dayDesc = when {
        item.daysLeft < 0 -> "已逾期"
        item.daysLeft == 0 -> "今天"
        else -> "${item.daysLeft} 天后"
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 52.dp)
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        KindGlyph(kind = kind, color = sem.textSecondary, glyphSize = 12.dp)
        Spacer(Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = item.name,
                style = PulseType.rowTitle,
                color = sem.textPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = item.chargeDate.takeLast(5),
                style = PulseType.meta,
                color = sem.textMuted,
                maxLines = 1
            )
        }
        Spacer(Modifier.width(8.dp))
        Column(horizontalAlignment = Alignment.End) {
            PulseAmountText(cents = item.amountCents, style = PulseType.rowAmount, color = sem.textPrimary)
            Text(text = dayDesc, style = PulseType.caption, color = dayColor, maxLines = 1, softWrap = false)
        }
    }
}

@Composable
private fun PlannedExpenseCompactRow(item: PlannedExpenseItem, onClick: () -> Unit) {
    val sem = LocalLedgerColors.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 52.dp)
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        KindGlyph(kind = LedgerKind.Planned, color = sem.textSecondary, glyphSize = 12.dp)
        Spacer(Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = item.title,
                style = PulseType.rowTitle,
                color = sem.textPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = "${item.groupShortLabel}${if (item.rolloverCount > 0) " · 跨月顺延" else ""}",
                style = PulseType.meta,
                color = sem.textMuted,
                maxLines = 1
            )
        }
        Spacer(Modifier.width(8.dp))
        PulseAmountText(cents = item.amountCents, style = PulseType.rowAmount, color = sem.textPrimary)
    }
}

/**
 * 统一细线分组交易容器：16dp 圆角、32dp 分类色块、60dp 内缩分割线、56dp 舒适行高。
 */
@Composable
fun TransactionGroupCard(
    transactions: List<ServerTransactionItem>,
    onClickTransaction: (ServerTransactionItem) -> Unit
) {
    PulseGroupedSurface {
        transactions.forEachIndexed { idx, tx ->
            if (idx > 0) PulseInsetDivider(start = 60.dp)
            CompactTransactionRow(tx = tx, onClick = { onClickTransaction(tx) })
        }
    }
}

@Composable
fun CompactTransactionRow(
    tx: ServerTransactionItem,
    onClick: () -> Unit
) {
    val sem = LocalLedgerColors.current
    val timeOnly = remember(tx.occurredAt) { fmtTimeOnly(tx.occurredAt) }
    val isDeposit = tx.txKind == "custody_deposit"
    val isIncome = isDeposit || tx.direction == "income"
    val signedCents = if (isIncome) tx.amountCents else -tx.amountCents
    val amtColor = if (isIncome) sem.successText else sem.textPrimary

    val statusHint: Pair<String, Color>? = when {
        tx.isPendingConfirm -> "待确认" to sem.warnText
        tx.isLocalUnsynced -> "待同步" to sem.warnText
        tx.reimburseStatus == "pending" -> "待报销" to sem.warnText
        tx.reimburseStatus == "settled" -> (if (tx.reimburseAmountCents > 0L) "净 ${displayMoneyYuan(tx.effectiveExpenseCents())}" else "已核销") to sem.successText
        else -> null
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        PulseCategoryTile(category = tx.category, isIncome = isIncome)
        Spacer(Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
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
                text = buildString {
                    if (!isIncome) append("${tx.category} · ")
                    append(tx.paymentMethod.ifBlank { tx.channel })
                    append(" · ")
                    append(timeOnly)
                    if (tx.isMergedCrossDevice) append(" · 合并")
                },
                style = PulseType.meta,
                color = sem.textMuted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        Spacer(Modifier.width(10.dp))
        Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(2.dp)) {
            PulseAmountText(
                cents = signedCents,
                style = PulseType.rowAmount,
                color = amtColor,
                signed = true
            )
            if (statusHint != null) {
                Text(
                    text = statusHint.first,
                    style = PulseType.caption,
                    color = statusHint.second,
                    maxLines = 1,
                    softWrap = false
                )
            }
        }
    }
}

@Composable
fun ServerTransactionCard(
    tx: ServerTransactionItem,
    onClick: () -> Unit
) {
    PulseGroupedSurface {
        CompactTransactionRow(tx = tx, onClick = onClick)
    }
}

/**
 * 首页云端「待确认入账」卡片（PulseLedger 细线分组容器 + 苹果阻尼弹簧折叠）：
 * 捕获的消费已直接上传云端暂存，未计入本月支出与余额，确认完毕后才合并入正式账本。
 */
@Composable
private fun HomePendingConfirmCard(
    items: List<ServerTransactionItem>,
    onConfirm: (ServerTransactionItem) -> Unit,
    onEdit: (ServerTransactionItem) -> Unit,
    onDismiss: (ServerTransactionItem) -> Unit,
    onConfirmAll: () -> Unit
) {
    val sem = LocalLedgerColors.current
    var expanded by remember { mutableStateOf(true) }
    var showAll by remember { mutableStateOf(false) }
    val visibleItems = if (showAll || items.size <= 4) items else items.take(4)

    PulseGroupedSurface {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .clickable { expanded = !expanded }
                .padding(horizontal = 16.dp, vertical = 11.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.weight(1f)
            ) {
                SeverityGlyph(LedgerSeverity.Watch, glyphSize = 8.dp)
                Text(
                    text = "待确认入账",
                    style = PulseType.rowTitle,
                    color = sem.textPrimary,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis
                )
                PulseStatusPill("${items.size} 笔", PulsePillTone.Warn)
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (items.size > 1) {
                    Text(
                        text = "全部入账",
                        style = PulseType.tab,
                        color = sem.accent,
                        maxLines = 1,
                        softWrap = false,
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .clickable(onClick = onConfirmAll)
                            .padding(horizontal = 6.dp, vertical = 4.dp)
                    )
                }
                PulseRotatingChevron(expanded = expanded, tint = sem.textMuted, size = 18.dp)
            }
        }

        PulseExpandableContent(visible = expanded) {
            visibleItems.forEach { tx ->
                key(tx.serverId ?: tx.clientEventId) {
                    PulseInsetDivider(start = 16.dp)
                    SwipeablePendingConfirmItemRow(
                        tx = tx,
                        onConfirm = { onConfirm(tx) },
                        onEdit = { onEdit(tx) },
                        onDismiss = { onDismiss(tx) }
                    )
                }
            }
            if (!showAll && items.size > 4) {
                PulseInsetDivider(start = 16.dp)
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { showAll = true }
                        .padding(vertical = 10.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = "展开其余 ${items.size - 4} 笔待确认",
                        style = PulseType.label,
                        color = sem.accent,
                        maxLines = 1,
                        softWrap = false
                    )
                }
            }
        }
    }
}

/** 支持右滑确认入账、左滑忽略撤销的待确认行（同时保留点击编辑与直点按钮） */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SwipeablePendingConfirmItemRow(
    tx: ServerTransactionItem,
    onConfirm: () -> Unit,
    onEdit: () -> Unit,
    onDismiss: () -> Unit
) {
    val sem = LocalLedgerColors.current
    val dismissState = rememberSwipeToDismissBoxState(
        confirmValueChange = { target ->
            when (target) {
                SwipeToDismissBoxValue.StartToEnd -> {
                    onConfirm()
                    true
                }
                SwipeToDismissBoxValue.EndToStart -> {
                    onDismiss()
                    true
                }
                SwipeToDismissBoxValue.Settled -> false
            }
        }
    )

    SwipeToDismissBox(
        state = dismissState,
        enableDismissFromStartToEnd = true,
        enableDismissFromEndToStart = true,
        backgroundContent = {
            val dir = dismissState.dismissDirection
            val bg = when (dir) {
                SwipeToDismissBoxValue.StartToEnd -> sem.successBg
                SwipeToDismissBoxValue.EndToStart -> sem.dangerBg
                else -> sem.cardBg
            }
            val align = if (dir == SwipeToDismissBoxValue.EndToStart) Alignment.CenterEnd else Alignment.CenterStart
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(bg)
                    .padding(horizontal = 20.dp),
                contentAlignment = align
            ) {
                when (dir) {
                    SwipeToDismissBoxValue.StartToEnd -> Text(
                        text = "松手确认入账",
                        style = PulseType.tab,
                        color = sem.successText,
                        maxLines = 1,
                        softWrap = false
                    )
                    SwipeToDismissBoxValue.EndToStart -> Text(
                        text = "松手忽略撤销",
                        style = PulseType.tab,
                        color = sem.dangerText,
                        maxLines = 1,
                        softWrap = false
                    )
                    else -> {}
                }
            }
        }
    ) {
        Box(modifier = Modifier.background(sem.cardBg)) {
            PendingConfirmItemRow(
                tx = tx,
                onConfirm = onConfirm,
                onEdit = onEdit,
                onDismiss = onDismiss
            )
        }
    }
}

@Composable
private fun PendingConfirmItemRow(
    tx: ServerTransactionItem,
    onConfirm: () -> Unit,
    onEdit: () -> Unit,
    onDismiss: () -> Unit
) {
    val sem = LocalLedgerColors.current
    val shortTime = remember(tx.occurredAt) { fmtShortDate(tx.occurredAt) }
    val isDeposit = tx.txKind == "custody_deposit"
    val isIncome = isDeposit || tx.direction == "income"
    val signedCents = if (isIncome) tx.amountCents else -tx.amountCents
    val amtColor = if (isIncome) sem.successText else sem.textPrimary

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onEdit)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            PulseCategoryTile(category = tx.category, isIncome = isIncome)
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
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
                    text = buildString {
                        if (!isIncome) append("${tx.category} · ")
                        append(tx.paymentMethod.ifBlank { tx.channel })
                        append(" · ")
                        append(shortTime)
                        if (tx.isMergedCrossDevice) append(" · 合并")
                    },
                    style = PulseType.meta,
                    color = sem.textMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Spacer(Modifier.width(10.dp))
            PulseAmountText(
                cents = signedCents,
                style = PulseType.rowAmount,
                color = amtColor,
                signed = true
            )
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 44.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = if (tx.isLocalUnsynced) "待联网上云" else "云端待确认",
                style = PulseType.caption,
                color = sem.warnText,
                maxLines = 1,
                softWrap = false
            )
            Row(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .height(26.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(sem.subCardBg)
                        .clickable(onClick = onEdit)
                        .padding(horizontal = 10.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text("编辑", style = PulseType.caption, color = sem.textSecondary, maxLines = 1, softWrap = false)
                }
                Box(
                    modifier = Modifier
                        .height(26.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(sem.dangerBg)
                        .clickable(onClick = onDismiss)
                        .padding(horizontal = 10.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text("忽略", style = PulseType.caption, color = sem.dangerText, maxLines = 1, softWrap = false)
                }
                Box(
                    modifier = Modifier
                        .height(26.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(sem.selectedBg)
                        .clickable(onClick = onConfirm)
                        .padding(horizontal = 10.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        "确认入账",
                        style = PulseType.caption,
                        fontWeight = FontWeight.SemiBold,
                        color = sem.onAccentContainer,
                        maxLines = 1,
                        softWrap = false
                    )
                }
            }
        }
    }
}

fun fmtCents(cents: Long): String = String.format(Locale.US, "%.2f", cents / 100.0)

fun fmtShortDate(ms: Long): String = SimpleDateFormat("MM-dd HH:mm", Locale.CHINA).format(Date(ms))

fun fmtTimeOnly(ms: Long): String = SimpleDateFormat("HH:mm", Locale.CHINA).format(Date(ms))

fun fmtDayGroupHeader(ms: Long): String {
    val cal = Calendar.getInstance().apply { timeInMillis = ms }
    val week = when (cal.get(Calendar.DAY_OF_WEEK)) {
        Calendar.MONDAY -> "周一"
        Calendar.TUESDAY -> "周二"
        Calendar.WEDNESDAY -> "周三"
        Calendar.THURSDAY -> "周四"
        Calendar.FRIDAY -> "周五"
        Calendar.SATURDAY -> "周六"
        else -> "周日"
    }
    val md = SimpleDateFormat("M月d日", Locale.CHINA).format(Date(ms))
    return "$week $md"
}

fun formatYmLabel(ym: String): String {
    val parts = ym.split("-")
    return if (parts.size == 2) "${parts[0]}年${parts[1].toIntOrNull() ?: parts[1]}月" else ym
}
