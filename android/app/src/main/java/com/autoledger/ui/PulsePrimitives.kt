package com.autoledger.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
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
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.text.NumberFormat
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.roundToLong

const val MASKED_MONEY_YUAN = "¥****"

private val MONEY_TOKEN_REGEX = Regex("""[+\u2212-]?¥\s*\d[\d,]*(?:\.\d+)?""")

/** 将服务端拼接副标题等任意文本中嵌入的金额片段脱敏为 ¥**** */
@Composable
fun maskMoneyInText(text: String): String {
    if (!LocalPrivacyHideAmounts.current || text.isEmpty()) return text
    return MONEY_TOKEN_REGEX.replace(text, MASKED_MONEY_YUAN)
}

/**
 * 统一货币格式化：使用等宽真减号 U+2212 (`−`) 确保正负数金额在纵列中严格对齐。
 */
fun formatMoneyYuan(cents: Long, signed: Boolean = false, whole: Boolean = false): String {
    val nf = NumberFormat.getNumberInstance(Locale.US).apply {
        minimumFractionDigits = if (whole) 0 else 2
        maximumFractionDigits = if (whole) 0 else 2
        isGroupingUsed = true
    }
    val body = nf.format(abs(cents) / 100.0)
    return when {
        cents < 0L -> "\u2212¥$body"
        signed && cents > 0L -> "+¥$body"
        else -> "¥$body"
    }
}

/** 感知全局隐私模式的货币格式化：开启一键隐藏时统一输出 ¥**** */
@Composable
fun displayMoneyYuan(cents: Long, signed: Boolean = false, whole: Boolean = false): String {
    if (LocalPrivacyHideAmounts.current) return MASKED_MONEY_YUAN
    return formatMoneyYuan(cents, signed = signed, whole = whole)
}

/**
 * 统一金额文本组件：Hero 支持 `quietCents = true`（角分以 2/3 字号静音显示，先读整数元），
 * 默认开启平滑弹簧滚轮过渡；全局开启「一键隐私隐藏」时以轻柔纵向翻滚脱敏为 `¥****` 且严格保持原行高零跳动。
 */
@Composable
fun PulseAmountText(
    cents: Long,
    modifier: Modifier = Modifier,
    style: TextStyle = PulseType.rowAmount,
    color: Color = LocalLedgerColors.current.textPrimary,
    signed: Boolean = false,
    quietCents: Boolean = false,
    whole: Boolean = false,
    prefix: String = "",
    animateValue: Boolean = quietCents
) {
    val hidden = LocalPrivacyHideAmounts.current
    val muted = LocalLedgerColors.current.textMuted
    val displayCents = if (animateValue) {
        val animated by animateFloatAsState(
            targetValue = cents.toFloat(),
            animationSpec = PulseMotion.smoothSpring(),
            label = "pulse_amount_roll"
        )
        animated.roundToLong()
    } else {
        cents
    }

    AnimatedContent(
        targetState = hidden,
        modifier = modifier,
        transitionSpec = {
            val dir = if (targetState) 1 else -1
            (slideInVertically(animationSpec = spring(dampingRatio = 0.80f, stiffness = 460f)) { (it * 0.24f * dir).roundToInt() } +
                fadeIn(animationSpec = tween(durationMillis = 170))) togetherWith
                (slideOutVertically(animationSpec = spring(dampingRatio = 0.85f, stiffness = 480f)) { (-it * 0.24f * dir).roundToInt() } +
                    fadeOut(animationSpec = tween(durationMillis = 110)))
        },
        label = "pulse_amount_privacy"
    ) { isHidden ->
        if (isHidden) {
            Text(
                text = prefix + MASKED_MONEY_YUAN,
                color = color,
                style = style,
                maxLines = 1,
                softWrap = false
            )
        } else {
            val raw = prefix + formatMoneyYuan(displayCents, signed = signed, whole = whole)
            val annotated = buildAnnotatedString {
                val dot = raw.lastIndexOf('.')
                if (quietCents && dot > 0) {
                    append(raw.substring(0, dot))
                    withStyle(SpanStyle(color = muted, fontSize = style.fontSize * (2f / 3f))) {
                        append(raw.substring(dot))
                    }
                } else {
                    append(raw)
                }
            }
            Text(
                text = annotated,
                color = color,
                style = style,
                maxLines = 1,
                softWrap = false
            )
        }
    }
}

/** 轻量一键隐藏金额眼睛按钮：苹果微弹反馈 + 图标平滑交叉切换 */
@Composable
fun PrivacyEyeToggle(
    hidden: Boolean,
    onToggle: () -> Unit,
    modifier: Modifier = Modifier,
    tint: Color = LocalLedgerColors.current.textMuted
) {
    val bounce = remember { Animatable(1f) }
    LaunchedEffect(hidden) {
        bounce.snapTo(0.76f)
        bounce.animateTo(
            targetValue = 1f,
            animationSpec = spring(dampingRatio = 0.60f, stiffness = 520f)
        )
    }
    Box(
        modifier = modifier
            .size(26.dp)
            .clip(CircleShape)
            .clickable(onClick = onToggle),
        contentAlignment = Alignment.Center
    ) {
        AnimatedContent(
            targetState = hidden,
            transitionSpec = {
                (scaleIn(initialScale = 0.78f, animationSpec = PulseMotion.snappySpring()) + fadeIn(tween(150))) togetherWith
                    (scaleOut(targetScale = 0.78f, animationSpec = tween(100)) + fadeOut(tween(100)))
            },
            label = "privacy_eye_icon"
        ) { isHidden ->
            Icon(
                imageVector = if (isHidden) LedgerIcons.VisibilityOff else LedgerIcons.Visibility,
                contentDescription = if (isHidden) "显示金额" else "隐藏金额",
                tint = tint,
                modifier = Modifier
                    .size(16.dp)
                    .graphicsLayer {
                        scaleX = bounce.value
                        scaleY = bounce.value
                    }
            )
        }
    }
}

/** 法则一：形状编码类型（■ 欠款 / ○ 预付余额 / ◜ 周期订阅 / ▢ 计划预付 / ○○ 亲属卡代管） */
enum class LedgerKind { Owed, Prepaid, Recurring, Planned, Shared }

@Composable
fun KindGlyph(
    kind: LedgerKind,
    modifier: Modifier = Modifier,
    color: Color = LocalLedgerColors.current.textSecondary,
    glyphSize: Dp = 12.dp
) {
    Canvas(modifier.size(glyphSize)) {
        val s = size.minDimension
        val st = s * 0.14f
        val inner = Size(s - 2f * st, s - 2f * st)
        when (kind) {
            LedgerKind.Owed -> drawRoundRect(
                color = color,
                topLeft = Offset(s * 0.12f, s * 0.12f),
                size = Size(s * 0.76f, s * 0.76f),
                cornerRadius = CornerRadius(s * 0.16f)
            )
            LedgerKind.Prepaid -> drawCircle(
                color = color,
                radius = s / 2f - st,
                style = Stroke(width = st)
            )
            LedgerKind.Recurring -> drawArc(
                color = color,
                startAngle = -30f,
                sweepAngle = 290f,
                useCenter = false,
                topLeft = Offset(st, st),
                size = inner,
                style = Stroke(width = st, cap = StrokeCap.Round)
            )
            LedgerKind.Planned -> drawRoundRect(
                color = color,
                topLeft = Offset(st, st),
                size = inner,
                cornerRadius = CornerRadius(s * 0.14f),
                style = Stroke(
                    width = st,
                    pathEffect = PathEffect.dashPathEffect(floatArrayOf(s * 0.18f, s * 0.13f))
                )
            )
            LedgerKind.Shared -> {
                val r = s * 0.27f
                drawCircle(color, r, Offset(s * 0.37f, s / 2f), style = Stroke(st * 0.9f))
                drawCircle(color, r, Offset(s * 0.63f, s / 2f), style = Stroke(st * 0.9f))
            }
        }
    }
}

/** 法则二：颜色 + 形状双重编码紧急度（空心环=正常 / 半圆=7天内 / 实心点=3天内或短缺） */
enum class LedgerSeverity { Ok, Watch, Critical }

fun severityForDays(days: Int): LedgerSeverity = when {
    days <= 3 -> LedgerSeverity.Critical
    days <= 7 -> LedgerSeverity.Watch
    else -> LedgerSeverity.Ok
}

@Composable
fun SeverityGlyph(level: LedgerSeverity, modifier: Modifier = Modifier, glyphSize: Dp = 10.dp) {
    val sem = LocalLedgerColors.current
    val color = when (level) {
        LedgerSeverity.Ok -> sem.successText
        LedgerSeverity.Watch -> sem.warnText
        LedgerSeverity.Critical -> sem.dangerText
    }
    Canvas(modifier.size(glyphSize)) {
        val d = size.minDimension
        val st = d * 0.15f
        when (level) {
            LedgerSeverity.Ok -> drawCircle(color, d / 2f - st / 2f, style = Stroke(st))
            LedgerSeverity.Watch -> {
                drawCircle(color, d / 2f - st / 2f, style = Stroke(st))
                drawArc(
                    color = color,
                    startAngle = 90f,
                    sweepAngle = 180f,
                    useCenter = true,
                    topLeft = Offset(st / 2f, st / 2f),
                    size = Size(d - st, d - st)
                )
            }
            LedgerSeverity.Critical -> drawCircle(color, d / 2f)
        }
    }
}

/**
 * 双段斜线预算进度条：
 * - 未超支（spent + due ≤ 100%）：实心段 = 已花费，45° 斜线阴影段 = 已承诺待扣，2×14dp 白色竖线 = 今日月进度刻度；
 * - 已超支（spent + due > 100%）：整体按实际占比缩放，白色竖线自动转为 100% 预算基准线，
 *   左侧 0~100% 用主题色表示预算额度已用满，右侧超出 100% 的部分按实际超支比例延伸出红色进度条（同样区分实心已花与斜线待扣）。
 */
@Composable
fun PulseBudgetMeter(
    spent: Float,
    due: Float,
    modifier: Modifier = Modifier,
    pace: Float? = null,
    tone: Color = LocalLedgerColors.current.accent
) {
    val sem = LocalLedgerColors.current
    val track = sem.subCardBg
    val tick = sem.textPrimary
    val safeSpent by animateFloatAsState(
        targetValue = spent.coerceAtLeast(0f),
        animationSpec = PulseMotion.smoothSpring(),
        label = "budget_meter_spent"
    )
    val safeDue by animateFloatAsState(
        targetValue = due.coerceAtLeast(0f),
        animationSpec = PulseMotion.smoothSpring(),
        label = "budget_meter_due"
    )
    val animatedPace by animateFloatAsState(
        targetValue = (pace ?: 0f).coerceIn(0f, 1f),
        animationSpec = PulseMotion.smoothSpring(),
        label = "budget_meter_pace"
    )
    val total = safeSpent + safeDue
    val isOver = total > 1f
    val targetWithinColor = if (isOver && tone == sem.dangerText) sem.accent else tone
    val withinColor by animateColorAsState(
        targetValue = targetWithinColor,
        animationSpec = PulseMotion.smoothSpring(),
        label = "budget_meter_within_color"
    )
    val animatedTone by animateColorAsState(
        targetValue = tone,
        animationSpec = PulseMotion.smoothSpring(),
        label = "budget_meter_tone"
    )
    val overColor = sem.dangerText

    Canvas(
        modifier
            .fillMaxWidth()
            .height(if (pace != null || isOver) 14.dp else 8.dp)
    ) {
        val h = 8.dp.toPx()
        val top = (size.height - h) / 2f
        val w = size.width
        val r = CornerRadius(h / 2f)
        val trackPath = Path().apply { addRoundRect(RoundRect(0f, top, w, top + h, r)) }

        fun drawHatched(startX: Float, widthPx: Float, color: Color) {
            if (widthPx <= 0.5f) return
            drawRect(color.copy(alpha = 0.20f), Offset(startX, top), Size(widthPx, h))
            clipRect(startX, top, startX + widthPx, top + h) {
                val step = 4.5.dp.toPx()
                val stroke = 1.5.dp.toPx()
                var x = startX - h
                while (x < startX + widthPx) {
                    drawLine(color, Offset(x, top + h), Offset(x + h, top), stroke)
                    x += step
                }
            }
        }

        if (!isOver) {
            val s = safeSpent.coerceIn(0f, 1f)
            val sW = w * s
            val dW = w * safeDue.coerceIn(0f, (1f - s).coerceAtLeast(0f))
            clipPath(trackPath) {
                drawRect(track, Offset(0f, top), Size(w, h))
                if (sW > 0f) drawRect(animatedTone, Offset(0f, top), Size(sW, h))
                drawHatched(sW, dW, animatedTone)
            }
            if (pace != null) {
                val x = (w * animatedPace.coerceIn(0.01f, 0.99f))
                drawLine(tick, Offset(x, 0f), Offset(x, size.height), 2.dp.toPx(), cap = StrokeCap.Round)
            }
        } else {
            val scale = total.coerceAtMost(5f)
            val minBudgetX = w * 0.20f
            val maxBudgetX = (w - 4.dp.toPx()).coerceAtLeast(minBudgetX)
            val budgetX = (w * (1f / scale)).coerceIn(minBudgetX, maxBudgetX)
            val overWidth = (w - budgetX).coerceAtLeast(0f)
            val overTotal = (total - 1f).coerceAtLeast(0.0001f)

            val withinSpentW = budgetX * safeSpent.coerceAtMost(1f)
            val withinDueW = (budgetX - withinSpentW).coerceAtLeast(0f)

            val overSpentRatio = ((safeSpent - 1f).coerceAtLeast(0f) / overTotal).coerceIn(0f, 1f)
            val overSpentW = overWidth * overSpentRatio
            val overDueW = (overWidth - overSpentW).coerceAtLeast(0f)

            clipPath(trackPath) {
                drawRect(track, Offset(0f, top), Size(w, h))
                // 0% ~ 100% 预算内：主题色（实心已花 + 斜线待扣）
                if (withinSpentW > 0.5f) drawRect(withinColor, Offset(0f, top), Size(withinSpentW, h))
                drawHatched(withinSpentW, withinDueW, withinColor)
                // > 100% 超支段：白色基准线右侧按实际超支比例延伸红色条（实心已超 + 斜线待扣超支）
                if (overSpentW > 0.5f) drawRect(overColor, Offset(budgetX, top), Size(overSpentW, h))
                drawHatched(budgetX + overSpentW, overDueW, overColor)
            }
            // 白色竖线作为 100% 预算基准线
            drawLine(tick, Offset(budgetX, 0f), Offset(budgetX, size.height), 2.dp.toPx(), cap = StrokeCap.Round)
        }
    }
}

@Composable
fun HatchLegendSwatch(tone: Color = LocalLedgerColors.current.accent) {
    Canvas(
        Modifier
            .size(10.dp)
            .clip(RoundedCornerShape(3.dp))
    ) {
        drawRect(tone.copy(alpha = 0.18f))
        val step = 4.dp.toPx()
        val stroke = 1.4.dp.toPx()
        var x = -size.height
        while (x < size.width) {
            drawLine(tone, Offset(x, size.height), Offset(x + size.height, 0f), stroke)
            x += step
        }
    }
}

@Composable
fun EmptyLegendSwatch() {
    val sem = LocalLedgerColors.current
    Box(
        Modifier
            .size(10.dp)
            .clip(RoundedCornerShape(3.dp))
            .background(sem.subCardBg)
            .border(1.dp, sem.borderStrong, RoundedCornerShape(3.dp))
    )
}

/** 预付话费卡 6 格续航条（每格代表 1 个账单周期，最后一格按比例填充） */
@Composable
fun RunwayMeter(
    cycles: Float,
    modifier: Modifier = Modifier,
    cells: Int = 6,
    tone: Color = LocalLedgerColors.current.textSecondary
) {
    val track = LocalLedgerColors.current.subCardBg
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(3.dp)) {
        repeat(cells) { i ->
            val fill = (cycles - i).coerceIn(0f, 1f)
            Box(
                Modifier
                    .size(width = 20.dp, height = 6.dp)
                    .clip(RoundedCornerShape(2.dp))
                    .background(track)
            ) {
                if (fill > 0f) {
                    Box(
                        Modifier
                            .fillMaxWidth(fill)
                            .height(6.dp)
                            .background(tone)
                    )
                }
            }
        }
    }
}

/** 统一分组容器：16dp 圆角、0.75dp 极细描边、零阴影 */
@Composable
fun PulseGroupedSurface(
    modifier: Modifier = Modifier,
    borderColor: Color = LocalLedgerColors.current.border,
    content: @Composable ColumnScope.() -> Unit
) {
    val sem = LocalLedgerColors.current
    val shape = RoundedCornerShape(16.dp)
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(shape)
            .background(sem.cardBg)
            .border(BorderStroke(0.75.dp, borderColor), shape),
        content = content
    )
}

@Composable
fun PulseInsetDivider(start: Dp = 60.dp) {
    HorizontalDivider(
        modifier = Modifier.padding(start = start),
        thickness = 0.75.dp,
        color = LocalLedgerColors.current.divider
    )
}

@Composable
fun PulseDashedDivider(modifier: Modifier = Modifier) {
    val lineColor = LocalLedgerColors.current.divider
    Canvas(
        modifier
            .fillMaxWidth()
            .height(1.dp)
    ) {
        drawLine(
            color = lineColor,
            start = Offset(0f, 0f),
            end = Offset(size.width, 0f),
            strokeWidth = 1.dp.toPx(),
            pathEffect = PathEffect.dashPathEffect(floatArrayOf(3.dp.toPx(), 3.dp.toPx()))
        )
    }
}

enum class PulsePillTone { Neutral, Ok, Warn, Crit, Shared }

@Composable
fun PulseStatusPill(
    text: String,
    tone: PulsePillTone = PulsePillTone.Neutral,
    modifier: Modifier = Modifier
) {
    val sem = LocalLedgerColors.current
    val (bg, fg) = when (tone) {
        PulsePillTone.Neutral -> sem.subCardBg to sem.textSecondary
        PulsePillTone.Ok -> sem.successBg to sem.successText
        PulsePillTone.Warn -> sem.warnBg to sem.warnText
        PulsePillTone.Crit -> sem.dangerBg to sem.dangerText
        PulsePillTone.Shared -> sem.custodySoftBg to sem.custodyText
    }
    Box(
        modifier = modifier
            .height(22.dp)
            .clip(CircleShape)
            .background(bg)
            .padding(horizontal = 8.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(text = text, style = PulseType.caption, color = fg, maxLines = 1, softWrap = false)
    }
}

@Composable
fun PulseSectionHeader(
    title: String,
    modifier: Modifier = Modifier,
    kind: LedgerKind? = null,
    count: Int? = null,
    action: String? = null,
    onAction: () -> Unit = {}
) {
    val sem = LocalLedgerColors.current
    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(32.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (kind != null) {
            KindGlyph(kind = kind, color = sem.textSecondary, glyphSize = 12.dp)
            Spacer(Modifier.width(8.dp))
        }
        Text(text = title, style = PulseType.section, color = sem.textMuted, maxLines = 1, softWrap = false)
        if (count != null) {
            Spacer(Modifier.width(6.dp))
            Text(text = "$count", style = PulseType.section, color = sem.faint, maxLines = 1, softWrap = false)
        }
        Spacer(Modifier.weight(1f))
        if (action != null) {
            TextButton(
                onClick = onAction,
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                modifier = Modifier
                    .offset(x = 8.dp)
                    .height(32.dp)
            ) {
                Text(text = action, style = PulseType.tab, color = sem.accent, maxLines = 1, softWrap = false)
            }
        }
    }
}

/** 32dp 分类色块：独立 6 大类色盘 13% 浅底 + 单字精简徽标 */
@Composable
fun PulseCategoryTile(category: String, isIncome: Boolean = false) {
    val sem = LocalLedgerColors.current
    val tint = if (isIncome) sem.successText else categoryDotColor(category, sem.isDark)
    val badgeChar = if (isIncome) "收" else category.trim().take(1).ifEmpty { "账" }
    Box(
        modifier = Modifier
            .size(32.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(tint.copy(alpha = 0.13f)),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = badgeChar,
            style = PulseType.tab,
            color = tint,
            maxLines = 1,
            softWrap = false
        )
    }
}

/** 40dp 会员左列剩余天数：仅 ≤ 7 天着色，其余保持沉稳墨灰 */
@Composable
fun PulseDaysLeftColumn(days: Int, isExpired: Boolean = false) {
    val sem = LocalLedgerColors.current
    val color = when {
        isExpired || days <= 3 -> sem.dangerText
        days <= 7 -> sem.warnText
        else -> sem.textSecondary
    }
    Column(
        modifier = Modifier.width(40.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(
            text = if (isExpired) "过期" else "$days",
            style = if (isExpired) PulseType.label else PulseType.metric,
            color = color,
            maxLines = 1,
            softWrap = false
        )
        Text(
            text = if (isExpired) "${-days}天" else "天",
            style = PulseType.caption,
            color = sem.textMuted,
            maxLines = 1,
            softWrap = false
        )
    }
}

@Composable
fun PulseSegmentedToggle(
    options: List<String>,
    selected: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
    selectedColors: List<Color>? = null
) {
    val sem = LocalLedgerColors.current
    val density = LocalDensity.current
    val bounds = remember(options) { mutableStateMapOf<Int, Pair<Float, Float>>() }
    val targetBounds = bounds[selected]
    val thumbX by animateFloatAsState(
        targetValue = targetBounds?.first ?: 0f,
        animationSpec = PulseMotion.snappySpring(),
        label = "seg_thumb_x"
    )
    val thumbW by animateFloatAsState(
        targetValue = targetBounds?.second ?: 0f,
        animationSpec = PulseMotion.snappySpring(),
        label = "seg_thumb_w"
    )

    Box(
        modifier = modifier
            .clip(RoundedCornerShape(10.dp))
            .background(sem.subCardBg)
            .padding(2.dp)
    ) {
        if (targetBounds != null && thumbW > 1f) {
            Box(
                modifier = Modifier
                    .offset { IntOffset(thumbX.roundToInt(), 0) }
                    .width(with(density) { thumbW.toDp() })
                    .height(28.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(sem.cardBg)
                    .border(0.5.dp, sem.border.copy(alpha = 0.65f), RoundedCornerShape(8.dp))
            )
        }
        Row(
            horizontalArrangement = Arrangement.spacedBy(2.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            options.forEachIndexed { i, label ->
                val on = i == selected
                val activeFg = selectedColors?.getOrNull(i) ?: sem.textPrimary
                val labelColor by animateColorAsState(
                    targetValue = if (on) activeFg else sem.textMuted,
                    animationSpec = tween(durationMillis = 180),
                    label = "seg_label_color_$i"
                )
                Box(
                    modifier = Modifier
                        .height(28.dp)
                        .onGloballyPositioned { coords ->
                            val x = coords.positionInParent().x
                            val w = coords.size.width.toFloat()
                            val prev = bounds[i]
                            if (prev == null || abs(prev.first - x) > 0.5f || abs(prev.second - w) > 0.5f) {
                                bounds[i] = x to w
                            }
                        }
                        .clip(RoundedCornerShape(8.dp))
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null
                        ) { onSelect(i) }
                        .padding(horizontal = 10.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = label,
                        style = PulseType.tab,
                        color = labelColor,
                        maxLines = 1,
                        softWrap = false
                    )
                }
            }
        }
    }
}

/** 44dp 等宽下划线子导航栏：2dp 强调色弹簧滑动指示条内缩 12dp */
@Composable
fun PulseSubTabRow(
    tabs: List<Pair<String, Int?>>,
    selected: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier
) {
    val sem = LocalLedgerColors.current
    val safeCount = tabs.size.coerceAtLeast(1)
    val animatedIndex by animateFloatAsState(
        targetValue = selected.coerceIn(0, safeCount - 1).toFloat(),
        animationSpec = PulseMotion.interactiveSpring(),
        label = "subtab_indicator_idx"
    )
    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(sem.pageBg)
    ) {
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxWidth()
                .height(44.dp)
                .padding(horizontal = 8.dp)
        ) {
            val tabWidth = maxWidth / safeCount
            val indicatorInset = 12.dp.coerceAtMost((tabWidth - 20.dp).coerceAtLeast(4.dp) / 2f)
            val indicatorWidth = (tabWidth - indicatorInset * 2f).coerceAtLeast(16.dp)
            val indicatorOffset = tabWidth * animatedIndex + indicatorInset

            Row(modifier = Modifier.fillMaxWidth().height(44.dp)) {
                tabs.forEachIndexed { idx, (label, count) ->
                    val on = idx == selected
                    val textColor by animateColorAsState(
                        targetValue = if (on) sem.textPrimary else sem.textMuted,
                        animationSpec = tween(durationMillis = 180),
                        label = "subtab_color_$idx"
                    )
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .height(44.dp)
                            .clickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null
                            ) { onSelect(idx) },
                        contentAlignment = Alignment.Center
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Text(
                                text = label,
                                style = PulseType.tab,
                                color = textColor,
                                maxLines = 1,
                                softWrap = false,
                                overflow = TextOverflow.Ellipsis
                            )
                            if (count != null && count > 0) {
                                Text(
                                    text = "$count",
                                    style = PulseType.caption,
                                    color = sem.textMuted,
                                    maxLines = 1,
                                    softWrap = false
                                )
                            }
                        }
                    }
                }
            }

            Box(
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .offset(x = indicatorOffset)
                    .width(indicatorWidth)
                    .height(2.5.dp)
                    .clip(CircleShape)
                    .background(sem.accent)
            )
        }
        HorizontalDivider(thickness = 0.75.dp, color = sem.border)
    }
}
