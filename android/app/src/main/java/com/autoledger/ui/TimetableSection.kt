package com.autoledger.ui

import android.app.DatePickerDialog
import android.content.Context
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.autoledger.data.BackendClient
import com.autoledger.data.COURSE_COLOR_PALETTE
import com.autoledger.data.CourseItem
import com.autoledger.data.DEFAULT_TIME_SLOTS
import com.autoledger.data.Prefs
import com.autoledger.data.ScheduleBundle
import com.autoledger.data.ScheduleCalculator
import com.autoledger.data.ScheduleSettings
import com.autoledger.data.StudyMemoItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Calendar
import java.util.Locale

private val WEEKDAY_HEADERS = listOf("一", "二", "三", "四", "五", "六", "日")

private fun safeParseColor(hex: String, fallback: Color): Color {
    return runCatching {
        Color(android.graphics.Color.parseColor(hex))
    }.getOrDefault(fallback)
}

private fun openYmdDatePicker(context: Context, initialYmd: String, onPicked: (String) -> Unit) {
    val parsed = ScheduleCalculator.parseYmd(initialYmd)
    val cal = Calendar.getInstance().apply {
        if (parsed != null) {
            set(Calendar.YEAR, parsed.first)
            set(Calendar.MONTH, parsed.second - 1)
            set(Calendar.DAY_OF_MONTH, parsed.third)
        }
    }
    DatePickerDialog(
        context,
        { _, y, m, d ->
            onPicked(String.format(Locale.US, "%04d-%02d-%02d", y, m + 1, d))
        },
        cal.get(Calendar.YEAR),
        cal.get(Calendar.MONTH),
        cal.get(Calendar.DAY_OF_MONTH)
    ).show()
}

private fun computeWeekDayHeaders(termStartDate: String, weekNum: Int): List<Pair<String, Boolean>> {
    val parsed = ScheduleCalculator.parseYmd(termStartDate) ?: return List(7) { "${it + 1}" to false }
    val base = Calendar.getInstance().apply {
        set(Calendar.YEAR, parsed.first)
        set(Calendar.MONTH, parsed.second - 1)
        set(Calendar.DAY_OF_MONTH, parsed.third)
        add(Calendar.DAY_OF_YEAR, (weekNum - 1) * 7)
    }
    val today = Calendar.getInstance()
    val ty = today.get(Calendar.YEAR)
    val tm = today.get(Calendar.MONTH)
    val td = today.get(Calendar.DAY_OF_MONTH)
    return (0 until 7).map { i ->
        val c = (base.clone() as Calendar).apply { add(Calendar.DAY_OF_YEAR, i) }
        val isToday = c.get(Calendar.YEAR) == ty && c.get(Calendar.MONTH) == tm && c.get(Calendar.DAY_OF_MONTH) == td
        val dayNum = c.get(Calendar.DAY_OF_MONTH).toString()
        dayNum to isToday
    }
}

private fun monthNumForWeekStart(termStartDate: String, weekNum: Int): Int {
    val parsed = ScheduleCalculator.parseYmd(termStartDate) ?: return Calendar.getInstance().get(Calendar.MONTH) + 1
    val c = Calendar.getInstance().apply {
        set(Calendar.YEAR, parsed.first)
        set(Calendar.MONTH, parsed.second - 1)
        set(Calendar.DAY_OF_MONTH, parsed.third)
        add(Calendar.DAY_OF_YEAR, (weekNum - 1) * 7)
    }
    return c.get(Calendar.MONTH) + 1
}

/**
 * 日历点击某一天时，在下方同时展示当日考试备忘与当日课程安排（自动按周次与单双周推算）。
 */
@Composable
fun CalendarDayScheduleBlock(
    bundle: ScheduleBundle,
    year: Int,
    month1to12: Int,
    day: Int,
    onJumpToTimetable: (openExamView: Boolean) -> Unit
) {
    val sem = LocalLedgerColors.current
    val dayCourses = remember(bundle, year, month1to12, day) {
        ScheduleCalculator.coursesForDate(bundle, year, month1to12, day)
    }
    val dayMemos = remember(bundle, year, month1to12, day) {
        ScheduleCalculator.memosForDate(bundle, year, month1to12, day)
    }
    val weekNum = remember(bundle.settings.termStartDate, year, month1to12, day) {
        ScheduleCalculator.weekNumberForDate(bundle.settings.termStartDate, year, month1to12, day)
    }
    val slots = remember(bundle.settings.timeSlots) {
        bundle.settings.timeSlots.ifEmpty { DEFAULT_TIME_SLOTS }
    }

    if (dayMemos.isEmpty() && dayCourses.isEmpty()) return

    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (dayMemos.isNotEmpty()) {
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
                        Box(
                            modifier = Modifier
                                .size(8.dp)
                                .clip(CircleShape)
                                .background(sem.accent)
                        )
                        Text(
                            text = "${month1to12}月${day}日 考试 / 备忘",
                            style = PulseType.section,
                            color = sem.accent
                        )
                        PulseStatusPill(text = "${dayMemos.size} 项", tone = PulsePillTone.Neutral)
                    }
                    Text(
                        text = "管理考试 ›",
                        style = PulseType.caption,
                        color = sem.accent,
                        modifier = Modifier.clickable { onJumpToTimetable(true) }
                    )
                }

                PulseGroupedSurface(borderColor = sem.accent.copy(alpha = 0.3f)) {
                    dayMemos.forEachIndexed { idx, memo ->
                        if (idx > 0) PulseInsetDivider(start = 24.dp)
                        val barColor = safeParseColor(memo.colorHex, sem.accent)
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onJumpToTimetable(true) }
                                .padding(horizontal = 14.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Box(
                                modifier = Modifier
                                    .width(4.dp)
                                    .height(34.dp)
                                    .clip(CircleShape)
                                    .background(barColor)
                            )
                            Spacer(Modifier.width(10.dp))
                            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(
                                    text = memo.title,
                                    style = PulseType.rowTitle,
                                    color = sem.textPrimary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                val sub = buildString {
                                    if (memo.startTime.isNotBlank()) {
                                        append(memo.startTime)
                                        if (memo.endTime.isNotBlank()) append("-${memo.endTime}")
                                        append(" · ")
                                    }
                                    if (memo.location.isNotBlank()) append(memo.location)
                                    if (memo.seat.isNotBlank()) append(" 座位${memo.seat}")
                                }.trim(' ', '·')
                                Text(
                                    text = sub.ifBlank { if (memo.kind == "exam") "考试安排" else "课程备忘" },
                                    style = PulseType.caption,
                                    color = sem.textMuted,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            Spacer(Modifier.width(8.dp))
                            PulseStatusPill(
                                text = if (memo.kind == "exam") "考试" else "备忘",
                                tone = PulsePillTone.Warn
                            )
                        }
                    }
                }
            }
        }

        if (dayCourses.isNotEmpty()) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "${month1to12}月${day}日 课程安排（第${weekNum}周 · ${dayCourses.size}门）",
                        style = PulseType.section,
                        color = sem.textMuted
                    )
                    Text(
                        text = "周课表 ›",
                        style = PulseType.caption,
                        color = sem.accent,
                        modifier = Modifier.clickable { onJumpToTimetable(false) }
                    )
                }

                PulseGroupedSurface {
                    dayCourses.forEachIndexed { idx, c ->
                        if (idx > 0) PulseInsetDivider(start = 24.dp)
                        val (sTime, eTime) = ScheduleCalculator.slotTimeRange(slots, c.startNode, c.step)
                        val barColor = safeParseColor(c.colorHex, sem.accent)
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onJumpToTimetable(false) }
                                .padding(horizontal = 14.dp, vertical = 11.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Box(
                                modifier = Modifier
                                    .width(4.dp)
                                    .height(34.dp)
                                    .clip(CircleShape)
                                    .background(barColor)
                            )
                            Spacer(Modifier.width(10.dp))
                            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(
                                    text = c.name,
                                    style = PulseType.rowTitle,
                                    color = sem.textPrimary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                val detail = buildString {
                                    append("第${c.startNode}-${c.startNode + c.step - 1}节")
                                    if (c.room.isNotBlank()) append(" · @${c.room}")
                                    if (c.teacher.isNotBlank()) append(" · ${c.teacher}")
                                }
                                Text(
                                    text = detail,
                                    style = PulseType.caption,
                                    color = sem.textMuted,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            Spacer(Modifier.width(8.dp))
                            Text(
                                text = "$sTime-$eTime",
                                style = PulseType.label,
                                color = sem.textSecondary,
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

/**
 * WakeUp 风格周课表与考试备忘主子栏
 */
@Composable
fun TimetableSubTabContent(
    bundle: ScheduleBundle,
    prefs: Prefs,
    onScheduleChanged: () -> Unit,
    onOpenWidgetConfig: () -> Unit,
    onOpenUnifiedScheduleImport: (() -> Unit)? = null,
    incomingImportUris: List<Uri> = emptyList(),
    onConsumeIncomingImportUris: () -> Unit = {}
) {
    val sem = LocalLedgerColors.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val client = remember(prefs) { BackendClient(prefs) }

    val todayCal = remember { Calendar.getInstance() }
    val actualWeek = remember(bundle.settings.termStartDate, bundle.settings.totalWeeks) {
        ScheduleCalculator.weekNumberForDate(
            bundle.settings.termStartDate,
            todayCal.get(Calendar.YEAR),
            todayCal.get(Calendar.MONTH) + 1,
            todayCal.get(Calendar.DAY_OF_MONTH)
        ).coerceIn(1, bundle.settings.totalWeeks.coerceAtLeast(1))
    }

    var viewingWeek by remember(actualWeek) { mutableIntStateOf(actualWeek) }
    var showExamView by remember { mutableStateOf(false) }

    var inspectingCourse by remember { mutableStateOf<CourseItem?>(null) }
    var editingCourse by remember { mutableStateOf<CourseItem?>(null) }
    var editingMemo by remember { mutableStateOf<StudyMemoItem?>(null) }
    var showSettingsDialog by remember { mutableStateOf(false) }
    var showImportDialog by remember { mutableStateOf(false) }
    var importPreUris by remember { mutableStateOf<List<Uri>>(emptyList()) }

    LaunchedEffect(incomingImportUris) {
        if (incomingImportUris.isEmpty()) return@LaunchedEffect
        importPreUris = incomingImportUris
        showImportDialog = true
        onConsumeIncomingImportUris()
    }

    val pendingMemoCount = remember(bundle.memos) { bundle.memos.count { !it.isDone } }
    val weekCourses = remember(bundle, viewingWeek) { ScheduleCalculator.coursesForWeek(bundle, viewingWeek) }
    val slots = remember(bundle.settings.timeSlots) {
        bundle.settings.timeSlots.ifEmpty { DEFAULT_TIME_SLOTS }.take(12)
    }

    Column(modifier = Modifier.fillMaxSize()) {
        // 顶部 WakeUp 风格轻工具栏
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column {
                Text(
                    text = "${bundle.settings.termName} · ${todayCal.get(Calendar.MONTH) + 1}月${todayCal.get(Calendar.DAY_OF_MONTH)}日",
                    style = PulseType.titleSmall,
                    color = sem.textPrimary
                )
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Text(
                        text = "‹",
                        style = PulseType.titleSmall,
                        color = sem.textMuted,
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .clickable { viewingWeek = (viewingWeek - 1).coerceAtLeast(1) }
                            .padding(horizontal = 6.dp, vertical = 2.dp)
                    )
                    Text(
                        text = buildString {
                            append("第 $viewingWeek 周")
                            if (viewingWeek != actualWeek) append(" (点回本周)")
                        },
                        style = PulseType.label,
                        color = if (viewingWeek == actualWeek) sem.accent else sem.warnText,
                        modifier = Modifier.clickable { viewingWeek = actualWeek }
                    )
                    Text(
                        text = "›",
                        style = PulseType.titleSmall,
                        color = sem.textMuted,
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .clickable {
                                viewingWeek = (viewingWeek + 1).coerceAtMost(bundle.settings.totalWeeks.coerceAtLeast(1))
                            }
                            .padding(horizontal = 6.dp, vertical = 2.dp)
                    )
                }
            }

            Row(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .height(30.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(sem.selectedBg)
                        .clickable {
                            if (onOpenUnifiedScheduleImport != null) {
                                onOpenUnifiedScheduleImport()
                            } else {
                                importPreUris = emptyList()
                                showImportDialog = true
                            }
                        }
                        .padding(horizontal = 9.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text("导课表", style = PulseType.caption, fontWeight = FontWeight.SemiBold, color = sem.onAccentContainer)
                }

                Box(
                    modifier = Modifier
                        .height(30.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(if (showExamView) sem.accent else sem.cardBg)
                        .border(BorderStroke(0.75.dp, if (showExamView) sem.accent else sem.border), RoundedCornerShape(8.dp))
                        .clickable { showExamView = !showExamView }
                        .padding(horizontal = 9.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = if (showExamView) "回课表" else "考试($pendingMemoCount)",
                        style = PulseType.caption,
                        fontWeight = FontWeight.SemiBold,
                        color = if (showExamView) sem.onAccent else sem.textSecondary
                    )
                }

                Box(
                    modifier = Modifier
                        .size(30.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(sem.cardBg)
                        .border(BorderStroke(0.75.dp, sem.border), RoundedCornerShape(8.dp))
                        .clickable {
                            if (showExamView) {
                                editingMemo = StudyMemoItem(
                                    title = "",
                                    examDate = String.format(
                                        Locale.US,
                                        "%04d-%02d-%02d",
                                        todayCal.get(Calendar.YEAR),
                                        todayCal.get(Calendar.MONTH) + 1,
                                        todayCal.get(Calendar.DAY_OF_MONTH)
                                    )
                                )
                            } else {
                                editingCourse = CourseItem(name = "", dayOfWeek = 1, startNode = 1, step = 2)
                            }
                        },
                    contentAlignment = Alignment.Center
                ) {
                    Text("+", style = PulseType.titleSmall, color = sem.textPrimary)
                }

                Box(
                    modifier = Modifier
                        .size(30.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(sem.cardBg)
                        .border(BorderStroke(0.75.dp, sem.border), RoundedCornerShape(8.dp))
                        .clickable { showSettingsDialog = true },
                    contentAlignment = Alignment.Center
                ) {
                    Text("⚙", fontSize = 13.sp, color = sem.textSecondary)
                }
            }
        }

        if (showExamView) {
            StudyMemoListPane(
                memos = bundle.memos,
                onToggleDone = { memo ->
                    scope.launch(Dispatchers.IO) {
                        val ok = client.toggleStudyMemoDone(memo.id, !memo.isDone)
                        withContext(Dispatchers.Main) {
                            if (ok) onScheduleChanged()
                            else Toast.makeText(context, "更新失败", Toast.LENGTH_SHORT).show()
                        }
                    }
                },
                onEditMemo = { editingMemo = it },
                onAddMemo = {
                    editingMemo = StudyMemoItem(
                        title = "",
                        examDate = String.format(
                            Locale.US,
                            "%04d-%02d-%02d",
                            todayCal.get(Calendar.YEAR),
                            todayCal.get(Calendar.MONTH) + 1,
                            todayCal.get(Calendar.DAY_OF_MONTH)
                        )
                    )
                },
                onImportExamScreenshot = {
                    if (onOpenUnifiedScheduleImport != null) {
                        onOpenUnifiedScheduleImport()
                    } else {
                        importPreUris = emptyList()
                        showImportDialog = true
                    }
                }
            )
        } else {
            // WakeUp 风格 7 列周课表网格
            val dayHeaders = remember(bundle.settings.termStartDate, viewingWeek) {
                computeWeekDayHeaders(bundle.settings.termStartDate, viewingWeek)
            }
            val monthNum = remember(bundle.settings.termStartDate, viewingWeek) {
                monthNumForWeekStart(bundle.settings.termStartDate, viewingWeek)
            }

            if (bundle.courses.isEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(24.dp),
                    contentAlignment = Alignment.Center
                ) {
                    PulseGroupedSurface {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(24.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            Text("还没有课程表", style = PulseType.titleSmall, color = sem.textPrimary)
                            Text(
                                text = "上传一张教务系统课表截图，自动排版成 1~10 节周课表，并同步到 2×2 桌面透明小组件。",
                                style = PulseType.meta,
                                color = sem.textMuted,
                                textAlign = TextAlign.Center
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                Button(onClick = {
                                    if (onOpenUnifiedScheduleImport != null) {
                                        onOpenUnifiedScheduleImport()
                                    } else {
                                        importPreUris = emptyList()
                                        showImportDialog = true
                                    }
                                }) {
                                    Text("上传教务截图")
                                }
                                OutlinedButton(onClick = {
                                    editingCourse = CourseItem(name = "", dayOfWeek = 1, startNode = 1, step = 2)
                                }) {
                                    Text("手动添加")
                                }
                            }
                        }
                    }
                }
            } else {
                // 星期表头
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 6.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "${monthNum}\n月",
                        style = PulseType.caption,
                        fontWeight = FontWeight.Bold,
                        color = sem.textPrimary,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.width(36.dp)
                    )
                    dayHeaders.forEachIndexed { idx, (dayStr, isToday) ->
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(8.dp))
                                .background(if (isToday) sem.selectedBg else Color.Transparent)
                                .padding(vertical = 3.dp),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            Text(
                                text = WEEKDAY_HEADERS[idx],
                                fontSize = 10.sp,
                                fontWeight = if (isToday) FontWeight.Bold else FontWeight.Normal,
                                color = if (isToday) sem.onAccentContainer else sem.textMuted
                            )
                            Text(
                                text = dayStr,
                                fontSize = 10.5.sp,
                                fontWeight = if (isToday) FontWeight.Bold else FontWeight.Medium,
                                color = if (isToday) sem.onAccentContainer else sem.textPrimary
                            )
                        }
                    }
                }

                HorizontalDivider(thickness = 0.75.dp, color = sem.divider)

                val nodeHeightDp = 56.dp
                val totalHeightDp = nodeHeightDp * slots.size
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState())
                        .padding(start = 6.dp, end = 6.dp, top = 4.dp, bottom = 104.dp)
                ) {
                    Row(modifier = Modifier.fillMaxWidth().height(totalHeightDp)) {
                        // 左侧节次与精确时间轴
                        Column(modifier = Modifier.width(36.dp).fillMaxHeight()) {
                            slots.forEach { slot ->
                                Column(
                                    modifier = Modifier.fillMaxWidth().height(nodeHeightDp),
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.Center
                                ) {
                                    Text(
                                        text = "${slot.node}",
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = sem.textPrimary
                                    )
                                    Text(
                                        text = slot.start,
                                        fontSize = 8.sp,
                                        color = sem.textMuted,
                                        maxLines = 1
                                    )
                                    Text(
                                        text = slot.end,
                                        fontSize = 8.sp,
                                        color = sem.textMuted,
                                        maxLines = 1
                                    )
                                }
                            }
                        }

                        // 右侧 7 列绝对定位课表格子
                        BoxWithConstraints(modifier = Modifier.weight(1f).fillMaxHeight()) {
                            val colW = maxWidth / 7f

                            // 极淡横向节次参考线
                            slots.forEachIndexed { idx, _ ->
                                if (idx > 0) {
                                    HorizontalDivider(
                                        modifier = Modifier.offset(y = nodeHeightDp * idx),
                                        thickness = 0.5.dp,
                                        color = sem.divider.copy(alpha = 0.55f)
                                    )
                                }
                            }

                            weekCourses.forEach { c ->
                                val x = colW * (c.dayOfWeek - 1)
                                val y = nodeHeightDp * (c.startNode - 1)
                                val h = nodeHeightDp * c.step
                                val bgColor = safeParseColor(c.colorHex, sem.accent)
                                Box(
                                    modifier = Modifier
                                        .offset(x = x + 1.5.dp, y = y + 1.5.dp)
                                        .width(colW - 3.dp)
                                        .height(h - 3.dp)
                                        .clip(RoundedCornerShape(8.dp))
                                        .background(bgColor.copy(alpha = 0.92f))
                                        .border(0.75.dp, Color.White.copy(alpha = 0.45f), RoundedCornerShape(8.dp))
                                        .clickable { inspectingCourse = c }
                                        .padding(horizontal = 4.dp, vertical = 4.dp)
                                ) {
                                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                        Text(
                                            text = c.name,
                                            fontSize = 10.sp,
                                            lineHeight = 12.sp,
                                            fontWeight = FontWeight.Bold,
                                            color = Color.White,
                                            maxLines = 3,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        if (c.room.isNotBlank()) {
                                            Text(
                                                text = "@${c.room}",
                                                fontSize = 9.sp,
                                                lineHeight = 11.sp,
                                                color = Color.White.copy(alpha = 0.94f),
                                                maxLines = 2,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }
                                        if (c.teacher.isNotBlank() && c.step >= 2) {
                                            Text(
                                                text = c.teacher,
                                                fontSize = 8.sp,
                                                lineHeight = 10.sp,
                                                color = Color.White.copy(alpha = 0.85f),
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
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

    // 课程详情卡片
    inspectingCourse?.let { c ->
        val (sTime, eTime) = ScheduleCalculator.slotTimeRange(slots, c.startNode, c.step)
        val wtLabel = when (c.weekType) {
            "odd" -> "单周"
            "even" -> "双周"
            else -> "每周"
        }
        AlertDialog(
            onDismissRequest = { inspectingCourse = null },
            title = {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Box(
                        modifier = Modifier
                            .width(5.dp)
                            .height(22.dp)
                            .clip(CircleShape)
                            .background(safeParseColor(c.colorHex, sem.accent))
                    )
                    Text(c.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = "${ScheduleCalculator.weekdayLabel(c.dayOfWeek)} 第${c.startNode}-${c.startNode + c.step - 1}节 ($sTime-$eTime)",
                        style = PulseType.body,
                        color = sem.textPrimary
                    )
                    Text(
                        text = "教室：${c.room.ifBlank { "未填写" }}",
                        style = PulseType.meta,
                        color = sem.textSecondary
                    )
                    Text(
                        text = "教师：${c.teacher.ifBlank { "未填写" }}",
                        style = PulseType.meta,
                        color = sem.textSecondary
                    )
                    val wkRangeText = if (c.startWeek == c.endWeek) "仅第 ${c.startWeek} 周" else "第 ${c.startWeek}-${c.endWeek} 周"
                    Text(
                        text = "周次：$wkRangeText（$wtLabel）",
                        style = PulseType.meta,
                        color = sem.textSecondary
                    )
                    if (c.note.isNotBlank()) {
                        Text("备注：${c.note}", style = PulseType.caption, color = sem.textMuted)
                    }
                    Spacer(Modifier.height(4.dp))
                    OutlinedButton(
                        onClick = {
                            inspectingCourse = null
                            editingMemo = StudyMemoItem(
                                kind = "exam",
                                courseName = c.name,
                                title = "${c.name} · 期末考试",
                                examDate = String.format(
                                    Locale.US,
                                    "%04d-%02d-%02d",
                                    todayCal.get(Calendar.YEAR),
                                    todayCal.get(Calendar.MONTH) + 1,
                                    todayCal.get(Calendar.DAY_OF_MONTH)
                                ),
                                location = c.room,
                                colorHex = c.colorHex
                            )
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("+ 为本课程添加考试 / 备忘")
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    val target = c
                    inspectingCourse = null
                    editingCourse = target
                }) {
                    Text("编辑")
                }
            },
            dismissButton = {
                Row {
                    TextButton(onClick = {
                        inspectingCourse = null
                        scope.launch(Dispatchers.IO) {
                            val ok = client.deleteCourse(c.id)
                            withContext(Dispatchers.Main) {
                                Toast.makeText(context, if (ok) "已删除课程" else "删除失败", Toast.LENGTH_SHORT).show()
                                if (ok) onScheduleChanged()
                            }
                        }
                    }) {
                        Text("删除", color = sem.dangerText)
                    }
                    TextButton(onClick = { inspectingCourse = null }) {
                        Text("关闭")
                    }
                }
            }
        )
    }

    editingCourse?.let { cur ->
        CourseEditDialog(
            initial = cur,
            onDismiss = { editingCourse = null },
            onSave = { draft ->
                editingCourse = null
                scope.launch(Dispatchers.IO) {
                    val ok = if (draft.id > 0L) {
                        client.updateCourse(draft.id, draft)
                    } else {
                        client.createCourse(draft)
                    }
                    withContext(Dispatchers.Main) {
                        Toast.makeText(context, if (ok) "已保存课程" else "保存失败", Toast.LENGTH_SHORT).show()
                        if (ok) onScheduleChanged()
                    }
                }
            }
        )
    }

    editingMemo?.let { cur ->
        StudyMemoEditDialog(
            initial = cur,
            onDismiss = { editingMemo = null },
            onDelete = if (cur.id > 0L) {
                {
                    editingMemo = null
                    scope.launch(Dispatchers.IO) {
                        val ok = client.deleteStudyMemo(cur.id)
                        withContext(Dispatchers.Main) {
                            Toast.makeText(context, if (ok) "已删除" else "删除失败", Toast.LENGTH_SHORT).show()
                            if (ok) onScheduleChanged()
                        }
                    }
                }
            } else null,
            onSave = { draft ->
                editingMemo = null
                scope.launch(Dispatchers.IO) {
                    val ok = if (draft.id > 0L) {
                        client.updateStudyMemo(draft.id, draft)
                    } else {
                        client.createStudyMemo(draft)
                    }
                    withContext(Dispatchers.Main) {
                        Toast.makeText(context, if (ok) "已保存考试/备忘" else "保存失败", Toast.LENGTH_SHORT).show()
                        if (ok) onScheduleChanged()
                    }
                }
            }
        )
    }

    if (showSettingsDialog) {
        ScheduleSettingsDialog(
            settings = bundle.settings,
            onDismiss = { showSettingsDialog = false },
            onOpenWidgetConfig = {
                showSettingsDialog = false
                onOpenWidgetConfig()
            },
            onSave = { termName, termStart, totalWeeks ->
                showSettingsDialog = false
                scope.launch(Dispatchers.IO) {
                    val ok = client.updateScheduleSettings(
                        termName = termName,
                        termStartDate = termStart,
                        totalWeeks = totalWeeks
                    )
                    withContext(Dispatchers.Main) {
                        Toast.makeText(context, if (ok) "课表设置已保存" else "保存失败", Toast.LENGTH_SHORT).show()
                        if (ok) onScheduleChanged()
                    }
                }
            }
        )
    }

    if (showImportDialog) {
        ScheduleScreenshotImportDialog(
            prefs = prefs,
            initialUris = importPreUris,
            defaultWeek = viewingWeek,
            totalWeeks = bundle.settings.totalWeeks.coerceAtLeast(1),
            onDismiss = {
                showImportDialog = false
                importPreUris = emptyList()
            },
            onImported = {
                showImportDialog = false
                importPreUris = emptyList()
                onScheduleChanged()
            }
        )
    }
}

@Composable
private fun StudyMemoListPane(
    memos: List<StudyMemoItem>,
    onToggleDone: (StudyMemoItem) -> Unit,
    onEditMemo: (StudyMemoItem) -> Unit,
    onAddMemo: () -> Unit,
    onImportExamScreenshot: () -> Unit
) {
    val sem = LocalLedgerColors.current
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 104.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedButton(
                    onClick = onImportExamScreenshot,
                    modifier = Modifier.weight(1f)
                ) {
                    Text("📷 识别考试截图", fontSize = 12.sp)
                }
                Button(
                    onClick = onAddMemo,
                    modifier = Modifier.weight(1f)
                ) {
                    Text("+ 添加考试 / 备忘", fontSize = 12.sp)
                }
            }
        }

        if (memos.isEmpty()) {
            item {
                PulseGroupedSurface {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(28.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text("暂无考试或课程备忘，点上方添加或上传教务考试表截图", style = PulseType.meta, color = sem.textMuted)
                    }
                }
            }
        } else {
            item {
                PulseGroupedSurface {
                    memos.forEachIndexed { idx, memo ->
                        if (idx > 0) PulseInsetDivider(start = 42.dp)
                        val barColor = safeParseColor(memo.colorHex, sem.accent)
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onEditMemo(memo) }
                                .padding(horizontal = 12.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Checkbox(
                                checked = memo.isDone,
                                onCheckedChange = { onToggleDone(memo) }
                            )
                            Box(
                                modifier = Modifier
                                    .width(4.dp)
                                    .height(36.dp)
                                    .clip(CircleShape)
                                    .background(if (memo.isDone) sem.divider else barColor)
                            )
                            Spacer(Modifier.width(10.dp))
                            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    PulseStatusPill(
                                        text = if (memo.kind == "exam") "考试" else "备忘",
                                        tone = if (memo.isDone) PulsePillTone.Neutral else PulsePillTone.Warn
                                    )
                                    Text(
                                        text = memo.title,
                                        style = PulseType.rowTitle,
                                        color = if (memo.isDone) sem.textMuted else sem.textPrimary,
                                        textDecoration = if (memo.isDone) TextDecoration.LineThrough else null,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                val metaLine = buildString {
                                    append(memo.examDate)
                                    if (memo.startTime.isNotBlank()) {
                                        append(" ${memo.startTime}")
                                        if (memo.endTime.isNotBlank()) append("-${memo.endTime}")
                                    }
                                    if (memo.location.isNotBlank()) append(" · ${memo.location}")
                                    if (memo.seat.isNotBlank()) append(" 座位${memo.seat}")
                                }
                                Text(
                                    text = metaLine,
                                    style = PulseType.caption,
                                    color = sem.textMuted,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            if (!memo.isDone && memo.daysLeft in -365..365) {
                                Spacer(Modifier.width(8.dp))
                                val dayTxt = when {
                                    memo.daysLeft < 0 -> "过期"
                                    memo.daysLeft == 0 -> "今天"
                                    else -> "剩${memo.daysLeft}天"
                                }
                                Text(
                                    text = dayTxt,
                                    style = PulseType.label,
                                    fontWeight = FontWeight.Bold,
                                    color = if (memo.daysLeft <= 3) sem.dangerText else sem.warnText
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CourseEditDialog(
    initial: CourseItem,
    onDismiss: () -> Unit,
    onSave: (CourseItem) -> Unit
) {
    val sem = LocalLedgerColors.current
    var name by remember { mutableStateOf(initial.name) }
    var room by remember { mutableStateOf(initial.room) }
    var teacher by remember { mutableStateOf(initial.teacher) }
    var day by remember { mutableIntStateOf(initial.dayOfWeek.coerceIn(1, 7)) }
    var startNodeText by remember { mutableStateOf(initial.startNode.toString()) }
    var stepText by remember { mutableStateOf(initial.step.toString()) }
    var startWeekText by remember { mutableStateOf(initial.startWeek.toString()) }
    var endWeekText by remember { mutableStateOf(initial.endWeek.toString()) }
    var weekType by remember { mutableStateOf(initial.weekType) }
    var colorHex by remember { mutableStateOf(initial.colorHex.ifBlank { COURSE_COLOR_PALETTE[0] }) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (initial.id > 0L) "编辑课程" else "添加课程") },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("课程名称 *") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = room,
                        onValueChange = { room = it },
                        label = { Text("教室") },
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                    OutlinedTextField(
                        value = teacher,
                        onValueChange = { teacher = it },
                        label = { Text("教师") },
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                }
                Text("上课星期", style = PulseType.label, color = sem.textMuted)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    WEEKDAY_HEADERS.forEachIndexed { idx, label ->
                        val dNum = idx + 1
                        FilterChip(
                            selected = day == dNum,
                            onClick = { day = dNum },
                            label = { Text("周$label", fontSize = 11.sp) }
                        )
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = startNodeText,
                        onValueChange = { startNodeText = it.filter { ch -> ch.isDigit() }.take(2) },
                        label = { Text("第几节起") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                    OutlinedTextField(
                        value = stepText,
                        onValueChange = { stepText = it.filter { ch -> ch.isDigit() }.take(1) },
                        label = { Text("连上几节") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = startWeekText,
                        onValueChange = { startWeekText = it.filter { ch -> ch.isDigit() }.take(2) },
                        label = { Text("起始周") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                    OutlinedTextField(
                        value = endWeekText,
                        onValueChange = { endWeekText = it.filter { ch -> ch.isDigit() }.take(2) },
                        label = { Text("结束周") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf("all" to "每周", "odd" to "单周", "even" to "双周").forEach { (wt, label) ->
                        FilterChip(
                            selected = weekType == wt,
                            onClick = { weekType = wt },
                            label = { Text(label, fontSize = 12.sp) }
                        )
                    }
                }
                Text("卡片颜色", style = PulseType.label, color = sem.textMuted)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    COURSE_COLOR_PALETTE.take(7).forEach { hex ->
                        val active = colorHex.equals(hex, ignoreCase = true)
                        Box(
                            modifier = Modifier
                                .size(24.dp)
                                .clip(CircleShape)
                                .background(safeParseColor(hex, sem.accent))
                                .border(
                                    width = if (active) 2.5.dp else 0.75.dp,
                                    color = if (active) sem.textPrimary else Color.White,
                                    shape = CircleShape
                                )
                                .clickable { colorHex = hex }
                        )
                    }
                }
            }
        },
        confirmButton = {
            Button(
                enabled = name.trim().isNotEmpty(),
                onClick = {
                    val sn = (startNodeText.toIntOrNull() ?: 1).coerceIn(1, 14)
                    val st = (stepText.toIntOrNull() ?: 2).coerceIn(1, 6)
                    val sw = (startWeekText.toIntOrNull() ?: 1).coerceIn(1, 30)
                    val ew = (endWeekText.toIntOrNull() ?: 16).coerceIn(sw, 30)
                    onSave(
                        initial.copy(
                            name = name.trim(),
                            room = room.trim(),
                            teacher = teacher.trim(),
                            dayOfWeek = day,
                            startNode = sn,
                            step = st,
                            startWeek = sw,
                            endWeek = ew,
                            weekType = weekType,
                            colorHex = colorHex
                        )
                    )
                }
            ) {
                Text("保存")
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } }
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun StudyMemoEditDialog(
    initial: StudyMemoItem,
    onDismiss: () -> Unit,
    onDelete: (() -> Unit)?,
    onSave: (StudyMemoItem) -> Unit
) {
    val context = LocalContext.current
    val sem = LocalLedgerColors.current
    var kind by remember { mutableStateOf(initial.kind) }
    var title by remember { mutableStateOf(initial.title) }
    var courseName by remember { mutableStateOf(initial.courseName) }
    var examDate by remember { mutableStateOf(initial.examDate) }
    var startTime by remember { mutableStateOf(initial.startTime) }
    var endTime by remember { mutableStateOf(initial.endTime) }
    var location by remember { mutableStateOf(initial.location) }
    var seat by remember { mutableStateOf(initial.seat) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (initial.id > 0L) "编辑考试 / 备忘" else "添加考试 / 备忘") },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf("exam" to "考试", "memo" to "作业/备忘").forEach { (k, label) ->
                        FilterChip(
                            selected = kind == k,
                            onClick = { kind = k },
                            label = { Text(label) }
                        )
                    }
                }
                OutlinedTextField(
                    value = title,
                    onValueChange = { title = it },
                    label = { Text("标题 *（如：商法概论期末考试）") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = courseName,
                    onValueChange = { courseName = it },
                    label = { Text("关联课程（可选）") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(sem.subCardBg)
                        .clickable { openYmdDatePicker(context, examDate) { examDate = it } }
                        .padding(horizontal = 12.dp, vertical = 12.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("日期：$examDate", style = PulseType.body, color = sem.textPrimary)
                    Text("选择日期 ›", style = PulseType.caption, color = sem.accent)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = startTime,
                        onValueChange = { startTime = it },
                        label = { Text("开始(如09:00)") },
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                    OutlinedTextField(
                        value = endTime,
                        onValueChange = { endTime = it },
                        label = { Text("结束(如11:00)") },
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = location,
                        onValueChange = { location = it },
                        label = { Text("地点 / 考场") },
                        singleLine = true,
                        modifier = Modifier.weight(1.4f)
                    )
                    OutlinedTextField(
                        value = seat,
                        onValueChange = { seat = it },
                        label = { Text("座位号") },
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        },
        confirmButton = {
            Button(
                enabled = title.trim().isNotEmpty() && examDate.matches(Regex("\\d{4}-\\d{2}-\\d{2}")),
                onClick = {
                    onSave(
                        initial.copy(
                            kind = kind,
                            courseName = courseName.trim(),
                            title = title.trim(),
                            examDate = examDate.trim(),
                            startTime = startTime.trim(),
                            endTime = endTime.trim(),
                            location = location.trim(),
                            seat = seat.trim()
                        )
                    )
                }
            ) {
                Text("保存")
            }
        },
        dismissButton = {
            Row {
                if (onDelete != null) {
                    TextButton(onClick = onDelete) { Text("删除", color = sem.dangerText) }
                }
                TextButton(onClick = onDismiss) { Text("取消") }
            }
        }
    )
}

@Composable
private fun ScheduleSettingsDialog(
    settings: ScheduleSettings,
    onDismiss: () -> Unit,
    onOpenWidgetConfig: () -> Unit,
    onSave: (termName: String, termStartDate: String, totalWeeks: Int) -> Unit
) {
    val context = LocalContext.current
    val sem = LocalLedgerColors.current
    var termName by remember { mutableStateOf(settings.termName) }
    var termStartDate by remember { mutableStateOf(settings.termStartDate) }
    var totalWeeksText by remember { mutableStateOf(settings.totalWeeks.toString()) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("课表设置与透明小组件") },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                OutlinedButton(
                    onClick = onOpenWidgetConfig,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("调整 2×2 桌面小组件透明度与字色 ›")
                }

                HorizontalDivider(thickness = 0.75.dp, color = sem.divider)

                OutlinedTextField(
                    value = termName,
                    onValueChange = { termName = it },
                    label = { Text("学期名称（显示在小组件左上角）") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(sem.subCardBg)
                        .clickable { openYmdDatePicker(context, termStartDate) { termStartDate = it } }
                        .padding(horizontal = 12.dp, vertical = 12.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("第一周周一：$termStartDate", style = PulseType.body, color = sem.textPrimary)
                    Text("修改 ›", style = PulseType.caption, color = sem.accent)
                }
                OutlinedTextField(
                    value = totalWeeksText,
                    onValueChange = { totalWeeksText = it.filter { ch -> ch.isDigit() }.take(2) },
                    label = { Text("学期总周数") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                Text("当前 1~10 节精确作息", style = PulseType.label, color = sem.textMuted)
                val slots = settings.timeSlots.ifEmpty { DEFAULT_TIME_SLOTS }
                Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    slots.forEach { slot ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text("第 ${slot.node} 节", style = PulseType.caption, color = sem.textSecondary)
                            Text("${slot.start} - ${slot.end}", style = PulseType.caption, color = sem.textMuted)
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val tw = (totalWeeksText.toIntOrNull() ?: 20).coerceIn(1, 30)
                    onSave(termName.trim(), termStartDate.trim(), tw)
                }
            ) {
                Text("保存设置")
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } }
    )
}

/**
 * 教务系统课表/考试截图 AI 一键识别与自动排版导入弹窗（支持一次多张截图与跨图去重合并）
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ScheduleScreenshotImportDialog(
    prefs: Prefs,
    initialUris: List<Uri> = emptyList(),
    defaultWeek: Int = 1,
    totalWeeks: Int = 20,
    onDismiss: () -> Unit,
    onImported: () -> Unit
) {
    val context = LocalContext.current
    val sem = LocalLedgerColors.current
    val scope = rememberCoroutineScope()
    val client = remember(prefs) { BackendClient(prefs) }
    val safeTotalWeeks = totalWeeks.coerceIn(1, 30)

    var selectedUris by remember { mutableStateOf(initialUris.take(12)) }
    var hint by remember { mutableStateOf("auto") } // auto | timetable | weekly_only | exam
    var autoDetectShotWeek by remember { mutableStateOf(true) }
    var manualTargetWeek by remember(defaultWeek, safeTotalWeeks) {
        mutableIntStateOf(defaultWeek.coerceIn(1, safeTotalWeeks))
    }
    var isParsing by remember { mutableStateOf(false) }
    var parseProgressText by remember { mutableStateOf("") }
    var isImporting by remember { mutableStateOf(false) }
    var errorMsg by remember { mutableStateOf<String?>(null) }

    var parsedCourses by remember { mutableStateOf<List<CourseItem>>(emptyList()) }
    var parsedMemos by remember { mutableStateOf<List<StudyMemoItem>>(emptyList()) }
    var selectedCourseIdx by remember { mutableStateOf<Set<Int>>(emptySet()) }
    var selectedMemoIdx by remember { mutableStateOf<Set<Int>>(emptySet()) }
    var termName by remember { mutableStateOf("") }
    var replaceExistingCourses by remember { mutableStateOf(false) }
    var recognizedBy by remember { mutableStateOf("") }
    var failedShots by remember { mutableIntStateOf(0) }
    var appendOnNextPick by remember { mutableStateOf(false) }

    fun startAnalyzeBatch(uris: List<Uri>, appendToExisting: Boolean) {
        val batch = uris.distinct().take(12)
        if (batch.isEmpty()) return
        val newUris = if (appendToExisting) {
            (selectedUris + batch).distinct().take(12)
        } else {
            batch
        }
        val toProcess = if (appendToExisting) batch.filter { it !in selectedUris }.ifEmpty { batch } else batch
        selectedUris = newUris
        isParsing = true
        errorMsg = null
        if (!appendToExisting) {
            parsedCourses = emptyList()
            parsedMemos = emptyList()
            selectedCourseIdx = emptySet()
            selectedMemoIdx = emptySet()
            termName = ""
            recognizedBy = ""
            failedShots = 0
        }

        scope.launch {
            var accCourses = if (appendToExisting) parsedCourses else emptyList()
            var accMemos = if (appendToExisting) parsedMemos else emptyList()
            var accTerm = termName
            var lastEngine = recognizedBy
            var localFails = if (appendToExisting) failedShots else 0
            var lastErr: String? = null

            toProcess.forEachIndexed { idx, uri ->
                val ocrLines = runCatching { recognizeScreenshotVisualLines(context, uri) }.getOrDefault(emptyList())
                val shotWeek = if (hint == "weekly_only") {
                    if (autoDetectShotWeek) {
                        (ScheduleCalculator.extractWeekNumberFromOcr(ocrLines) ?: manualTargetWeek).coerceIn(1, 30)
                    } else {
                        manualTargetWeek.coerceIn(1, 30)
                    }
                } else {
                    null
                }
                parseProgressText = if (shotWeek != null) {
                    "正在识别第 ${idx + 1} / ${toProcess.size} 张截图（归入第 ${shotWeek} 周）..."
                } else {
                    "正在识别第 ${idx + 1} / ${toProcess.size} 张截图（自动跨图去重）..."
                }
                val b64 = withContext(Dispatchers.IO) { encodeImageUriToCompressedBase64(context, uri) }
                val (res, err) = withContext(Dispatchers.IO) {
                    client.parseScheduleScreenshot(b64, "image/jpeg", ocrLines, hint)
                }
                if (res == null) {
                    localFails++
                    if (err != null) lastErr = err
                } else {
                    if (res.courses.isEmpty() && res.memos.isEmpty()) {
                        localFails++
                    }
                    val adjustedCourses = if (shotWeek != null) {
                        res.courses.map { c ->
                            c.copy(startWeek = shotWeek, endWeek = shotWeek, weekType = "all")
                        }
                    } else {
                        res.courses
                    }
                    accCourses = ScheduleCalculator.mergeParsedCourses(accCourses, adjustedCourses)
                    accMemos = ScheduleCalculator.mergeParsedMemos(accMemos, res.memos)
                    if (accTerm.isBlank() && res.termName.isNotBlank()) accTerm = res.termName
                    if (res.recognizedBy.isNotBlank()) lastEngine = res.recognizedBy

                    parsedCourses = accCourses
                    parsedMemos = accMemos
                    selectedCourseIdx = accCourses.indices.toSet()
                    selectedMemoIdx = accMemos.indices.toSet()
                }
            }

            termName = accTerm
            recognizedBy = lastEngine
            failedShots = localFails
            isParsing = false
            parseProgressText = ""
            if (accCourses.isEmpty() && accMemos.isEmpty()) {
                errorMsg = lastErr ?: "未从所选 ${selectedUris.size} 张截图里识别出课表或考试安排，可切换顶部类型后重试"
            }
        }
    }

    val pickMultiLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.GetMultipleContents()
    ) { uris ->
        if (uris.isNotEmpty()) {
            startAnalyzeBatch(uris, appendToExisting = appendOnNextPick)
        }
    }

    LaunchedEffect(initialUris) {
        if (initialUris.isNotEmpty()) {
            startAnalyzeBatch(initialUris, appendToExisting = false)
        }
    }

    val maxDialogHeight = (LocalConfiguration.current.screenHeightDp * 0.88f).dp.coerceAtLeast(420.dp)

    Dialog(
        onDismissRequest = { if (!isParsing && !isImporting) onDismiss() },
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
                        Text("教务截图智能排版导入", style = PulseType.titleSmall, color = sem.textPrimary)
                        Text(
                            text = "支持一次多选教务课表或考试截图（最多 12 张，自动跨图去重合并）",
                            style = PulseType.caption,
                            color = sem.textMuted
                        )
                    }
                    TextButton(enabled = !isParsing && !isImporting, onClick = onDismiss) {
                        Text("关闭")
                    }
                }

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f, fill = false)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        listOf(
                            "auto" to "自动识别",
                            "timetable" to "整学期教务课表",
                            "weekly_only" to "单周课表（按周）",
                            "exam" to "考试安排"
                        ).forEach { (k, label) ->
                            FilterChip(
                                selected = hint == k,
                                onClick = { hint = k },
                                label = { Text(label, fontSize = 12.sp) }
                            )
                        }
                    }

                    val hintDesc = when (hint) {
                        "timetable" -> "教务系统总课表：导入整个学期（保留每门课 1-16 周与单双周）"
                        "weekly_only" -> "仅导入到对应单周：多选不同周截图时，自动按图上「第X周」分别归位"
                        "exam" -> "提取考试日期、时间、考场与座位号并自动加入备忘"
                        else -> "自动识别整学期课表与考试；若只导某一周请点「单周课表（按周）」"
                    }
                    Text(hintDesc, style = PulseType.caption, color = sem.textMuted)

                    if (hint == "weekly_only") {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .background(sem.subCardBg)
                                .padding(horizontal = 10.dp, vertical = 8.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text("自动识别图上「第X周」", style = PulseType.caption, color = sem.textSecondary)
                                Switch(checked = autoDetectShotWeek, onCheckedChange = { autoDetectShotWeek = it })
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = if (autoDetectShotWeek) "未识别到周次时归入" else "全部强制导入到",
                                    style = PulseType.caption,
                                    color = sem.textSecondary
                                )
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    Text(
                                        text = "‹",
                                        style = PulseType.titleSmall,
                                        color = sem.textMuted,
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(6.dp))
                                            .clickable { manualTargetWeek = (manualTargetWeek - 1).coerceAtLeast(1) }
                                            .padding(horizontal = 8.dp, vertical = 2.dp)
                                    )
                                    Text(
                                        text = "第 $manualTargetWeek 周",
                                        style = PulseType.label,
                                        color = sem.accent
                                    )
                                    Text(
                                        text = "›",
                                        style = PulseType.titleSmall,
                                        color = sem.textMuted,
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(6.dp))
                                            .clickable { manualTargetWeek = (manualTargetWeek + 1).coerceAtMost(safeTotalWeeks) }
                                            .padding(horizontal = 8.dp, vertical = 2.dp)
                                    )
                                }
                            }
                        }
                    }

                    if (selectedUris.isEmpty()) {
                        Button(
                            enabled = !isParsing && !isImporting,
                            onClick = {
                                appendOnNextPick = false
                                pickMultiLauncher.launch("image/*")
                            },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("选择教务截图（支持多张）")
                        }
                    } else {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            OutlinedButton(
                                enabled = !isParsing && !isImporting && selectedUris.size < 12,
                                onClick = {
                                    appendOnNextPick = true
                                    pickMultiLauncher.launch("image/*")
                                },
                                modifier = Modifier.weight(1f)
                            ) {
                                Text("+ 追加更多截图", fontSize = 12.sp, maxLines = 1)
                            }
                            OutlinedButton(
                                enabled = !isParsing && !isImporting,
                                onClick = {
                                    appendOnNextPick = false
                                    pickMultiLauncher.launch("image/*")
                                },
                                modifier = Modifier.weight(1f)
                            ) {
                                Text("重选（已选${selectedUris.size}张）", fontSize = 12.sp, maxLines = 1)
                            }
                        }
                        if (!isParsing && !isImporting) {
                            TextButton(
                                onClick = { startAnalyzeBatch(selectedUris, appendToExisting = false) },
                                modifier = Modifier.align(Alignment.End),
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)
                            ) {
                                Text("按当前模式重新识别已选截图", fontSize = 12.sp)
                            }
                        }
                    }

                    when {
                        isParsing -> {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 24.dp),
                                horizontalArrangement = Arrangement.Center,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                CircularProgressIndicator(strokeWidth = 2.dp, modifier = Modifier.size(22.dp))
                                Spacer(Modifier.width(10.dp))
                                Text(
                                    text = parseProgressText.ifBlank { "正在定位课表坐标并自动排版..." },
                                    style = PulseType.meta,
                                    color = sem.textSecondary
                                )
                            }
                        }

                        errorMsg != null -> {
                            Text(errorMsg!!, style = PulseType.meta, color = sem.dangerText)
                        }

                        parsedCourses.isNotEmpty() || parsedMemos.isNotEmpty() -> {
                            val summaryLine = buildString {
                                append("已解析 ${selectedUris.size} 张截图")
                                if (failedShots > 0) append("（$failedShots 张未提取到内容）")
                                if (recognizedBy.isNotBlank()) append(" · $recognizedBy")
                            }
                            Text(summaryLine, style = PulseType.caption, color = sem.textMuted)
                            if (parsedCourses.isNotEmpty()) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text("覆盖当前旧课表（重排整学期时开启）", style = PulseType.caption, color = sem.textSecondary)
                                    Switch(checked = replaceExistingCourses, onCheckedChange = { replaceExistingCourses = it })
                                }
                            }

                            if (parsedCourses.isNotEmpty()) {
                                Text("识别到课程（${selectedCourseIdx.size}/${parsedCourses.size}）", style = PulseType.label, color = sem.accent)
                                parsedCourses.forEachIndexed { idx, c ->
                                    val checked = idx in selectedCourseIdx
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clip(RoundedCornerShape(10.dp))
                                            .background(sem.subCardBg)
                                            .clickable {
                                                selectedCourseIdx = if (checked) selectedCourseIdx - idx else selectedCourseIdx + idx
                                            }
                                            .padding(horizontal = 8.dp, vertical = 6.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Checkbox(
                                            checked = checked,
                                            onCheckedChange = {
                                                selectedCourseIdx = if (it) selectedCourseIdx + idx else selectedCourseIdx - idx
                                            }
                                        )
                                        Box(
                                            modifier = Modifier
                                                .width(4.dp)
                                                .height(28.dp)
                                                .clip(CircleShape)
                                                .background(safeParseColor(c.colorHex, sem.accent))
                                        )
                                        Spacer(Modifier.width(8.dp))
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                text = "${c.name}${if (c.room.isNotBlank()) " @${c.room}" else ""}",
                                                style = PulseType.label,
                                                fontWeight = FontWeight.SemiBold,
                                                color = sem.textPrimary,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                            val wkLabel = if (c.startWeek == c.endWeek) {
                                                "仅第${c.startWeek}周"
                                            } else {
                                                val suffix = when (c.weekType) {
                                                    "odd" -> "·单周"
                                                    "even" -> "·双周"
                                                    else -> ""
                                                }
                                                "${c.startWeek}-${c.endWeek}周$suffix"
                                            }
                                            Text(
                                                text = "${ScheduleCalculator.weekdayLabel(c.dayOfWeek)} 第${c.startNode}-${c.startNode + c.step - 1}节 · $wkLabel",
                                                style = PulseType.caption,
                                                color = sem.textMuted
                                            )
                                        }
                                    }
                                }
                            }

                            if (parsedMemos.isNotEmpty()) {
                                Text("识别到考试 / 备忘（${selectedMemoIdx.size}/${parsedMemos.size}）", style = PulseType.label, color = sem.warnText)
                                parsedMemos.forEachIndexed { idx, m ->
                                    val checked = idx in selectedMemoIdx
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clip(RoundedCornerShape(10.dp))
                                            .background(sem.subCardBg)
                                            .clickable {
                                                selectedMemoIdx = if (checked) selectedMemoIdx - idx else selectedMemoIdx + idx
                                            }
                                            .padding(horizontal = 8.dp, vertical = 6.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Checkbox(
                                            checked = checked,
                                            onCheckedChange = {
                                                selectedMemoIdx = if (it) selectedMemoIdx + idx else selectedMemoIdx - idx
                                            }
                                        )
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                text = m.title,
                                                style = PulseType.label,
                                                fontWeight = FontWeight.SemiBold,
                                                color = sem.textPrimary,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                            Text(
                                                text = "${m.examDate} ${m.startTime}${if (m.location.isNotBlank()) " · ${m.location}" else ""}${if (m.seat.isNotBlank()) " 座位${m.seat}" else ""}",
                                                style = PulseType.caption,
                                                color = sem.textMuted
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                if (!isParsing && (parsedCourses.isNotEmpty() || parsedMemos.isNotEmpty())) {
                    HorizontalDivider(thickness = 0.75.dp, color = sem.divider)
                    Button(
                        enabled = !isImporting && (selectedCourseIdx.isNotEmpty() || selectedMemoIdx.isNotEmpty()),
                        onClick = {
                            isImporting = true
                            scope.launch(Dispatchers.IO) {
                                val chosenCourses = parsedCourses.filterIndexed { i, _ -> i in selectedCourseIdx }
                                val chosenMemos = parsedMemos.filterIndexed { i, _ -> i in selectedMemoIdx }
                                var cIns = 0
                                var mIns = 0
                                var ok = true
                                if (chosenCourses.isNotEmpty()) {
                                    val (cOk, cnt) = client.importCoursesBatch(
                                        courses = chosenCourses,
                                        replaceAll = replaceExistingCourses,
                                        termName = termName.takeIf { it.isNotBlank() }
                                    )
                                    ok = ok && cOk
                                    cIns = cnt
                                }
                                if (chosenMemos.isNotEmpty()) {
                                    val (mOk, cnt) = client.importStudyMemosBatch(chosenMemos)
                                    ok = ok && mOk
                                    mIns = cnt
                                }
                                withContext(Dispatchers.Main) {
                                    isImporting = false
                                    if (ok) {
                                        Toast.makeText(
                                            context,
                                            "已导入 ${cIns} 门课程、${mIns} 项考试/备忘",
                                            Toast.LENGTH_SHORT
                                        ).show()
                                        onImported()
                                    } else {
                                        Toast.makeText(context, "导入失败，请检查网络连接", Toast.LENGTH_SHORT).show()
                                    }
                                }
                            }
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        val totalChosen = selectedCourseIdx.size + selectedMemoIdx.size
                        Text(if (isImporting) "正在写入并同步桌面小组件..." else "确认导入（已选 $totalChosen 项）并刷新小组件")
                    }
                }
            }
        }
    }
}
