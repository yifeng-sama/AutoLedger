package com.autoledger.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.PathMeasure
import android.graphics.RectF
import android.net.Uri
import android.util.Base64
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.scale
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asAndroidPath
import androidx.compose.ui.graphics.asComposePath
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.lerp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.zIndex
import com.autoledger.parser.SmartPickupDraft
import com.autoledger.parser.SmartScreenshotScene
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.chinese.ChineseTextRecognizerOptions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import kotlin.coroutines.resume
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * 统一视觉横行合并离线中文 OCR：
 * 将同一视觉横行内的商户名与右侧金额自动拼回一行，同时兼顾账本列表、银行短信、取件码与会员页截图。
 */
suspend fun recognizeScreenshotVisualLines(context: Context, uri: Uri): List<String> =
    suspendCancellableCoroutine { cont ->
        try {
            val image = InputImage.fromFilePath(context, uri)
            val recognizer = TextRecognition.getClient(ChineseTextRecognizerOptions.Builder().build())
            recognizer.process(image)
                .addOnSuccessListener { visionText ->
                    data class BoxLine(val centerY: Int, val left: Int, val height: Int, val text: String)
                    val allLines = visionText.textBlocks.flatMap { block ->
                        block.lines.mapNotNull { line ->
                            val txt = line.text.trim()
                            val box = line.boundingBox
                            if (txt.isBlank()) null
                            else BoxLine(
                                centerY = box?.centerY() ?: 0,
                                left = box?.left ?: 0,
                                height = (box?.height() ?: 28).coerceAtLeast(16),
                                text = txt
                            )
                        }
                    }.sortedWith(compareBy<BoxLine> { it.centerY }.thenBy { it.left })

                    val groupedRows = mutableListOf<MutableList<BoxLine>>()
                    for (ln in allLines) {
                        val lastRow = groupedRows.lastOrNull()
                        val ref = lastRow?.firstOrNull()
                        val threshold = if (ref != null) {
                            (maxOf(ref.height, ln.height) * 0.65f).toInt().coerceIn(18, 42)
                        } else {
                            24
                        }
                        if (lastRow != null && ref != null && abs(ln.centerY - ref.centerY) <= threshold) {
                            lastRow.add(ln)
                        } else {
                            groupedRows.add(mutableListOf(ln))
                        }
                    }

                    val mergedLines = groupedRows.map { row ->
                        row.sortedBy { it.left }.joinToString(" ") { it.text }
                    }
                    if (cont.isActive) cont.resume(mergedLines)
                }
                .addOnFailureListener {
                    if (cont.isActive) cont.resume(emptyList())
                }
        } catch (_: Exception) {
            if (cont.isActive) cont.resume(emptyList())
        }
    }

fun encodeImageUriToCompressedBase64(context: Context, uri: Uri): String {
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

/**
 * 截图上传卡片 → 顶部扫描横条 → Apple Pay 风格绿线成圆打勾 → 严格三段串行收尾（v3 拍板方案）：
 * - 卡片态：局部微柔聚焦，左侧缩略图保持上下蓝色扫描高光（无旋转蓝圈）；
 * - 横条态：贴顶位于 TopAppBar 下方专属槽位，完全不遮挡主页面，用户可自由上下滚动与切页；
 * - 完成态：底边绿线 C¹ 连续绕右下圆角卷成右侧同心正圆并勾出对勾轻弹；
 * - 收尾三段：5a 横条先独自上滑退进 TopAppBar 背后（让位槽纹丝不动） → 40ms 呼吸 → 5b 让位槽弹簧收起主页面归位 → 5c 回调弹出结果卡片。
 */
enum class ScreenshotMorphStage {
    IDLE,
    CARD_UPLOAD,
    BAR_SCANNING,
    SUCCESS,
    EXIT_BAR,
    COLLAPSE_SPACER
}

data class ScreenshotMorphState(
    val id: Long = 0L,
    val stage: ScreenshotMorphStage = ScreenshotMorphStage.IDLE,
    val imageUri: Uri? = null,
    val badge: String = "AI",
    val title: String = "",
    val subtitle: String = "",
    val doneTitle: String = "",
    val doneSubtitle: String = ""
)

private suspend fun decodeMiniThumbnail(context: Context, uri: Uri): ImageBitmap? = withContext(Dispatchers.IO) {
    try {
        val resolver = context.contentResolver
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        val maxSide = maxOf(bounds.outWidth, bounds.outHeight).coerceAtLeast(1)
        var sample = 1
        while (maxSide / (sample * 2) >= 160) sample *= 2
        val opts = BitmapFactory.Options().apply { inSampleSize = sample }
        val bmp = resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) }
        bmp?.asImageBitmap()
    } catch (_: Exception) {
        null
    }
}

/**
 * 顶部让位槽：在 BAR_SCANNING / SUCCESS / EXIT_BAR 期间严格锁死 66dp，
 * 直到横条彻底退进顶栏背后进入 COLLAPSE_SPACER 才以苹果弹簧顺滑缩至 0dp，杜绝任何重叠撞车。
 */
@Composable
fun ScreenshotMorphSlotSpacer(state: ScreenshotMorphState) {
    val targetHeight = when (state.stage) {
        ScreenshotMorphStage.BAR_SCANNING,
        ScreenshotMorphStage.SUCCESS,
        ScreenshotMorphStage.EXIT_BAR -> 66.dp
        ScreenshotMorphStage.IDLE,
        ScreenshotMorphStage.CARD_UPLOAD,
        ScreenshotMorphStage.COLLAPSE_SPACER -> 0.dp
    }
    val height by animateDpAsState(
        targetValue = targetHeight,
        animationSpec = spring(dampingRatio = 0.94f, stiffness = 340f),
        label = "morph_slot_spacer"
    )
    if (height > 0.5.dp) {
        Spacer(modifier = Modifier.fillMaxWidth().height(height))
    }
}

/**
 * 悬浮在 TopAppBar 下方主内容容器顶层的连贯形态动画覆盖层（父容器需 clipToBounds）。
 */
@Composable
fun ScreenshotMorphOverlay(
    state: ScreenshotMorphState,
    onCancel: () -> Unit,
    modifier: Modifier = Modifier
) {
    if (state.stage == ScreenshotMorphStage.IDLE) return

    val context = LocalContext.current
    val sem = LocalLedgerColors.current
    val density = LocalDensity.current

    val thumbBitmap by produceState<ImageBitmap?>(initialValue = null, key1 = state.imageUri) {
        value = state.imageUri?.let { decodeMiniThumbnail(context, it) }
    }

    // 实时读秒计时器（仅加载态累计）
    var elapsedSec by remember(state.id) { mutableIntStateOf(1) }
    LaunchedEffect(state.id, state.stage) {
        if (state.stage == ScreenshotMorphStage.CARD_UPLOAD || state.stage == ScreenshotMorphStage.BAR_SCANNING) {
            while (true) {
                delay(1000L)
                elapsedSec++
            }
        }
    }

    // 1. 卡片弹入弹簧
    val enterAnim = remember(state.id) { Animatable(0f) }
    LaunchedEffect(state.id) {
        enterAnim.snapTo(0f)
        enterAnim.animateTo(1f, animationSpec = spring(dampingRatio = 0.78f, stiffness = 380f))
    }

    // 2. 卡片 -> 顶部横条 Morph 弹簧（0 = 卡片态, 1 = 横条态）
    val isBarOrLater = state.stage != ScreenshotMorphStage.CARD_UPLOAD
    val morphProgress by animateFloatAsState(
        targetValue = if (isBarOrLater) 1f else 0f,
        animationSpec = PulseMotion.morphSpring(),
        label = "morph_card_to_bar"
    )
    val morphClamped = morphProgress.coerceIn(0f, 1f)

    // 3. 5a 横条独自上滑退进 TopAppBar 背后（临界阻尼干脆退出）
    val isExiting = state.stage == ScreenshotMorphStage.EXIT_BAR || state.stage == ScreenshotMorphStage.COLLAPSE_SPACER
    val exitProgress by animateFloatAsState(
        targetValue = if (isExiting) 1f else 0f,
        animationSpec = spring(dampingRatio = 0.98f, stiffness = 460f),
        label = "morph_bar_exit"
    )

    // 4. 局部柔焦背景层：仅在卡片态极轻呈现，一旦开始变形立即清零
    val scrimAlpha by animateFloatAsState(
        targetValue = if (state.stage == ScreenshotMorphStage.CARD_UPLOAD) {
            if (sem.isDark) 0.24f else 0.08f
        } else 0f,
        animationSpec = tween(durationMillis = 220),
        label = "morph_scrim_alpha"
    )

    // 5. 左侧缩略图：持续上下往返蓝色扫描高光（卡片态 + 横条态全程保持，成功态淡出）
    val infiniteTransition = rememberInfiniteTransition(label = "morph_scan")
    val scanYFrac by infiniteTransition.animateFloat(
        initialValue = -0.25f,
        targetValue = 1.15f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1550, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "scan_beam_yoyo"
    )
    val shimmerXFrac by infiniteTransition.animateFloat(
        initialValue = -0.55f,
        targetValue = 1.55f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1280, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "bar_shimmer_x"
    )

    val isSuccessPhase = state.stage == ScreenshotMorphStage.SUCCESS ||
        state.stage == ScreenshotMorphStage.EXIT_BAR ||
        state.stage == ScreenshotMorphStage.COLLAPSE_SPACER
    val scanBeamAlpha by animateFloatAsState(
        targetValue = if (isSuccessPhase) 0f else 1f,
        animationSpec = tween(durationMillis = 240),
        label = "scan_beam_fade"
    )

    // 6. Apple Pay 风格绿线成圆打勾动画通道
    val apHead = remember(state.id) { Animatable(0f) }
    val apTail = remember(state.id) { Animatable(0f) }
    val apCheck = remember(state.id) { Animatable(0f) }
    var apBounceScale by remember(state.id) { mutableFloatStateOf(1f) }

    LaunchedEffect(state.id, isSuccessPhase) {
        if (isSuccessPhase) {
            apHead.snapTo(0f)
            apTail.snapTo(0f)
            apCheck.snapTo(0f)
            apBounceScale = 1f
            launch {
                apHead.animateTo(1f, animationSpec = spring(dampingRatio = 0.96f, stiffness = 260f))
            }
            launch {
                delay(85L)
                apTail.animateTo(1f, animationSpec = spring(dampingRatio = 0.96f, stiffness = 240f))
            }
            launch {
                delay(370L)
                apCheck.animateTo(1f, animationSpec = spring(dampingRatio = 0.92f, stiffness = 420f))
            }
            launch {
                delay(460L)
                val startNs = System.nanoTime()
                while (true) {
                    val t = (System.nanoTime() - startNs) / 1_000_000_000.0
                    if (t > 0.65) {
                        apBounceScale = 1f
                        break
                    }
                    apBounceScale = (1.0 + exp(-9.5 * t) * sin(18.0 * t) * 0.14).toFloat()
                    delay(16L)
                }
            }
        }
    }

    BoxWithConstraints(
        modifier = modifier
            .fillMaxSize()
            .clipToBounds()
            .zIndex(20f)
    ) {
        // 卡片态极轻聚焦遮罩（不拦截点击，变形开始即清零）
        if (scrimAlpha > 0.005f) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = scrimAlpha))
            )
        }

        val barWidth = (maxWidth - 28.dp).coerceAtLeast(260.dp)
        val cardWidth = (maxWidth - 48.dp).coerceAtLeast(248.dp)
        val widthDp = lerp(cardWidth, barWidth, morphClamped)
        val heightDp = lerp(104.dp, 54.dp, morphClamped)
        val cornerDp = lerp(20.dp, 13.dp, morphClamped)

        val enterYDp = lerp(98.dp, 56.dp, enterAnim.value.coerceIn(0f, 1.15f))
        val restingYDp = lerp(enterYDp, 6.dp, morphProgress)
        val finalYDp = restingYDp - (72.dp * exitProgress)
        val scaleVal = 0.88f + 0.12f * enterAnim.value.coerceIn(0f, 1.05f)
        val cardAlpha = (enterAnim.value * 2.2f).coerceIn(0f, 1f) *
            (1f - ((exitProgress - 0.65f) / 0.35f).coerceIn(0f, 1f))

        if (cardAlpha > 0.01f) {
            val shape = RoundedCornerShape(cornerDp)
            Box(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .offset {
                        IntOffset(0, with(density) { finalYDp.roundToPx() })
                    }
                    .width(widthDp)
                    .height(heightDp)
                    .graphicsLayer {
                        scaleX = scaleVal
                        scaleY = scaleVal
                        alpha = cardAlpha
                    }
                    .shadow(
                        elevation = lerp(14.dp, 3.dp, morphClamped),
                        shape = shape,
                        ambientColor = Color.Black.copy(alpha = 0.14f),
                        spotColor = Color.Black.copy(alpha = 0.14f)
                    )
                    .clip(shape)
                    .background(sem.cardBg)
                    .border(BorderStroke(0.75.dp, sem.borderStrong), shape)
            ) {
                val hPad = lerp(14.dp, 11.dp, morphClamped)
                val vPad = lerp(12.dp, 8.dp, morphClamped)
                val gap = lerp(11.dp, 10.dp, morphClamped)
                val thumbW = lerp(48.dp, 32.dp, morphClamped)
                val thumbH = lerp(64.dp, 32.dp, morphClamped)
                val thumbR = lerp(10.dp, 8.dp, morphClamped)

                Row(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(horizontal = hPad, vertical = vPad),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(gap)
                ) {
                    // 左侧缩略图：保持持续上下蓝色扫描高光（无旋转蓝圈）
                    Box(
                        modifier = Modifier
                            .width(thumbW)
                            .height(thumbH)
                            .clip(RoundedCornerShape(thumbR))
                            .background(sem.selectedBg)
                            .border(0.75.dp, sem.accent.copy(alpha = 0.28f), RoundedCornerShape(thumbR)),
                        contentAlignment = Alignment.Center
                    ) {
                        if (thumbBitmap != null) {
                            Image(
                                bitmap = thumbBitmap!!,
                                contentDescription = null,
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.fillMaxSize()
                            )
                        } else {
                            Text(
                                text = state.badge,
                                style = PulseType.caption,
                                fontWeight = FontWeight.Bold,
                                color = sem.accent,
                                maxLines = 1,
                                softWrap = false
                            )
                        }
                        if (scanBeamAlpha > 0.02f) {
                            Canvas(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .alpha(scanBeamAlpha)
                            ) {
                                val beamH = (size.height * 0.42f).coerceAtLeast(10.dp.toPx())
                                val topY = size.height * scanYFrac - beamH * 0.5f
                                drawRect(
                                    brush = Brush.verticalGradient(
                                        colors = listOf(
                                            Color.Transparent,
                                            sem.accent.copy(alpha = 0.55f),
                                            sem.accent.copy(alpha = 0.92f),
                                            sem.accent.copy(alpha = 0.55f),
                                            Color.Transparent
                                        ),
                                        startY = topY,
                                        endY = topY + beamH
                                    ),
                                    topLeft = Offset(0f, topY),
                                    size = Size(size.width, beamH)
                                )
                            }
                        }
                    }

                    // 中间文字区：最大化宽度，严格单行省略不折行
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        val displayTitle = if (isSuccessPhase && state.doneTitle.isNotBlank()) {
                            state.doneTitle
                        } else {
                            state.title.ifBlank { "正在智能识别截图..." }
                        }
                        val displaySub = when {
                            isSuccessPhase && state.doneSubtitle.isNotBlank() -> state.doneSubtitle
                            state.stage == ScreenshotMorphStage.CARD_UPLOAD -> state.subtitle.ifBlank { "本机 OCR 扫字并准备上传..." }
                            else -> "${state.subtitle.ifBlank { "DeepSeek 分析中" }} · ${elapsedSec}s"
                        }
                        Text(
                            text = displayTitle,
                            style = PulseType.label,
                            fontWeight = FontWeight.SemiBold,
                            color = sem.textPrimary,
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = displaySub,
                            style = PulseType.caption,
                            color = if (isSuccessPhase) sem.successText else sem.textMuted,
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis
                        )
                    }

                    // 右侧槽位：加载期仅放轻巧单行「取消」，成功态平滑淡出让位给同心绿圆对勾（无三点指示器）
                    val rightSlotW = lerp(0.dp, 40.dp, ((morphClamped - 0.45f) / 0.55f).coerceIn(0f, 1f))
                    val cancelAlpha = ((morphClamped - 0.55f) / 0.45f).coerceIn(0f, 1f) * if (isSuccessPhase) 0f else 1f
                    if (rightSlotW > 1.dp) {
                        Box(
                            modifier = Modifier
                                .width(rightSlotW)
                                .height(32.dp),
                            contentAlignment = Alignment.CenterEnd
                        ) {
                            if (cancelAlpha > 0.05f) {
                                Text(
                                    text = "取消",
                                    style = PulseType.caption,
                                    fontWeight = FontWeight.Medium,
                                    color = sem.textSecondary,
                                    maxLines = 1,
                                    softWrap = false,
                                    modifier = Modifier
                                        .alpha(cancelAlpha)
                                        .clip(RoundedCornerShape(6.dp))
                                        .clickable(onClick = onCancel)
                                        .padding(horizontal = 4.dp, vertical = 4.dp)
                                )
                            }
                        }
                    }
                }

                // 横条加载态底边流动蓝光
                val trackAlpha = ((morphClamped - 0.45f) / 0.55f).coerceIn(0f, 1f) * if (isSuccessPhase) 0f else 1f
                if (trackAlpha > 0.02f) {
                    Canvas(
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .fillMaxWidth()
                            .height(2.5.dp)
                            .alpha(trackAlpha)
                    ) {
                        drawRect(color = sem.subCardBg)
                        val runnerW = size.width * 0.36f
                        val startX = size.width * shimmerXFrac
                        drawRect(
                            brush = Brush.horizontalGradient(
                                colors = listOf(Color.Transparent, sem.accent, Color.Transparent),
                                startX = startX,
                                endX = startX + runnerW
                            ),
                            topLeft = Offset(startX, 0f),
                            size = Size(runnerW, size.height)
                        )
                    }
                }

                // 幕 4：Apple Pay 风格 C¹ 连续绿线 → 同心正圆 → 一笔勾出对勾 + 圆心阻尼轻弹
                if (isSuccessPhase) {
                    val okColor = sem.successText
                    val okFill = sem.successBg
                    Canvas(modifier = Modifier.fillMaxSize()) {
                        val w = size.width
                        val h = size.height
                        val r = 11.dp.toPx()
                        val cx = w - 24.dp.toPx()
                        val cy = h / 2f
                        val strokePx = 2.4.dp.toPx()
                        val bottomY = h - strokePx * 0.55f

                        val fullPath = android.graphics.Path().apply {
                            moveTo(0f, bottomY)
                            val cornerStartX = (cx - 1.dp.toPx()).coerceAtLeast(0f)
                            val rightApexX = cx + r
                            lineTo(cornerStartX, bottomY)
                            val turnEndY = (bottomY - r).coerceAtLeast(cy)
                            quadTo(rightApexX, bottomY, rightApexX, turnEndY)
                            if (turnEndY > cy + 0.5f) {
                                lineTo(rightApexX, cy)
                            }
                            val oval = RectF(cx - r, cy - r, cx + r, cy + r)
                            arcTo(oval, 0f, -180f, false)
                            arcTo(oval, 180f, -180f, false)
                        }

                        val pm = PathMeasure(fullPath, false)
                        val totalLen = pm.length
                        val circleLen = (2.0 * PI * r).toFloat()
                        val leadInLen = (totalLen - circleLen).coerceAtLeast(0f)
                        val headDist = totalLen * apHead.value.coerceIn(0f, 1f)
                        val tailDist = leadInLen * apTail.value.coerceIn(0f, 1f)

                        scale(scaleX = apBounceScale, scaleY = apBounceScale, pivot = Offset(cx, cy)) {
                            // 淡绿圆底
                            val fillAlpha = ((apTail.value - 0.70f) / 0.30f).coerceIn(0f, 1f)
                            if (fillAlpha > 0.01f) {
                                drawCircle(
                                    color = okFill.copy(alpha = fillAlpha),
                                    radius = r,
                                    center = Offset(cx, cy)
                                )
                            }

                            // 绿线推进并收卷为正圆
                            if (headDist > tailDist + 0.5f) {
                                val seg = android.graphics.Path()
                                pm.getSegment(tailDist, headDist, seg, true)
                                drawPath(
                                    path = seg.asComposePath(),
                                    color = okColor,
                                    style = Stroke(
                                        width = strokePx,
                                        cap = StrokeCap.Round,
                                        join = StrokeJoin.Round
                                    )
                                )
                            }

                            // 圆心居中对勾一笔勾画
                            val ckP = apCheck.value.coerceIn(0f, 1f)
                            if (ckP > 0.02f) {
                                val ckFull = android.graphics.Path().apply {
                                    moveTo(cx - 4.4.dp.toPx(), cy + 0.3.dp.toPx())
                                    lineTo(cx - 1.2.dp.toPx(), cy + 3.5.dp.toPx())
                                    lineTo(cx + 4.9.dp.toPx(), cy - 3.3.dp.toPx())
                                }
                                val ckPm = PathMeasure(ckFull, false)
                                val ckSeg = android.graphics.Path()
                                ckPm.getSegment(0f, ckPm.length * ckP, ckSeg, true)
                                drawPath(
                                    path = ckSeg.asComposePath(),
                                    color = okColor,
                                    style = Stroke(
                                        width = 2.3.dp.toPx(),
                                        cap = StrokeCap.Round,
                                        join = StrokeJoin.Round
                                    )
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

/**
 * 醒目的 DeepSeek 识别动态加载弹窗（兼容备用）
 */
@Composable
fun DeepSeekLoadingDialog(
    title: String,
    stageDetail: String,
    activeStepIndex: Int, // 0, 1, 2
    steps: List<String> = listOf("本机离线 OCR 扫字", "DeepSeek 视觉分析与分类", "核对价格与整理结果"),
    engineBadge: String = "DeepSeek AI",
    onCancel: (() -> Unit)? = null
) {
    val sem = LocalLedgerColors.current
    var elapsedSec by remember { mutableIntStateOf(0) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(1000L)
            elapsedSec++
        }
    }

    val pulseTransition = rememberInfiniteTransition(label = "ds_pulse")
    val haloScale by pulseTransition.animateFloat(
        initialValue = 0.92f,
        targetValue = 1.18f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1000, easing = LinearEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "ds_halo_scale"
    )
    val haloAlpha by pulseTransition.animateFloat(
        initialValue = 0.26f,
        targetValue = 0.08f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1000, easing = LinearEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "ds_halo_alpha"
    )

    Dialog(
        onDismissRequest = { /* 加载中禁止误触背景关闭，可点下方取消 */ },
        properties = DialogProperties(dismissOnBackPress = onCancel != null, dismissOnClickOutside = false)
    ) {
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(20.dp),
            color = sem.cardBg,
            border = BorderStroke(0.75.dp, sem.borderStrong)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 20.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                // 呼吸脉冲圆环 + 旋转进度条
                Box(
                    modifier = Modifier.size(62.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Box(
                        modifier = Modifier
                            .size(56.dp)
                            .scale(haloScale)
                            .clip(CircleShape)
                            .background(sem.accent.copy(alpha = haloAlpha))
                    )
                    CircularProgressIndicator(
                        modifier = Modifier.size(40.dp),
                        color = sem.accent,
                        trackColor = sem.subCardBg,
                        strokeWidth = 3.2.dp
                    )
                }

                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = title,
                            style = PulseType.titleSmall,
                            color = sem.textPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Text(
                        text = stageDetail,
                        style = PulseType.meta,
                        color = sem.textSecondary,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                LinearProgressIndicator(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(4.dp)
                        .clip(CircleShape),
                    color = sem.accent,
                    trackColor = sem.subCardBg
                )

                // 分阶段进度清单
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(sem.subCardBg)
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    steps.forEachIndexed { idx, label ->
                        val isDone = idx < activeStepIndex
                        val isCurrent = idx == activeStepIndex
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            when {
                                isDone -> {
                                    Box(
                                        modifier = Modifier
                                            .size(16.dp)
                                            .clip(CircleShape)
                                            .background(sem.successBg),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.Check,
                                            contentDescription = null,
                                            tint = sem.successText,
                                            modifier = Modifier.size(11.dp)
                                        )
                                    }
                                }
                                isCurrent -> {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(15.dp),
                                        color = sem.accent,
                                        strokeWidth = 2.dp
                                    )
                                }
                                else -> {
                                    Box(
                                        modifier = Modifier
                                            .size(14.dp)
                                            .clip(CircleShape)
                                            .border(1.dp, sem.borderStrong, CircleShape)
                                    )
                                }
                            }
                            Text(
                                text = label,
                                style = PulseType.label,
                                fontWeight = if (isCurrent) FontWeight.SemiBold else FontWeight.Medium,
                                color = when {
                                    isDone -> sem.successText
                                    isCurrent -> sem.textPrimary
                                    else -> sem.textMuted
                                },
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f)
                            )
                            if (isCurrent) {
                                Text(
                                    text = "进行中",
                                    style = PulseType.caption,
                                    color = sem.accent,
                                    maxLines = 1,
                                    softWrap = false
                                )
                            }
                        }
                    }
                }

                // 底部引擎徽章 + 实时读秒 + 取消按钮
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    val timingHint = if (elapsedSec >= 8) {
                        "$engineBadge 深度解析中 · 已耗时 ${elapsedSec}s"
                    } else {
                        "$engineBadge 加载中 · 已耗时 ${elapsedSec}s"
                    }
                    Text(
                        text = timingHint,
                        style = PulseType.caption,
                        color = sem.textMuted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    if (onCancel != null) {
                        Spacer(Modifier.width(8.dp))
                        TextButton(onClick = onCancel) {
                            Text("取消", style = PulseType.tab, color = sem.textSecondary)
                        }
                    }
                }
            }
        }
    }
}

/**
 * 嵌入弹窗内联使用的 DeepSeek 动态加载横幅（用于历史账本多图导入等全屏弹窗内部）
 */
@Composable
fun InlineDeepSeekLoadingBanner(
    progressText: String,
    isAiActive: Boolean,
    modifier: Modifier = Modifier
) {
    val sem = LocalLedgerColors.current
    var elapsedSec by remember(progressText, isAiActive) { mutableIntStateOf(0) }
    LaunchedEffect(progressText, isAiActive) {
        while (true) {
            delay(1000L)
            elapsedSec++
        }
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(if (isAiActive) sem.selectedBg else sem.cardBg)
            .border(
                BorderStroke(0.75.dp, if (isAiActive) sem.accent.copy(alpha = 0.35f) else sem.border),
                RoundedCornerShape(12.dp)
            )
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            CircularProgressIndicator(
                modifier = Modifier.size(18.dp),
                color = sem.accent,
                strokeWidth = 2.2.dp
            )
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = progressText.ifBlank { "正在识别处理中..." },
                    style = PulseType.label,
                    fontWeight = FontWeight.SemiBold,
                    color = if (isAiActive) sem.onAccentContainer else sem.textPrimary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = if (isAiActive) {
                        "DeepSeek 正在加载分析 · 已等待 ${elapsedSec}s（通常需 3~15 秒）"
                    } else {
                        "正在处理 · 已等待 ${elapsedSec}s"
                    },
                    style = PulseType.caption,
                    color = sem.textMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        LinearProgressIndicator(
            modifier = Modifier
                .fillMaxWidth()
                .height(3.dp)
                .clip(CircleShape),
            color = sem.accent,
            trackColor = sem.subCardBg
        )
    }
}

/**
 * 分享截图识别结果顶部的「类型提示 + 一键切换纠偏条」：
 * 若截图类型本身存在歧义，点一下即可把同一张截图无缝切到其它目标类型，零重复选图。
 */
@Composable
fun SmartSceneSwitchBar(
    currentScene: SmartScreenshotScene,
    reason: String,
    recognizedBy: String,
    onSwitchScene: (SmartScreenshotScene) -> Unit
) {
    val sem = LocalLedgerColors.current
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(sem.selectedBg)
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Text(
            text = "已自动识别为「${currentScene.label}」",
            style = PulseType.label,
            fontWeight = FontWeight.SemiBold,
            color = sem.onAccentContainer,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis
        )
        if (reason.isNotBlank()) {
            Text(
                text = reason,
                style = PulseType.caption,
                color = sem.textSecondary,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Text(
                text = "切换类型:",
                style = PulseType.caption,
                color = sem.textMuted,
                maxLines = 1,
                softWrap = false
            )
            val targets = listOf(
                SmartScreenshotScene.SINGLE_TX to "单笔记账",
                SmartScreenshotScene.LEDGER_BILLS to "多笔账本",
                SmartScreenshotScene.PICKUP_SMS to "取件码",
                SmartScreenshotScene.SUBSCRIPTION to "会员订阅"
            )
            targets.forEach { (scene, shortLabel) ->
                val isCur = scene == currentScene
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(7.dp))
                        .background(if (isCur) sem.accent else sem.cardBg)
                        .clickable(enabled = !isCur) { onSwitchScene(scene) }
                        .padding(horizontal = 8.dp, vertical = 4.dp)
                ) {
                    Text(
                        text = shortLabel,
                        style = PulseType.caption,
                        color = if (isCur) sem.onAccent else sem.textPrimary,
                        maxLines = 1,
                        softWrap = false
                    )
                }
            }
        }
    }
}

/**
 * 单张取件短信截图命中多个取件码时的批量确认弹窗（一键全部记住并上超级岛/胶囊）
 */
@Composable
fun MultiPickupCodeConfirmDialog(
    items: List<SmartPickupDraft>,
    headerBanner: (@Composable () -> Unit)? = null,
    onDismiss: () -> Unit,
    onConfirmSelected: (List<SmartPickupDraft>) -> Unit
) {
    val sem = LocalLedgerColors.current
    val checkedStates = remember(items) {
        mutableStateListOf<Boolean>().apply { repeat(items.size) { add(true) } }
    }
    val selectedCount = checkedStates.count { it }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text("发现 ${items.size} 个快递取件码", style = PulseType.titleSmall)
        },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                headerBanner?.invoke()
                Text(
                    text = "勾选需要记住的包裹，保存后将置顶在首页并同步至云端与状态栏胶囊。",
                    style = PulseType.meta,
                    color = sem.textMuted
                )
                PulseGroupedSurface {
                    items.forEachIndexed { idx, p ->
                        if (idx > 0) HorizontalDivider(thickness = 0.75.dp, color = sem.divider)
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { checkedStates[idx] = !checkedStates[idx] }
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Checkbox(
                                checked = checkedStates.getOrElse(idx) { true },
                                onCheckedChange = { checkedStates[idx] = it }
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = p.code,
                                    style = PulseType.titleSmall,
                                    fontWeight = FontWeight.Bold,
                                    color = sem.textPrimary
                                )
                                val loc = listOf(p.station, p.carrier)
                                    .filter { it.isNotBlank() }
                                    .distinct()
                                    .joinToString(" · ")
                                    .ifBlank { "快递驿站" }
                                Text(
                                    text = loc,
                                    style = PulseType.meta,
                                    color = sem.textMuted,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(
                enabled = selectedCount > 0,
                onClick = {
                    val chosen = items.filterIndexed { idx, _ -> checkedStates.getOrElse(idx) { false } }
                    onConfirmSelected(chosen)
                }
            ) {
                Text("记住这 $selectedCount 个取件码")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        }
    )
}
