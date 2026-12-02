package com.autoledger.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.core.SpringSpec
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp

/**
 * AutoLedger 统一苹果阻尼谐振弹簧动效规范：
 * - 交互控件（滑块、按钮微弹、环形图聚焦、日历选日）：SnappySpring（轻微回弹）
 * - 导航与方向性切页（子导航下划线、切月、顶栏形变）：InteractiveSpring
 * - 数值与进度条形变（Hero 滚轮、预算条、构成色带）：SmoothSpring
 * - 手风琴展开与让位槽回位：LayoutSpring（近临界阻尼，丝滑不晃动）
 */
object PulseMotion {
    fun <T> snappySpring(): SpringSpec<T> = spring(
        dampingRatio = 0.78f,
        stiffness = 480f
    )

    fun <T> interactiveSpring(): SpringSpec<T> = spring(
        dampingRatio = 0.84f,
        stiffness = 380f
    )

    fun <T> smoothSpring(): SpringSpec<T> = spring(
        dampingRatio = 0.90f,
        stiffness = 320f
    )

    fun <T> layoutSpring(): SpringSpec<T> = spring(
        dampingRatio = 0.93f,
        stiffness = 360f
    )

    fun <T> morphSpring(): SpringSpec<T> = spring(
        dampingRatio = 0.86f,
        stiffness = 300f
    )

    fun directionalSlide(forward: Boolean, fraction: Float = 0.08f): ContentTransform {
        val dir = if (forward) 1 else -1
        val slideSpec = spring<IntOffset>(dampingRatio = 0.86f, stiffness = 400f)
        val enter = slideInHorizontally(animationSpec = slideSpec) { (it * fraction * dir).toInt() } +
            fadeIn(animationSpec = tween(durationMillis = 190))
        val exit = slideOutHorizontally(animationSpec = slideSpec) { (-it * fraction * dir).toInt() } +
            fadeOut(animationSpec = tween(durationMillis = 135))
        return enter togetherWith exit
    }

    fun subtleCrossfade(): ContentTransform {
        return fadeIn(animationSpec = tween(durationMillis = 200)) togetherWith
            fadeOut(animationSpec = tween(durationMillis = 130))
    }
}

/**
 * 苹果临界阻尼手风琴展开/收起容器：严格裁切边界、零遮罩错位、不乱晃。
 */
@Composable
fun PulseExpandableContent(
    visible: Boolean,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit
) {
    AnimatedVisibility(
        visible = visible,
        modifier = modifier
            .fillMaxWidth()
            .clipToBounds(),
        enter = expandVertically(
            animationSpec = spring<IntSize>(dampingRatio = 0.93f, stiffness = 360f),
            expandFrom = Alignment.Top
        ) + fadeIn(animationSpec = tween(durationMillis = 180)),
        exit = shrinkVertically(
            animationSpec = spring<IntSize>(dampingRatio = 0.96f, stiffness = 420f),
            shrinkTowards = Alignment.Top
        ) + fadeOut(animationSpec = tween(durationMillis = 120))
    ) {
        Column(modifier = Modifier.fillMaxWidth(), content = content)
    }
}

/**
 * 连续 180° 弹簧旋角箭头：替代硬切 KeyboardArrowUp / KeyboardArrowDown。
 */
@Composable
fun PulseRotatingChevron(
    expanded: Boolean,
    modifier: Modifier = Modifier,
    tint: Color = LocalLedgerColors.current.textMuted,
    size: Dp = 18.dp
) {
    val rotation by animateFloatAsState(
        targetValue = if (expanded) 180f else 0f,
        animationSpec = PulseMotion.interactiveSpring(),
        label = "pulse_chevron_rot"
    )
    Icon(
        imageVector = Icons.Default.KeyboardArrowDown,
        contentDescription = null,
        tint = tint,
        modifier = modifier
            .size(size)
            .graphicsLayer { rotationZ = rotation }
    )
}
