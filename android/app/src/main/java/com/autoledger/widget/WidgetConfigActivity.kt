package com.autoledger.widget

import android.app.Activity
import android.appwidget.AppWidgetManager
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.autoledger.data.Prefs
import com.autoledger.data.ScheduleCache
import com.autoledger.data.ScheduleCalculator
import com.autoledger.data.WidgetCourseEntry
import com.autoledger.ui.AutoLedgerTheme
import com.autoledger.ui.LocalLedgerColors
import com.autoledger.ui.PulseGroupedSurface
import com.autoledger.ui.PulseType
import java.util.Locale
import kotlin.math.roundToInt

/**
 * 2×2 款式 B 透明小组件独立配置页面：
 * 既可由系统桌面添加/重配置小组件触发，也可由 App 内「课表 -> 设置」直接进入调试全部桌面实例。
 */
class WidgetConfigActivity : ComponentActivity() {

    private var appWidgetId: Int = AppWidgetManager.INVALID_APPWIDGET_ID

    @OptIn(ExperimentalMaterial3Api::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setResult(Activity.RESULT_CANCELED)

        appWidgetId = intent?.extras?.getInt(
            AppWidgetManager.EXTRA_APPWIDGET_ID,
            AppWidgetManager.INVALID_APPWIDGET_ID
        ) ?: AppWidgetManager.INVALID_APPWIDGET_ID

        val prefs = Prefs(applicationContext)
        val widgetPrefs = WidgetPrefs(applicationContext)
        val initialCfg = if (appWidgetId != AppWidgetManager.INVALID_APPWIDGET_ID) {
            widgetPrefs.loadForWidget(appWidgetId)
        } else {
            widgetPrefs.loadDefault()
        }
        val cache = ScheduleCache(applicationContext)
        val bundle = cache.loadBundle(prefs.currentUserId)
        val ledgerSnap = cache.loadLedgerSnapshot()
        val courseState = ScheduleCalculator.computeWidgetCourseState(bundle)

        setContent {
            AutoLedgerTheme(
                themeMode = prefs.themeMode,
                accentTheme = prefs.accentTheme,
                hideAmounts = prefs.hideAmounts
            ) {
                val sem = LocalLedgerColors.current
                var alphaPct by remember { mutableFloatStateOf(initialCfg.bgAlphaPercent.toFloat()) }
                var tone by remember { mutableStateOf(initialCfg.tone) }
                var showBorder by remember { mutableStateOf(initialCfg.showBorder) }
                var previewWallpaper by remember { mutableStateOf(if (initialCfg.tone == "light") "daylight" else "sunset") }

                Scaffold(
                    containerColor = sem.pageBg,
                    topBar = {
                        TopAppBar(
                            colors = TopAppBarDefaults.topAppBarColors(
                                containerColor = sem.pageBg,
                                titleContentColor = sem.textPrimary
                            ),
                            title = { Text("2×2 桌面小组件透明外观", style = PulseType.titleSmall) },
                            actions = {
                                TextButton(onClick = { finish() }) {
                                    Text("取消")
                                }
                            }
                        )
                    }
                ) { inner ->
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(inner)
                            .verticalScroll(rememberScrollState())
                            .padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(18.dp)
                    ) {
                        // 1. 拟真壁纸预览区（款式 B，无文字阴影）
                        WidgetStyleBPreviewBox(
                            wallpaper = previewWallpaper,
                            alphaPercent = alphaPct.roundToInt(),
                            tone = tone,
                            showBorder = showBorder,
                            term = courseState.termName,
                            dateLabel = courseState.dateLabel,
                            weekdayLabel = courseState.weekdayLabel,
                            title = courseState.courseTitle,
                            room = courseState.courseRoom,
                            time = courseState.courseTime,
                            barHex = courseState.colorHex,
                            footerText = courseState.footerText,
                            courses = courseState.courses,
                            monthSpendCents = ledgerSnap.monthNetExpenseCents,
                            hideMoney = ledgerSnap.hideAmounts || prefs.hideAmounts
                        )

                        // 2. 一键预设 + 壁纸预览切换
                        PulseGroupedSurface {
                            Column(
                                modifier = Modifier.padding(16.dp),
                                verticalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                Text("快捷预设", style = PulseType.label, color = sem.textMuted)
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    listOf(
                                        Triple("全透明", 0f, "dark") to false,
                                        Triple("轻雾28%", 28f, "dark") to true,
                                        Triple("经典深灰", 76f, "dark") to true,
                                        Triple("浅白磨砂", 72f, "light") to true
                                    ).forEach { (preset, borderOn) ->
                                        val (label, a, t) = preset
                                        val selected = alphaPct.roundToInt() == a.toInt() && tone == t && showBorder == borderOn
                                        Box(
                                            modifier = Modifier
                                                .weight(1f)
                                                .height(34.dp)
                                                .clip(RoundedCornerShape(10.dp))
                                                .background(if (selected) sem.selectedBg else sem.subCardBg)
                                                .border(
                                                    BorderStroke(0.75.dp, if (selected) sem.accent else sem.border),
                                                    RoundedCornerShape(10.dp)
                                                )
                                                .clickable {
                                                    alphaPct = a
                                                    tone = t
                                                    showBorder = borderOn
                                                    previewWallpaper = if (t == "light") "daylight" else "sunset"
                                                },
                                            contentAlignment = Alignment.Center
                                        ) {
                                            Text(
                                                text = label,
                                                style = PulseType.caption,
                                                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                                                color = if (selected) sem.onAccentContainer else sem.textSecondary,
                                                maxLines = 1
                                            )
                                        }
                                    }
                                }

                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text("背景不透明度（0% = 完全透明）", style = PulseType.rowTitle, color = sem.textPrimary)
                                    Text(
                                        text = "${alphaPct.roundToInt()}%",
                                        style = PulseType.rowAmount,
                                        color = sem.accent
                                    )
                                }
                                Slider(
                                    value = alphaPct,
                                    onValueChange = { alphaPct = it },
                                    valueRange = 0f..100f
                                )

                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    listOf(
                                        "dark" to "浅字（深色壁纸）",
                                        "light" to "深字（浅色壁纸）"
                                    ).forEach { (tKey, tLabel) ->
                                        val active = tone == tKey
                                        Box(
                                            modifier = Modifier
                                                .weight(1f)
                                                .height(38.dp)
                                                .clip(RoundedCornerShape(10.dp))
                                                .background(if (active) sem.selectedBg else sem.subCardBg)
                                                .border(
                                                    BorderStroke(0.75.dp, if (active) sem.accent else sem.border),
                                                    RoundedCornerShape(10.dp)
                                                )
                                                .clickable {
                                                    tone = tKey
                                                    previewWallpaper = if (tKey == "light") "daylight" else "sunset"
                                                },
                                            contentAlignment = Alignment.Center
                                        ) {
                                            Text(
                                                text = tLabel,
                                                style = PulseType.caption,
                                                fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                                                color = if (active) sem.onAccentContainer else sem.textSecondary
                                            )
                                        }
                                    }
                                }

                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column {
                                        Text("细描边", style = PulseType.rowTitle, color = sem.textPrimary)
                                        Text("全透明时关闭最干净，半透明时打开更有轮廓", style = PulseType.caption, color = sem.textMuted)
                                    }
                                    Switch(checked = showBorder, onCheckedChange = { showBorder = it })
                                }
                            }
                        }

                        Button(
                            onClick = {
                                val cfg = WidgetAppearanceConfig(
                                    bgAlphaPercent = alphaPct.roundToInt(),
                                    tone = tone,
                                    showBorder = showBorder
                                )
                                widgetPrefs.saveForWidget(appWidgetId, cfg, alsoUpdateDefault = true)
                                CourseLedgerWidgetProvider.updateAllWidgets(applicationContext)
                                if (appWidgetId != AppWidgetManager.INVALID_APPWIDGET_ID) {
                                    val resultValue = Intent().apply {
                                        putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, appWidgetId)
                                    }
                                    setResult(Activity.RESULT_OK, resultValue)
                                }
                                finish()
                            },
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(48.dp),
                            shape = RoundedCornerShape(14.dp)
                        ) {
                            Text("保存并刷新桌面小组件", fontWeight = FontWeight.SemiBold)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun WidgetStyleBPreviewBox(
    wallpaper: String,
    alphaPercent: Int,
    tone: String,
    showBorder: Boolean,
    term: String,
    dateLabel: String,
    weekdayLabel: String,
    title: String,
    room: String,
    time: String,
    barHex: String,
    footerText: String,
    courses: List<WidgetCourseEntry> = emptyList(),
    monthSpendCents: Long,
    hideMoney: Boolean
) {
    val bgBrush = if (wallpaper == "daylight") {
        Brush.verticalGradient(listOf(Color(0xFF7CB8F7), Color(0xFFB8DCFA), Color(0xFFE8F3FC)))
    } else {
        Brush.verticalGradient(listOf(Color(0xFF25304A), Color(0xFF4E536E), Color(0xFF1B1E2A)))
    }
    val cardAlpha = alphaPercent.coerceIn(0, 100) / 100f
    val cardBg = if (tone == "light") Color.White.copy(alpha = cardAlpha) else Color(0xFF222428).copy(alpha = cardAlpha)
    val borderColor = if (showBorder) {
        if (tone == "light") Color(0x260F172A) else Color(0x38FFFFFF)
    } else Color.Transparent

    val primary = if (tone == "light") Color(0xFF12161C) else Color.White
    val secondary = if (tone == "light") Color(0xFF3E4651) else Color.White.copy(alpha = 0.84f)
    val muted = if (tone == "light") Color(0xFF646D7A) else Color.White.copy(alpha = 0.68f)
    val accent = if (tone == "light") Color(0xFF2457D6) else Color(0xFF7DB2FF)
    val barColor = runCatching { Color(android.graphics.Color.parseColor(barHex)) }.getOrDefault(Color(0xFF68D9BA))

    val spendStr = if (hideMoney) "本月 ¥••••" else "本月 ¥${String.format(Locale.US, "%.0f", monthSpendCents / 100.0)}"

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(220.dp)
            .clip(RoundedCornerShape(22.dp))
            .background(bgBrush),
        contentAlignment = Alignment.Center
    ) {
        Box(
            modifier = Modifier
                .size(172.dp)
                .clip(RoundedCornerShape(22.dp))
                .background(cardBg)
                .then(
                    if (showBorder) Modifier.border(1.dp, borderColor, RoundedCornerShape(22.dp)) else Modifier
                )
                .padding(12.dp)
        ) {
            Column(
                modifier = Modifier.fillMaxSize(),
                verticalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(term, fontSize = 11.sp, color = muted, maxLines = 1)
                    Row {
                        Text("$dateLabel ", fontSize = 11.sp, color = muted)
                        Text(weekdayLabel, fontSize = 11.sp, fontWeight = FontWeight.Bold, color = accent)
                    }
                }

                if (courses.isNotEmpty()) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f)
                            .padding(vertical = 3.dp)
                            .verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(5.dp)
                    ) {
                        courses.forEach { item ->
                            val itemColor = runCatching { Color(android.graphics.Color.parseColor(item.colorHex)) }.getOrDefault(barColor)
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(IntrinsicSize.Min)
                                    .padding(vertical = 2.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Box(
                                    modifier = Modifier
                                        .width(3.5.dp)
                                        .fillMaxHeight()
                                        .clip(CircleShape)
                                        .background(itemColor)
                                )
                                Spacer(Modifier.width(8.dp))
                                Column(verticalArrangement = Arrangement.spacedBy(1.5.dp)) {
                                    Text(
                                        text = if (item.nodeLabel.isNotBlank()) "${item.nodeLabel} ${item.title}" else item.title,
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = primary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        text = item.subLine,
                                        fontSize = 10.5.sp,
                                        lineHeight = 13.5.sp,
                                        color = secondary,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                        }
                    }
                } else {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(IntrinsicSize.Min),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(
                            modifier = Modifier
                                .width(4.dp)
                                .fillMaxHeight()
                                .clip(CircleShape)
                                .background(barColor)
                        )
                        Spacer(Modifier.width(9.dp))
                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(
                                text = title,
                                fontSize = 15.sp,
                                fontWeight = FontWeight.Bold,
                                color = primary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = room,
                                fontSize = 11.5.sp,
                                color = secondary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = time,
                                fontSize = 10.5.sp,
                                color = muted,
                                maxLines = 1
                            )
                        }
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(spendStr, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = secondary, maxLines = 1)
                    Text(footerText, fontSize = 10.5.sp, color = muted, maxLines = 1)
                }
            }
        }
    }
}
