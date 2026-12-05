package com.autoledger.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.autoledger.data.CategoryStatItem
import com.autoledger.data.DayStatItem
import com.autoledger.data.MultiMonthTrendData
import com.autoledger.data.OverviewParser
import java.util.Calendar
import java.util.Locale
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.roundToLong

/**
 * 独立 6 大类色盘环形图：绝不与任何主题强调色重合；点击图例或扇区即可聚焦单项，中心同步切换。
 */
@Composable
fun CategoryDonutChart(
    categories: List<CategoryStatItem>,
    totalExpenseCents: Long,
    selectedCategory: String?,
    onSelectCategory: (String?) -> Unit
) {
    val sem = LocalLedgerColors.current

    if (categories.isEmpty() || totalExpenseCents <= 0L) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 20.dp),
            contentAlignment = Alignment.Center
        ) {
            Text("当月暂无支出分类数据", style = PulseType.meta, color = sem.textMuted)
        }
        return
    }

    val total = categories.sumOf { it.amountCents }.coerceAtLeast(1L).toDouble()
    val sweeps = categories.map { (it.amountCents / total * 360.0).toFloat() }
    val selectedItem = selectedCategory?.let { sel -> categories.firstOrNull { it.category == sel } }

    // 苹果弹簧驱动每个扇区的描边加粗与透明度柔化
    val sliceStrokesDp = categories.map { item ->
        key(item.category) {
            animateFloatAsState(
                targetValue = if (item.category == selectedCategory) 17.5f else 12.5f,
                animationSpec = PulseMotion.snappySpring(),
                label = "donut_stroke_${item.category}"
            ).value
        }
    }
    val sliceAlphas = categories.map { item ->
        key(item.category) {
            animateFloatAsState(
                targetValue = if (selectedCategory == null || item.category == selectedCategory) 1f else 0.24f,
                animationSpec = PulseMotion.interactiveSpring(),
                label = "donut_alpha_${item.category}"
            ).value
        }
    }

    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Box(
            modifier = Modifier.size(120.dp),
            contentAlignment = Alignment.Center
        ) {
            Canvas(
                modifier = Modifier
                    .size(116.dp)
                    .pointerInput(categories, selectedCategory) {
                        detectTapGestures { offset ->
                            val cx = size.width / 2f
                            val cy = size.height / 2f
                            val dx = offset.x - cx
                            val dy = offset.y - cy
                            val dist = hypot(dx, dy)
                            val radius = minOf(size.width, size.height) / 2f
                            if (dist < radius * 0.45f) {
                                onSelectCategory(null)
                                return@detectTapGestures
                            }
                            if (dist <= radius) {
                                var angle = Math.toDegrees(atan2(dy.toDouble(), dx.toDouble())).toFloat() + 90f
                                if (angle < 0f) angle += 360f
                                var acc = 0f
                                for (i in categories.indices) {
                                    acc += sweeps[i]
                                    if (angle <= acc) {
                                        val clicked = categories[i].category
                                        onSelectCategory(if (clicked == selectedCategory) null else clicked)
                                        break
                                    }
                                }
                            }
                        }
                    }
            ) {
                val maxStroke = 18.dp.toPx()
                val inset = maxStroke / 2f + 1.dp.toPx()
                val arcSize = Size(size.width - inset * 2f, size.height - inset * 2f)
                val topLeft = Offset(inset, inset)

                var startAngle = -90f
                categories.forEachIndexed { idx, item ->
                    val sweep = sweeps[idx]
                    val color = categoryDotColor(item.category, sem.isDark)
                    drawArc(
                        color = color.copy(alpha = sliceAlphas[idx]),
                        startAngle = startAngle,
                        sweepAngle = (sweep - 1.5f).coerceAtLeast(1.5f),
                        useCenter = false,
                        topLeft = topLeft,
                        size = arcSize,
                        style = Stroke(width = sliceStrokesDp[idx].dp.toPx(), cap = StrokeCap.Butt)
                    )
                    startAngle += sweep
                }
            }

            val hideAmounts = LocalPrivacyHideAmounts.current
            AnimatedContent(
                targetState = selectedItem,
                transitionSpec = {
                    (scaleIn(initialScale = 0.86f, animationSpec = PulseMotion.snappySpring()) + fadeIn(tween(170))) togetherWith
                        (scaleOut(targetScale = 0.88f, animationSpec = tween(110)) + fadeOut(tween(100)))
                },
                label = "donut_center_pop"
            ) { selItem ->
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(
                        text = selItem?.category ?: "净支出",
                        style = PulseType.caption,
                        color = sem.textMuted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = if (hideAmounts) MASKED_MONEY_YUAN else "¥${compactYuan(selItem?.amountCents ?: totalExpenseCents)}",
                        style = PulseType.titleSmall,
                        color = sem.textPrimary,
                        maxLines = 1,
                        softWrap = false
                    )
                    if (selItem != null) {
                        Text(
                            text = "${selItem.percent.toInt()}%",
                            style = PulseType.caption,
                            color = sem.accent,
                            maxLines = 1
                        )
                    }
                }
            }
        }

        val hideAmountsLegend = LocalPrivacyHideAmounts.current
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(3.dp)
        ) {
            categories.take(6).forEach { item ->
                val color = categoryDotColor(item.category, sem.isDark)
                val isSel = item.category == selectedCategory
                val rowBg by animateColorAsState(
                    targetValue = if (isSel) sem.subCardBg else Color.Transparent,
                    animationSpec = tween(durationMillis = 170),
                    label = "donut_leg_bg_${item.category}"
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(8.dp))
                        .background(rowBg)
                        .clickable { onSelectCategory(if (isSel) null else item.category) }
                        .padding(horizontal = 6.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        modifier = Modifier
                            .size(8.dp)
                            .clip(RoundedCornerShape(2.dp))
                            .background(color)
                    )
                    Spacer(Modifier.width(7.dp))
                    Text(
                        text = item.category,
                        style = PulseType.label,
                        fontWeight = if (isSel) FontWeight.SemiBold else FontWeight.Medium,
                        color = sem.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    Text(
                        text = if (hideAmountsLegend) MASKED_MONEY_YUAN else "¥${String.format(Locale.US, "%.0f", item.amountCents / 100.0)}",
                        style = PulseType.label,
                        fontWeight = FontWeight.SemiBold,
                        color = sem.textPrimary,
                        maxLines = 1,
                        softWrap = false
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = "${item.percent.toInt()}%",
                        style = PulseType.caption,
                        color = sem.textMuted,
                        maxLines = 1,
                        softWrap = false,
                        modifier = Modifier.width(30.dp),
                        textAlign = TextAlign.End
                    )
                }
            }
        }
    }
}

/**
 * 每日消费柱状图：保留零消费日短桩，叠加虚线日均参考线，字号严格 ≥ 11sp。
 */
@Composable
fun DailyBarChart(
    days: List<DayStatItem>,
    selectedDay: Int?,
    onSelectDay: (Int) -> Unit
) {
    val sem = LocalLedgerColors.current
    val maxExpense = days.maxOfOrNull { it.expenseCents } ?: 0L
    if (maxExpense <= 0L) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 18.dp),
            contentAlignment = Alignment.Center
        ) {
            Text("当月暂无每日支出趋势", style = PulseType.meta, color = sem.textMuted)
        }
        return
    }

    val activeDays = days.count { it.expenseCents > 0L }.coerceAtLeast(1)
    val avgExpense = days.sumOf { it.expenseCents } / activeDays
    val avgRatio = (avgExpense.toFloat() / maxExpense.toFloat()).coerceIn(0f, 1f)

    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "消费日均 ${displayMoneyYuan(avgExpense, whole = true)}",
                style = PulseType.caption,
                color = sem.textMuted
            )
            Text(
                text = "单日最高 ${displayMoneyYuan(maxExpense, whole = true)}",
                style = PulseType.caption,
                color = sem.textSecondary
            )
        }

        Box(modifier = Modifier.fillMaxWidth()) {
            // 虚线均值参考线
            Canvas(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(86.dp)
            ) {
                val y = size.height * (1f - avgRatio)
                drawLine(
                    color = sem.textMuted.copy(alpha = 0.55f),
                    start = Offset(0f, y),
                    end = Offset(size.width, y),
                    strokeWidth = 1.dp.toPx(),
                    pathEffect = PathEffect.dashPathEffect(floatArrayOf(4.dp.toPx(), 4.dp.toPx()))
                )
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(5.dp),
                verticalAlignment = Alignment.Bottom
            ) {
                days.forEach { d ->
                    val ratio = (d.expenseCents.toFloat() / maxExpense.toFloat()).coerceIn(0f, 1f)
                    val barH = if (d.expenseCents > 0L) (ratio * 80f).coerceAtLeast(6f) else 3f
                    val isSel = selectedDay == d.day
                    val barColor = when {
                        isSel -> sem.accent
                        d.expenseCents > 0L -> sem.accent.copy(alpha = 0.55f)
                        else -> sem.faint.copy(alpha = 0.45f)
                    }
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier
                            .width(20.dp)
                            .clickable { onSelectDay(d.day) }
                    ) {
                        Box(
                            modifier = Modifier.height(86.dp),
                            contentAlignment = Alignment.BottomCenter
                        ) {
                            Box(
                                modifier = Modifier
                                    .width(10.dp)
                                    .height(barH.dp)
                                    .clip(RoundedCornerShape(topStart = 3.dp, topEnd = 3.dp))
                                    .background(barColor)
                            )
                        }
                        Spacer(Modifier.height(4.dp))
                        Text(
                            text = "${d.day}",
                            style = PulseType.caption,
                            fontWeight = if (isSel) FontWeight.SemiBold else FontWeight.Normal,
                            color = if (isSel) sem.accent else sem.textMuted,
                            maxLines = 1,
                            softWrap = false
                        )
                    }
                }
            }
        }
    }
}

/**
 * 按日均预算占比从下到上填充的月历视图：
 * - 有月预算时，日均预算 = 月预算 / 当月天数（如 ¥3,000 / 30 天 = ¥100/天）：
 *   - 0 < 当日花销 ≤ 日均预算：按 花销 / 日均预算 比例从格子底部向上填充主题色，并在水位线上沿绘 1.2dp 液面刻度线；
 *   - 当日花销 > 日均预算：整格用更醒目的警示色填充，并叠加警示边框与顶部强调条（达到 2 倍及以上进一步加深）；
 * - 未设置月预算（如代管账本或尚未配置预算）时，自动按当月最高日花销比例从下到上填充；
 * - 选中日期使用 2dp 墨色外环，绝不遮盖当日填充状态；今日以主题色标出；到期提醒日右上角显示带描边圆点。
 */
@Composable
fun MonthlyCalendarGrid(
    ym: String,
    days: List<DayStatItem>,
    selectedDay: Int?,
    onSelectDay: (Int) -> Unit,
    dueDays: Set<Int> = emptySet(),
    examDays: Set<Int> = emptySet(),
    monthlyBudgetCents: Long = 0L
) {
    val sem = LocalLedgerColors.current
    val (year, month, daysInMonth) = OverviewParser.parseYmInfo(ym)
    val todayCal = Calendar.getInstance()
    val isCurrentMonth = todayCal.get(Calendar.YEAR) == year && (todayCal.get(Calendar.MONTH) + 1) == month
    val todayDay = if (isCurrentMonth) todayCal.get(Calendar.DAY_OF_MONTH) else -1

    val firstDayOfWeek = Calendar.getInstance().apply { set(year, month - 1, 1) }.get(Calendar.DAY_OF_WEEK)
    val leadingBlanks = (firstDayOfWeek + 5) % 7
    val dayMap = days.associateBy { it.day }
    val maxDayExpense = days.maxOfOrNull { it.expenseCents }?.coerceAtLeast(1L) ?: 1L
    val hasBudget = monthlyBudgetCents > 0L
    val dailyBudgetCents = if (hasBudget) {
        (monthlyBudgetCents.toDouble() / daysInMonth.coerceAtLeast(1)).roundToLong().coerceAtLeast(1L)
    } else {
        0L
    }
    val weekHeaders = listOf("一", "二", "三", "四", "五", "六", "日")

    val trackBg = sem.subCardBg.copy(alpha = if (sem.isDark) 0.58f else 0.75f)
    val normalFillColor = lerp(sem.cardBg, sem.accent, if (sem.isDark) 0.36f else 0.24f)
    val normalWaterlineColor = sem.accent.copy(alpha = if (sem.isDark) 0.85f else 0.65f)
    val overFillColor = lerp(sem.cardBg, sem.dangerText, if (sem.isDark) 0.44f else 0.28f)
    val heavyOverFillColor = lerp(sem.cardBg, sem.dangerText, if (sem.isDark) 0.60f else 0.40f)
    val overTopBarColor = sem.dangerText
    val overBorderColor = sem.dangerText.copy(alpha = if (sem.isDark) 0.85f else 0.75f)
    val subtleCellBorder = sem.border.copy(alpha = if (sem.isDark) 0.7f else 0.85f)

    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(modifier = Modifier.fillMaxWidth()) {
            weekHeaders.forEach { w ->
                Text(
                    text = w,
                    style = PulseType.caption,
                    color = sem.textMuted,
                    textAlign = TextAlign.Center,
                    maxLines = 1,
                    modifier = Modifier.weight(1f)
                )
            }
        }

        val totalCells = leadingBlanks + daysInMonth
        val rows = (totalCells + 6) / 7
        val dayNumStyle = TextStyle(
            fontSize = 13.sp,
            lineHeight = 16.sp,
            fontFeatureSettings = "tnum",
            platformStyle = PlatformTextStyle(includeFontPadding = false)
        )
        val dayAmtStyle = TextStyle(
            fontSize = 11.sp,
            lineHeight = 13.sp,
            fontFeatureSettings = "tnum",
            platformStyle = PlatformTextStyle(includeFontPadding = false)
        )

        for (r in 0 until rows) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                for (c in 0 until 7) {
                    val idx = r * 7 + c
                    val dayNum = idx - leadingBlanks + 1
                    if (dayNum !in 1..daysInMonth) {
                        Spacer(Modifier.weight(1f).heightIn(min = 48.dp))
                    } else {
                        val stat = dayMap[dayNum]
                        val exp = stat?.expenseCents ?: 0L
                        val inc = stat?.incomeCents ?: 0L
                        val isSel = selectedDay == dayNum
                        val isToday = dayNum == todayDay
                        val hasDue = dayNum in dueDays
                        val hasExam = dayNum in examDays
                        val rawRatio = when {
                            exp <= 0L -> 0f
                            hasBudget -> exp.toFloat() / dailyBudgetCents.toFloat()
                            else -> exp.toFloat() / maxDayExpense.toFloat()
                        }
                        val isOverBudget = hasBudget && exp > dailyBudgetCents
                        val isHeavyOverBudget = hasBudget && exp >= dailyBudgetCents * 2L
                        val fillFraction = if (exp > 0L) rawRatio.coerceIn(0.06f, 1f) else 0f
                        val baseCellBg = when {
                            isOverBudget -> if (isHeavyOverBudget) heavyOverFillColor else overFillColor
                            exp > 0L -> trackBg
                            inc > 0L -> sem.successBg
                            else -> trackBg
                        }
                        val cellShape = RoundedCornerShape(8.dp)
                        val cellScale by animateFloatAsState(
                            targetValue = if (isSel) 1.045f else 1f,
                            animationSpec = PulseMotion.snappySpring(),
                            label = "cal_day_scale_$dayNum"
                        )

                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp)
                                .graphicsLayer {
                                    scaleX = cellScale
                                    scaleY = cellScale
                                }
                                .clip(cellShape)
                                .background(baseCellBg)
                                .drawBehind {
                                    if (isOverBudget) {
                                        drawRect(
                                            color = overTopBarColor,
                                            topLeft = Offset.Zero,
                                            size = Size(size.width, 2.5.dp.toPx())
                                        )
                                    } else if (fillFraction > 0f) {
                                        val fillHeight = size.height * fillFraction
                                        val topY = size.height - fillHeight
                                        drawRect(
                                            color = normalFillColor,
                                            topLeft = Offset(0f, topY),
                                            size = Size(size.width, fillHeight)
                                        )
                                        if (fillFraction < 0.995f) {
                                            drawRect(
                                                color = normalWaterlineColor,
                                                topLeft = Offset(0f, topY),
                                                size = Size(size.width, 1.2.dp.toPx())
                                            )
                                        }
                                    }
                                }
                                .then(
                                    when {
                                        isSel -> Modifier.border(2.dp, sem.textPrimary, cellShape)
                                        isOverBudget -> Modifier.border(1.dp, overBorderColor, cellShape)
                                        exp > 0L -> Modifier.border(0.5.dp, subtleCellBorder, cellShape)
                                        else -> Modifier
                                    }
                                )
                                .clickable { onSelectDay(dayNum) }
                                .padding(vertical = 4.dp, horizontal = 1.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(2.dp)
                            ) {
                                Text(
                                    text = "$dayNum",
                                    style = dayNumStyle,
                                    fontWeight = when {
                                        isOverBudget -> FontWeight.Bold
                                        isToday || isSel || exp > 0L -> FontWeight.SemiBold
                                        else -> FontWeight.Normal
                                    },
                                    color = when {
                                        isToday && !isOverBudget -> sem.accent
                                        else -> sem.textPrimary
                                    },
                                    maxLines = 1,
                                    softWrap = false
                                )
                                val hideDayAmounts = LocalPrivacyHideAmounts.current
                                when {
                                    isToday && exp <= 0L -> {
                                        Box(
                                            modifier = Modifier
                                                .width(12.dp)
                                                .height(2.dp)
                                                .clip(CircleShape)
                                                .background(sem.accent)
                                        )
                                    }
                                    exp > 0L -> {
                                        Text(
                                            text = if (hideDayAmounts) "••" else compactWholeYuan(exp),
                                            style = dayAmtStyle,
                                            fontWeight = if (isOverBudget) FontWeight.SemiBold else FontWeight.Normal,
                                            color = if (isOverBudget) sem.textPrimary else sem.textSecondary,
                                            maxLines = 1,
                                            softWrap = false,
                                            overflow = TextOverflow.Clip
                                        )
                                    }
                                    inc > 0L -> {
                                        Text(
                                            text = if (hideDayAmounts) "+••" else "+${compactWholeYuan(inc)}",
                                            style = dayAmtStyle,
                                            color = sem.successText,
                                            maxLines = 1,
                                            softWrap = false,
                                            overflow = TextOverflow.Clip
                                        )
                                    }
                                    else -> {
                                        Spacer(Modifier.height(13.dp))
                                    }
                                }
                            }
                            if (hasDue || hasExam) {
                                Row(
                                    modifier = Modifier
                                        .align(Alignment.TopEnd)
                                        .padding(top = 4.dp, end = 4.dp),
                                    horizontalArrangement = Arrangement.spacedBy(2.dp)
                                ) {
                                    if (hasDue) {
                                        Box(
                                            modifier = Modifier
                                                .size(6.dp)
                                                .clip(CircleShape)
                                                .background(if (isOverBudget) sem.warnText else sem.dangerText)
                                                .border(1.dp, sem.cardBg, CircleShape)
                                        )
                                    }
                                    if (hasExam) {
                                        Box(
                                            modifier = Modifier
                                                .size(6.dp)
                                                .clip(CircleShape)
                                                .background(sem.accent)
                                                .border(1.dp, sem.cardBg, CircleShape)
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        // 底部日均预算占比图例
        HorizontalDivider(thickness = 0.75.dp, color = sem.divider, modifier = Modifier.padding(top = 6.dp))
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 4.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (hasBudget) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(12.dp)
                                .clip(RoundedCornerShape(3.dp))
                                .background(trackBg)
                                .drawBehind {
                                    val fillH = size.height * 0.55f
                                    val topY = size.height - fillH
                                    drawRect(
                                        color = normalFillColor,
                                        topLeft = Offset(0f, topY),
                                        size = Size(size.width, fillH)
                                    )
                                    drawRect(
                                        color = normalWaterlineColor,
                                        topLeft = Offset(0f, topY),
                                        size = Size(size.width, 1.2.dp.toPx())
                                    )
                                }
                                .border(0.5.dp, sem.border, RoundedCornerShape(3.dp))
                        )
                        val dailyBudgetText = if (LocalPrivacyHideAmounts.current) MASKED_MONEY_YUAN else compactDailyBudgetYuan(dailyBudgetCents)
                        Text(
                            text = "日均 $dailyBudgetText 内按占比",
                            style = PulseType.caption,
                            color = sem.textMuted,
                            maxLines = 1,
                            softWrap = false
                        )
                    }
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(12.dp)
                                .clip(RoundedCornerShape(3.dp))
                                .background(overFillColor)
                                .drawBehind {
                                    drawRect(
                                        color = overTopBarColor,
                                        topLeft = Offset.Zero,
                                        size = Size(size.width, 2.dp.toPx())
                                    )
                                }
                                .border(0.75.dp, overBorderColor, RoundedCornerShape(3.dp))
                        )
                        Text(
                            text = "超日预算",
                            style = PulseType.caption,
                            color = sem.dangerText,
                            maxLines = 1,
                            softWrap = false
                        )
                    }
                }
            } else {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(12.dp)
                            .clip(RoundedCornerShape(3.dp))
                            .background(trackBg)
                            .drawBehind {
                                val fillH = size.height * 0.55f
                                val topY = size.height - fillH
                                drawRect(
                                    color = normalFillColor,
                                    topLeft = Offset(0f, topY),
                                    size = Size(size.width, fillH)
                                )
                                drawRect(
                                    color = normalWaterlineColor,
                                    topLeft = Offset(0f, topY),
                                    size = Size(size.width, 1.2.dp.toPx())
                                )
                            }
                            .border(0.5.dp, sem.border, RoundedCornerShape(3.dp))
                    )
                    Text(
                        text = "未设月预算 · 按当月最高日占比",
                        style = PulseType.caption,
                        color = sem.textMuted,
                        maxLines = 1,
                        softWrap = false
                    )
                }
            }
            if (dueDays.isNotEmpty() || examDays.isNotEmpty()) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    if (dueDays.isNotEmpty()) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(5.dp)
                                    .clip(CircleShape)
                                    .background(sem.dangerText)
                            )
                            Text("到期", style = PulseType.caption, color = sem.textMuted, maxLines = 1, softWrap = false)
                        }
                    }
                    if (examDays.isNotEmpty()) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(5.dp)
                                    .clip(CircleShape)
                                    .background(sem.accent)
                            )
                            Text("考试", style = PulseType.caption, color = sem.textMuted, maxLines = 1, softWrap = false)
                        }
                    }
                }
            }
        }
    }
}

private fun compactDailyBudgetYuan(cents: Long): String {
    val yuan = cents / 100.0
    return when {
        cents % 100L == 0L -> "¥${cents / 100L}"
        yuan >= 100.0 -> "¥${yuan.roundToLong()}"
        else -> String.format(Locale.US, "¥%.1f", yuan)
    }
}

fun compactWholeYuan(cents: Long): String {
    val yuan = (cents / 100.0).roundToLong()
    return when {
        yuan >= 10_000L -> String.format(Locale.US, "%.1fw", yuan / 10_000.0)
        yuan >= 1_000L -> String.format(Locale.US, "%.1fk", yuan / 1_000.0)
        else -> "$yuan"
    }
}

fun compactYuan(cents: Long): String {
    val yuan = cents / 100.0
    return when {
        yuan >= 10_000 -> String.format(Locale.US, "%.1fw", yuan / 10_000.0)
        yuan >= 1_000 -> String.format(Locale.US, "%.1fk", yuan / 1_000.0)
        cents % 100L == 0L -> "${cents / 100L}"
        else -> String.format(Locale.US, "%.0f", yuan)
    }
}

/**
 * 近半年 / 近一年多月收支趋势视图：
 * 顶部三列核心指标（累计净支出 / 月均净支 / 峰值月）+ 交互月柱状趋势图（叠加月均虚线，点击切月）+ 累计分类/商户 Top 排行。
 */
@Composable
fun MultiMonthTrendSection(
    trend: MultiMonthTrendData?,
    monthsWindow: Int,
    isLoading: Boolean,
    selectedYm: String,
    onChangeMonthsWindow: (Int) -> Unit,
    onJumpToYm: (String) -> Unit
) {
    val sem = LocalLedgerColors.current
    val hideAmounts = LocalPrivacyHideAmounts.current

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = if (trend != null) "${trend.startYm} ~ ${trend.endYm}" else "跨月消费复盘",
                style = PulseType.caption,
                color = sem.textMuted,
                maxLines = 1,
                softWrap = false
            )
            PulseSegmentedToggle(
                options = listOf("近 6 个月", "近 12 个月"),
                selected = if (monthsWindow >= 12) 1 else 0,
                onSelect = { idx -> onChangeMonthsWindow(if (idx == 1) 12 else 6) }
            )
        }

        if (isLoading && trend == null) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(140.dp),
                contentAlignment = Alignment.Center
            ) {
                Text("正在统计多月趋势...", style = PulseType.meta, color = sem.textMuted)
            }
            return
        }

        if (trend == null || trend.months.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 20.dp),
                contentAlignment = Alignment.Center
            ) {
                Text("暂无多月趋势数据（联网刷新后展示）", style = PulseType.meta, color = sem.textMuted)
            }
            return
        }

        // 顶部三列核心指标
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(sem.subCardBg)
                .padding(horizontal = 12.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text("累计净支出", style = PulseType.caption, color = sem.textMuted, maxLines = 1, softWrap = false)
                PulseAmountText(cents = trend.totalExpenseCents, style = PulseType.rowAmount, color = sem.textPrimary)
            }
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(
                    text = if (trend.activeMonthsCount > 0) "月均（${trend.activeMonthsCount}月）" else "月均净支出",
                    style = PulseType.caption,
                    color = sem.textMuted,
                    maxLines = 1,
                    softWrap = false
                )
                PulseAmountText(cents = trend.avgMonthlyExpenseCents, style = PulseType.rowAmount, color = sem.accent)
            }
            Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(
                    text = if (trend.maxMonthYm.isNotBlank()) "峰值 ${trend.maxMonthYm.takeLast(2).trimStart('0')}月" else "峰值月",
                    style = PulseType.caption,
                    color = sem.textMuted,
                    maxLines = 1,
                    softWrap = false
                )
                PulseAmountText(cents = trend.maxMonthCents, style = PulseType.rowAmount, color = sem.textPrimary)
            }
        }

        // 交互月柱状图 + 月均参考虚线
        val maxVal = trend.months.maxOfOrNull { it.netExpenseCents }?.coerceAtLeast(1L) ?: 1L
        val avgRatio = if (trend.avgMonthlyExpenseCents > 0L) {
            (trend.avgMonthlyExpenseCents.toFloat() / maxVal.toFloat()).coerceIn(0f, 1f)
        } else 0f
        var inspectedYm by androidx.compose.runtime.remember(trend.endYm, trend.monthsRequested) {
            androidx.compose.runtime.mutableStateOf(
                trend.months.firstOrNull { it.ym == selectedYm }?.ym ?: trend.months.lastOrNull()?.ym.orEmpty()
            )
        }
        val inspectedPoint = trend.months.firstOrNull { it.ym == inspectedYm }

        if (inspectedPoint != null) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "${formatYmLabel(inspectedPoint.ym)} · 净支 ${displayMoneyYuan(inspectedPoint.netExpenseCents)}（${inspectedPoint.expenseCount} 笔）",
                    style = PulseType.caption,
                    fontWeight = FontWeight.Medium,
                    color = sem.textSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                if (inspectedPoint.ym != selectedYm) {
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = "切到此月 >",
                        style = PulseType.caption,
                        fontWeight = FontWeight.SemiBold,
                        color = sem.accent,
                        maxLines = 1,
                        softWrap = false,
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .clickable { onJumpToYm(inspectedPoint.ym) }
                            .padding(horizontal = 4.dp, vertical = 2.dp)
                    )
                }
            }
        }

        val barAreaHeight = 112.dp
        val avgLineColor = sem.accent.copy(alpha = 0.55f)
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(barAreaHeight + 38.dp)
        ) {
            if (avgRatio > 0.02f) {
                Canvas(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(barAreaHeight)
                        .padding(top = 18.dp)
                ) {
                    val y = size.height * (1f - avgRatio)
                    drawLine(
                        color = avgLineColor,
                        start = Offset(0f, y),
                        end = Offset(size.width, y),
                        strokeWidth = 1.dp.toPx(),
                        pathEffect = PathEffect.dashPathEffect(floatArrayOf(8f, 6f), 0f)
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(if (trend.months.size > 6) 4.dp else 8.dp),
                verticalAlignment = Alignment.Bottom
            ) {
                trend.months.forEach { pt ->
                    val isSel = pt.ym == inspectedYm
                    val frac = if (pt.netExpenseCents > 0L) {
                        (pt.netExpenseCents.toFloat() / maxVal.toFloat()).coerceIn(0.06f, 1f)
                    } else 0.03f
                    val animatedFrac by animateFloatAsState(
                        targetValue = frac,
                        animationSpec = PulseMotion.interactiveSpring(),
                        label = "mm_bar_${pt.ym}"
                    )
                    val barColor by animateColorAsState(
                        targetValue = when {
                            pt.netExpenseCents <= 0L -> sem.border
                            isSel -> sem.accent
                            else -> sem.accent.copy(alpha = 0.42f)
                        },
                        animationSpec = tween(160),
                        label = "mm_col_${pt.ym}"
                    )
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .clickable { inspectedYm = pt.ym },
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Bottom
                    ) {
                        Text(
                            text = when {
                                pt.netExpenseCents <= 0L -> ""
                                hideAmounts -> "••"
                                else -> compactYuan(pt.netExpenseCents)
                            },
                            style = TextStyle(
                                fontSize = if (trend.months.size > 6) 9.sp else 10.sp,
                                lineHeight = 12.sp,
                                fontWeight = if (isSel) FontWeight.SemiBold else FontWeight.Normal,
                                platformStyle = PlatformTextStyle(includeFontPadding = false)
                            ),
                            color = if (isSel) sem.accent else sem.textMuted,
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Clip
                        )
                        Spacer(Modifier.height(4.dp))
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(barAreaHeight - 18.dp),
                            contentAlignment = Alignment.BottomCenter
                        ) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth(if (trend.months.size > 6) 0.72f else 0.56f)
                                    .height(((barAreaHeight.value - 18f) * animatedFrac).coerceAtLeast(3f).dp)
                                    .clip(RoundedCornerShape(topStart = 5.dp, topEnd = 5.dp, bottomStart = 2.dp, bottomEnd = 2.dp))
                                    .background(barColor)
                            )
                        }
                        Spacer(Modifier.height(6.dp))
                        Text(
                            text = if (trend.months.size > 6) pt.shortLabel.removeSuffix("月") else pt.shortLabel,
                            style = PulseType.caption,
                            fontWeight = if (isSel) FontWeight.SemiBold else FontWeight.Normal,
                            color = if (isSel) sem.textPrimary else sem.textMuted,
                            maxLines = 1,
                            softWrap = false
                        )
                    }
                }
            }
        }

        // 累计分类排行 Top 6
        if (trend.topCategories.isNotEmpty()) {
            HorizontalDivider(thickness = 0.75.dp, color = sem.divider)
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("区间累计分类占比", style = PulseType.label, color = sem.textMuted)
                val leaderCat = trend.topCategories.first().amountCents.coerceAtLeast(1L)
                trend.topCategories.forEach { c ->
                    val frac = (c.amountCents.toFloat() / leaderCat.toFloat()).coerceIn(0.05f, 1f)
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(7.dp)
                                        .clip(CircleShape)
                                        .background(categoryDotColor(c.category, sem.isDark))
                                )
                                Text(c.category, style = PulseType.label, color = sem.textPrimary, maxLines = 1, softWrap = false)
                                Text("${c.count} 笔", style = PulseType.caption, color = sem.textMuted, maxLines = 1, softWrap = false)
                            }
                            Text(
                                text = "${displayMoneyYuan(c.amountCents)} · ${String.format(Locale.US, "%.0f%%", c.percent)}",
                                style = PulseType.caption,
                                fontWeight = FontWeight.SemiBold,
                                color = sem.textPrimary,
                                maxLines = 1,
                                softWrap = false
                            )
                        }
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(5.dp)
                                .clip(CircleShape)
                                .background(sem.subCardBg)
                        ) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth(frac)
                                    .height(5.dp)
                                    .clip(CircleShape)
                                    .background(categoryDotColor(c.category, sem.isDark))
                            )
                        }
                    }
                }
            }
        }

        // 常去商户 Top 5
        if (trend.topMerchants.isNotEmpty()) {
            HorizontalDivider(thickness = 0.75.dp, color = sem.divider)
            Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
                Text("区间高频商户 Top 5", style = PulseType.label, color = sem.textMuted)
                trend.topMerchants.forEachIndexed { idx, m ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(7.dp),
                            modifier = Modifier.weight(1f)
                        ) {
                            Text(
                                text = "${idx + 1}",
                                style = PulseType.caption,
                                fontWeight = FontWeight.SemiBold,
                                color = if (idx == 0) sem.accent else sem.textMuted
                            )
                            Text(
                                text = m.merchant,
                                style = PulseType.label,
                                color = sem.textPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f, fill = false)
                            )
                            Text(
                                text = "${m.count} 次",
                                style = PulseType.caption,
                                color = sem.textMuted,
                                maxLines = 1,
                                softWrap = false
                            )
                        }
                        Spacer(Modifier.width(8.dp))
                        PulseAmountText(cents = m.amountCents, style = PulseType.label, color = sem.textPrimary)
                    }
                }
            }
        }
    }
}
