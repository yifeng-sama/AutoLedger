package com.autoledger.ui

import android.app.Activity
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat

/**
 * 5 套主题强调色预设（保留既有 key 兼容老配置），
 * 严格遵循「强调色仅用于交互、不与语义状态色冲突」原则。
 */
data class AccentPreset(
    val key: String,
    val label: String,
    val lightPrimary: Color,
    val darkPrimary: Color,
    val onLightPrimary: Color,
    val onDarkPrimary: Color,
    val heroCardLight: Color,
    val heroCardDark: Color,
    val softLight: Color,
    val softDark: Color,
    val onSoftLight: Color,
    val onSoftDark: Color
)

val ACCENT_PRESETS = listOf(
    AccentPreset(
        key = "blue", label = "海洋蓝",
        lightPrimary = Color(0xFF2457D6), darkPrimary = Color(0xFF7DA7FF),
        onLightPrimary = Color(0xFFFFFFFF), onDarkPrimary = Color(0xFF0A1633),
        heroCardLight = Color(0xFF1B43A6), heroCardDark = Color(0xFF1A2541),
        softLight = Color(0xFFE8EEFC), softDark = Color(0xFF1A2541),
        onSoftLight = Color(0xFF1B43A6), onSoftDark = Color(0xFFC0D3FF)
    ),
    AccentPreset(
        key = "green", label = "翡翠绿",
        lightPrimary = Color(0xFF08795D), darkPrimary = Color(0xFF4FCFA5),
        onLightPrimary = Color(0xFFFFFFFF), onDarkPrimary = Color(0xFF032319),
        heroCardLight = Color(0xFF065B46), heroCardDark = Color(0xFF11291F),
        softLight = Color(0xFFE1F2EB), softDark = Color(0xFF11291F),
        onSoftLight = Color(0xFF065B46), onSoftDark = Color(0xFFA8EAD2)
    ),
    AccentPreset(
        key = "purple", label = "紫罗兰",
        lightPrimary = Color(0xFF6940CF), darkPrimary = Color(0xFFAB8DFF),
        onLightPrimary = Color(0xFFFFFFFF), onDarkPrimary = Color(0xFF190E3C),
        heroCardLight = Color(0xFF4E2FA4), heroCardDark = Color(0xFF251C3F),
        softLight = Color(0xFFEEE9FB), softDark = Color(0xFF251C3F),
        onSoftLight = Color(0xFF4E2FA4), onSoftDark = Color(0xFFD7CBFF)
    ),
    AccentPreset(
        key = "orange", label = "暖琥珀",
        lightPrimary = Color(0xFFB15507), darkPrimary = Color(0xFFF1AD53),
        onLightPrimary = Color(0xFFFFFFFF), onDarkPrimary = Color(0xFF2A1702),
        heroCardLight = Color(0xFF844003), heroCardDark = Color(0xFF2D2112),
        softLight = Color(0xFFFAEDDD), softDark = Color(0xFF2D2112),
        onSoftLight = Color(0xFF844003), onSoftDark = Color(0xFFF7D7A6)
    ),
    AccentPreset(
        key = "rose", label = "玫瑰红",
        lightPrimary = Color(0xFFC22A5A), darkPrimary = Color(0xFFFF85A7),
        onLightPrimary = Color(0xFFFFFFFF), onDarkPrimary = Color(0xFF3A0919),
        heroCardLight = Color(0xFF9A1F47), heroCardDark = Color(0xFF371A25),
        softLight = Color(0xFFFBE7ED), softDark = Color(0xFF371A25),
        onSoftLight = Color(0xFF9A1F47), onSoftDark = Color(0xFFFFC5D5)
    )
)

/** 等宽数字排版样式，保证金额、百分比、日期在垂直列中严格对齐 */
val TabularNumStyle = TextStyle(fontFeatureSettings = "tnum")

private val CenteredLines = LineHeightStyle(
    alignment = LineHeightStyle.Alignment.Center,
    trim = LineHeightStyle.Trim.None
)

private fun pulseTextStyle(
    sizeSp: Int,
    lineSp: Int,
    weight: FontWeight,
    trackingEm: Float = 0f,
    family: FontFamily = FontFamily.SansSerif
) = TextStyle(
    fontFamily = family,
    fontSize = sizeSp.sp,
    lineHeight = lineSp.sp,
    fontWeight = weight,
    letterSpacing = trackingEm.em,
    fontFeatureSettings = "tnum",
    lineHeightStyle = CenteredLines
)

/**
 * 固定字阶体系：36 / 24 / 20 / 17 / 16 / 15 / 14 / 13 / 12 / 11sp，
 * 仅 3 种字重（Normal / Medium / SemiBold），字号承接层级，全量 tnum。
 */
@Immutable
object PulseType {
    val amountHero = pulseTextStyle(36, 40, FontWeight.SemiBold, -0.02f)
    val amountLarge = pulseTextStyle(24, 30, FontWeight.SemiBold, -0.01f)
    val title = pulseTextStyle(20, 26, FontWeight.SemiBold, -0.01f)
    val metric = pulseTextStyle(17, 22, FontWeight.SemiBold, -0.005f)
    val titleSmall = pulseTextStyle(16, 22, FontWeight.SemiBold)
    val rowTitle = pulseTextStyle(15, 20, FontWeight.Medium)
    val rowAmount = pulseTextStyle(15, 20, FontWeight.Medium)
    val body = pulseTextStyle(14, 20, FontWeight.Normal)
    val button = pulseTextStyle(14, 20, FontWeight.SemiBold)
    val meta = pulseTextStyle(13, 18, FontWeight.Normal)
    val tab = pulseTextStyle(13, 18, FontWeight.SemiBold)
    val label = pulseTextStyle(12, 16, FontWeight.Medium, 0.01f)
    val section = pulseTextStyle(12, 16, FontWeight.SemiBold, 0.06f)
    val caption = pulseTextStyle(11, 14, FontWeight.Medium, 0.02f)
    val mono = pulseTextStyle(12, 17, FontWeight.Normal, 0f, FontFamily.Monospace)
}

@Immutable
data class LedgerSemanticColors(
    val isDark: Boolean,
    val pageBg: Color,
    val cardBg: Color,
    val raisedBg: Color,
    val subCardBg: Color,
    val textPrimary: Color,
    val textSecondary: Color,
    val textMuted: Color,
    val faint: Color,
    val border: Color,
    val borderStrong: Color,
    val divider: Color,
    val inverseBg: Color,
    val onInverse: Color,
    val accent: Color,
    val onAccent: Color,
    val onAccentContainer: Color,
    val heroCardBg: Color,
    val custodyCardBg: Color,
    val custodyText: Color,
    val custodySoftBg: Color,
    val tagBg: Color,
    val tagText: Color,
    val selectedBg: Color,
    val prechargeBg: Color,
    val prechargeAccent: Color,
    val warnBg: Color,
    val warnText: Color,
    val dangerBg: Color,
    val dangerText: Color,
    val onDanger: Color,
    val successBg: Color,
    val successText: Color
)

val LocalLedgerColors = staticCompositionLocalOf {
    buildLedgerSemanticColors(isDark = false, accentKey = "blue")
}

/** 全局一键隐私隐藏金额状态：开启时全应用金额脱敏为 ¥**** */
val LocalPrivacyHideAmounts = staticCompositionLocalOf { false }

fun buildLedgerSemanticColors(isDark: Boolean, accentKey: String): LedgerSemanticColors {
    val preset = ACCENT_PRESETS.firstOrNull { it.key == accentKey } ?: ACCENT_PRESETS.first()

    // 基准语义色
    var crit = if (isDark) Color(0xFFF07B6D) else Color(0xFFC2392B)
    var critBg = if (isDark) Color(0xFF2C1715) else Color(0xFFFBECEA)
    val onCrit = if (isDark) Color(0xFF2A0B07) else Color(0xFFFFFFFF)
    var warn = if (isDark) Color(0xFFE2A64A) else Color(0xFF9A5B06)
    var warnBg = if (isDark) Color(0xFF2A2011) else Color(0xFFFAF1E2)
    var ok = if (isDark) Color(0xFF63C08C) else Color(0xFF2B7649)
    var okBg = if (isDark) Color(0xFF13261B) else Color(0xFFE6F2EA)
    var shared = if (isDark) Color(0xFFA994F4) else Color(0xFF6A4FC6)
    var sharedBg = if (isDark) Color(0xFF231D39) else Color(0xFFEFEBFA)

    // 防冲突语义色移表（semanticFor）：当主题色邻近某语义色相时自动错开
    when (preset.key) {
        "green" -> {
            ok = if (isDark) Color(0xFFB4CF68) else Color(0xFF5B7A1C)
            okBg = if (isDark) Color(0xFF1F2712) else Color(0xFFEEF3E0)
        }
        "orange" -> {
            warn = if (isDark) Color(0xFFD9C350) else Color(0xFF846A00)
            warnBg = if (isDark) Color(0xFF262210) else Color(0xFFF5EFD5)
        }
        "rose" -> {
            crit = if (isDark) Color(0xFFF28B66) else Color(0xFFB5401C)
            critBg = if (isDark) Color(0xFF2C1A12) else Color(0xFFFBEDE7)
        }
        "purple" -> {
            shared = if (isDark) Color(0xFF5EC5CE) else Color(0xFF0D7B85)
            sharedBg = if (isDark) Color(0xFF10282B) else Color(0xFFE0F1F2)
        }
    }

    return if (isDark) {
        LedgerSemanticColors(
            isDark = true,
            pageBg = Color(0xFF0E1014),
            cardBg = Color(0xFF171A20),
            raisedBg = Color(0xFF1F232A),
            subCardBg = Color(0xFF0B0D10),
            textPrimary = Color(0xFFECEEF1),
            textSecondary = Color(0xFFB9BFC8),
            textMuted = Color(0xFF8C939E),
            faint = Color(0xFF565D68),
            border = Color(0xFF272B33),
            borderStrong = Color(0xFF383D47),
            divider = Color(0xFF272B33),
            inverseBg = Color(0xFFE6E8EC),
            onInverse = Color(0xFF15181D),
            accent = preset.darkPrimary,
            onAccent = preset.onDarkPrimary,
            onAccentContainer = preset.onSoftDark,
            heroCardBg = preset.heroCardDark,
            custodyCardBg = sharedBg,
            custodyText = shared,
            custodySoftBg = sharedBg,
            tagBg = Color(0xFF0B0D10),
            tagText = Color(0xFFB9BFC8),
            selectedBg = preset.softDark,
            prechargeBg = warnBg,
            prechargeAccent = warn,
            warnBg = warnBg,
            warnText = warn,
            dangerBg = critBg,
            dangerText = crit,
            onDanger = onCrit,
            successBg = okBg,
            successText = ok
        )
    } else {
        LedgerSemanticColors(
            isDark = false,
            pageBg = Color(0xFFF5F6F8),
            cardBg = Color(0xFFFFFFFF),
            raisedBg = Color(0xFFFFFFFF),
            subCardBg = Color(0xFFEEF0F3),
            textPrimary = Color(0xFF12161C),
            textSecondary = Color(0xFF3E4651),
            textMuted = Color(0xFF646D7A),
            faint = Color(0xFFA3AAB4),
            border = Color(0xFFE4E7EB),
            borderStrong = Color(0xFFCDD2D9),
            divider = Color(0xFFE4E7EB),
            inverseBg = Color(0xFF1B1F26),
            onInverse = Color(0xFFF3F4F6),
            accent = preset.lightPrimary,
            onAccent = preset.onLightPrimary,
            onAccentContainer = preset.onSoftLight,
            heroCardBg = preset.heroCardLight,
            custodyCardBg = sharedBg,
            custodyText = shared,
            custodySoftBg = sharedBg,
            tagBg = Color(0xFFEEF0F3),
            tagText = Color(0xFF3E4651),
            selectedBg = preset.softLight,
            prechargeBg = warnBg,
            prechargeAccent = warn,
            warnBg = warnBg,
            warnText = warn,
            dangerBg = critBg,
            dangerText = crit,
            onDanger = onCrit,
            successBg = okBg,
            successText = ok
        )
    }
}

/** 独立 6 大类分类色盘：不与任何主题强调色重合，杜绝扇区看似被选中的歧义 */
fun groupKeyColor(groupKey: String, isDark: Boolean): Color = when (groupKey) {
    "food", "dining" -> if (isDark) Color(0xFFE8915F) else Color(0xFFC4652F)
    "shopping" -> if (isDark) Color(0xFFD6B04A) else Color(0xFFA8821A)
    "entertainment", "tech" -> if (isDark) Color(0xFF8E98F1) else Color(0xFF5562D4)
    "transport", "transit" -> if (isDark) Color(0xFF59BDAD) else Color(0xFF24897B)
    "living" -> if (isDark) Color(0xFFB597E2) else Color(0xFF8762BC)
    else -> if (isDark) Color(0xFFE781A2) else Color(0xFFC44F76)
}

fun categoryDotColor(category: String, isDark: Boolean = false): Color = when {
    category.contains("餐") || category.contains("食") -> groupKeyColor("food", isDark)
    category.contains("购") || category.contains("日用") -> groupKeyColor("shopping", isDark)
    category.contains("娱") || category.contains("数") || category.contains("电") || category.contains("玩") -> groupKeyColor("entertainment", isDark)
    category.contains("交") || category.contains("行") || category.contains("旅") -> groupKeyColor("transport", isDark)
    category.contains("居") || category.contains("房") || category.contains("学") || category.contains("书") -> groupKeyColor("living", isDark)
    else -> groupKeyColor("other", isDark)
}

@Composable
fun AutoLedgerTheme(
    themeMode: String,
    accentTheme: String,
    hideAmounts: Boolean = false,
    content: @Composable () -> Unit
) {
    val systemDark = isSystemInDarkTheme()
    val useDark = when (themeMode) {
        "dark" -> true
        "light" -> false
        else -> systemDark
    }
    val sem = buildLedgerSemanticColors(isDark = useDark, accentKey = accentTheme)
    val colorScheme = if (useDark) {
        darkColorScheme(
            primary = sem.accent,
            onPrimary = sem.onAccent,
            primaryContainer = sem.selectedBg,
            onPrimaryContainer = sem.onAccentContainer,
            secondary = sem.textSecondary,
            onSecondary = sem.cardBg,
            secondaryContainer = sem.subCardBg,
            onSecondaryContainer = sem.textPrimary,
            background = sem.pageBg,
            onBackground = sem.textPrimary,
            surface = sem.cardBg,
            onSurface = sem.textPrimary,
            surfaceVariant = sem.subCardBg,
            onSurfaceVariant = sem.textMuted,
            surfaceTint = sem.cardBg,
            inverseSurface = sem.inverseBg,
            inverseOnSurface = sem.onInverse,
            error = sem.dangerText,
            onError = sem.onDanger,
            errorContainer = sem.dangerBg,
            onErrorContainer = sem.dangerText,
            outline = sem.borderStrong,
            outlineVariant = sem.border
        )
    } else {
        lightColorScheme(
            primary = sem.accent,
            onPrimary = sem.onAccent,
            primaryContainer = sem.selectedBg,
            onPrimaryContainer = sem.onAccentContainer,
            secondary = sem.textSecondary,
            onSecondary = sem.cardBg,
            secondaryContainer = sem.subCardBg,
            onSecondaryContainer = sem.textPrimary,
            background = sem.pageBg,
            onBackground = sem.textPrimary,
            surface = sem.cardBg,
            onSurface = sem.textPrimary,
            surfaceVariant = sem.subCardBg,
            onSurfaceVariant = sem.textMuted,
            surfaceTint = sem.cardBg,
            inverseSurface = sem.inverseBg,
            inverseOnSurface = sem.onInverse,
            error = sem.dangerText,
            onError = sem.onDanger,
            errorContainer = sem.dangerBg,
            onErrorContainer = sem.dangerText,
            outline = sem.borderStrong,
            outlineVariant = sem.border
        )
    }

    val view = LocalView.current
    if (!view.isInEditMode) {
        SideEffect {
            val window = (view.context as? Activity)?.window
            if (window != null) {
                @Suppress("DEPRECATION")
                window.statusBarColor = sem.pageBg.toArgb()
                @Suppress("DEPRECATION")
                window.navigationBarColor = sem.cardBg.toArgb()
                val controller = WindowCompat.getInsetsController(window, view)
                controller.isAppearanceLightStatusBars = !useDark
                controller.isAppearanceLightNavigationBars = !useDark
            }
        }
    }

    CompositionLocalProvider(
        LocalLedgerColors provides sem,
        LocalPrivacyHideAmounts provides hideAmounts
    ) {
        MaterialTheme(colorScheme = colorScheme, content = content)
    }
}
