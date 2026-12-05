package com.autoledger.data

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.util.Calendar
import java.util.Locale
import java.util.concurrent.TimeUnit

data class TimeSlotItem(
    val node: Int,
    val start: String,
    val end: String
)

data class ScheduleSettings(
    val termName: String = DEFAULT_TERM_NAME,
    val termStartDate: String = DEFAULT_TERM_START,
    val totalWeeks: Int = DEFAULT_TOTAL_WEEKS,
    val timeSlots: List<TimeSlotItem> = DEFAULT_TIME_SLOTS
)

data class CourseItem(
    val id: Long = 0L,
    val name: String,
    val room: String = "",
    val teacher: String = "",
    val dayOfWeek: Int, // 1=周一 .. 7=周日
    val startNode: Int,
    val step: Int = 2,
    val startWeek: Int = 1,
    val endWeek: Int = 16,
    val weekType: String = "all", // all | odd | even
    val colorHex: String = "#68D9BA",
    val note: String = ""
)

data class StudyMemoItem(
    val id: Long = 0L,
    val kind: String = "exam", // exam | memo
    val courseName: String = "",
    val title: String,
    val examDate: String, // YYYY-MM-DD
    val startTime: String = "",
    val endTime: String = "",
    val location: String = "",
    val seat: String = "",
    val remindDaysBefore: Int = 3,
    val isDone: Boolean = false,
    val colorHex: String = "#68D9BA",
    val note: String = "",
    val daysLeft: Int = 999,
    val isOverdue: Boolean = false,
    val isDueSoon: Boolean = false
)

data class ScheduleBundle(
    val settings: ScheduleSettings = ScheduleSettings(),
    val courses: List<CourseItem> = emptyList(),
    val memos: List<StudyMemoItem> = emptyList()
)

data class ScheduleScreenshotParseResult(
    val mode: String = "timetable", // timetable | exam | mixed
    val termName: String = "",
    val courses: List<CourseItem> = emptyList(),
    val memos: List<StudyMemoItem> = emptyList(),
    val recognizedBy: String = ""
)

data class WidgetCourseEntry(
    val title: String,
    val room: String,
    val timeRange: String,
    val colorHex: String,
    val subLine: String,
    val nodeLabel: String = ""
)

data class WidgetCourseState(
    val termName: String,
    val dateLabel: String,
    val weekdayLabel: String,
    val hasCourse: Boolean,
    val courseTitle: String,
    val courseRoom: String,
    val courseTime: String,
    val colorHex: String,
    val footerText: String,
    val courses: List<WidgetCourseEntry> = emptyList(),
    val scrollHint: Boolean = false
)

data class WidgetLedgerSnapshot(
    val monthNetExpenseCents: Long = 0L,
    val hideAmounts: Boolean = false,
    val updatedAt: Long = 0L
)

const val DEFAULT_TERM_NAME = "大二上"
const val DEFAULT_TERM_START = "2026-08-31"
const val DEFAULT_TOTAL_WEEKS = 20

/** 严格按用户课表作息时间表（1~10 节） */
val DEFAULT_TIME_SLOTS: List<TimeSlotItem> = listOf(
    TimeSlotItem(1, "08:00", "08:45"),
    TimeSlotItem(2, "08:50", "09:35"),
    TimeSlotItem(3, "10:05", "10:50"),
    TimeSlotItem(4, "10:55", "11:40"),
    TimeSlotItem(5, "13:30", "14:15"),
    TimeSlotItem(6, "14:20", "15:05"),
    TimeSlotItem(7, "15:35", "16:20"),
    TimeSlotItem(8, "16:25", "17:10"),
    TimeSlotItem(9, "18:30", "19:15"),
    TimeSlotItem(10, "19:20", "20:05")
)

val COURSE_COLOR_PALETTE: List<String> = listOf(
    "#68D9BA",
    "#6498CC",
    "#E397AA",
    "#F0B66B",
    "#EF7C90",
    "#BFA2F0",
    "#7ADDC3",
    "#7AA2F2",
    "#E5A97C",
    "#88B9D6"
)

object ScheduleCalculator {

    private val WEEKDAY_CN = arrayOf("", "周一", "周二", "周三", "周四", "周五", "周六", "周日")

    fun pickCourseColor(name: String): String {
        val clean = name.trim()
        if (clean.isEmpty()) return COURSE_COLOR_PALETTE[0]
        var h = 0
        for (ch in clean) h = h * 31 + ch.code
        val idx = kotlin.math.abs(h) % COURSE_COLOR_PALETTE.size
        return COURSE_COLOR_PALETTE[idx]
    }

    fun weekdayLabel(dayOfWeek: Int): String =
        WEEKDAY_CN.getOrElse(dayOfWeek) { "周一" }

    fun parseYmd(ymd: String): Triple<Int, Int, Int>? {
        val parts = ymd.trim().split("-")
        if (parts.size != 3) return null
        val y = parts[0].toIntOrNull() ?: return null
        val m = parts[1].toIntOrNull() ?: return null
        val d = parts[2].toIntOrNull() ?: return null
        if (m !in 1..12 || d !in 1..31) return null
        return Triple(y, m, d)
    }

    private fun epochDayUtc(year: Int, month1to12: Int, day: Int): Long {
        val cal = Calendar.getInstance(java.util.TimeZone.getTimeZone("UTC")).apply {
            set(Calendar.YEAR, year)
            set(Calendar.MONTH, month1to12 - 1)
            set(Calendar.DAY_OF_MONTH, day)
            set(Calendar.HOUR_OF_DAY, 12)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        return TimeUnit.MILLISECONDS.toDays(cal.timeInMillis)
    }

    /** 基于开学第一周周一日期计算指定公历日期所在的教学周（第 1 周起） */
    fun weekNumberForDate(termStartDate: String, year: Int, month1to12: Int, day: Int): Int {
        val start = parseYmd(termStartDate) ?: return 1
        val diffDays = epochDayUtc(year, month1to12, day) - epochDayUtc(start.first, start.second, start.third)
        val weekOffset = Math.floorDiv(diffDays, 7L).toInt()
        return weekOffset + 1
    }

    /** ISO 星期几：1=周一 .. 7=周日 */
    fun dayOfWeekIso(year: Int, month1to12: Int, day: Int): Int {
        val cal = Calendar.getInstance().apply {
            set(Calendar.YEAR, year)
            set(Calendar.MONTH, month1to12 - 1)
            set(Calendar.DAY_OF_MONTH, day)
        }
        return when (cal.get(Calendar.DAY_OF_WEEK)) {
            Calendar.MONDAY -> 1
            Calendar.TUESDAY -> 2
            Calendar.WEDNESDAY -> 3
            Calendar.THURSDAY -> 4
            Calendar.FRIDAY -> 5
            Calendar.SATURDAY -> 6
            else -> 7
        }
    }

    fun coursesForWeek(bundle: ScheduleBundle, weekNum: Int): List<CourseItem> {
        if (weekNum <= 0) return emptyList()
        return bundle.courses.filter { c ->
            weekNum in c.startWeek..c.endWeek && when (c.weekType.lowercase()) {
                "odd" -> weekNum % 2 == 1
                "even" -> weekNum % 2 == 0
                else -> true
            }
        }.sortedWith(compareBy<CourseItem> { it.dayOfWeek }.thenBy { it.startNode }.thenBy { it.id })
    }

    fun coursesForDate(bundle: ScheduleBundle, year: Int, month1to12: Int, day: Int): List<CourseItem> {
        val wk = weekNumberForDate(bundle.settings.termStartDate, year, month1to12, day)
        if (wk < 1 || wk > bundle.settings.totalWeeks.coerceAtLeast(1)) return emptyList()
        val isoDow = dayOfWeekIso(year, month1to12, day)
        return coursesForWeek(bundle, wk).filter { it.dayOfWeek == isoDow }
    }

    fun memosForDate(bundle: ScheduleBundle, year: Int, month1to12: Int, day: Int): List<StudyMemoItem> {
        val targetYmd = String.format(Locale.US, "%04d-%02d-%02d", year, month1to12, day)
        return bundle.memos.filter { !it.isDone && it.examDate.startsWith(targetYmd) }
            .sortedWith(compareBy<StudyMemoItem> { it.startTime }.thenBy { it.id })
    }

    fun slotTimeRange(slots: List<TimeSlotItem>, startNode: Int, step: Int): Pair<String, String> {
        val effSlots = if (slots.isNotEmpty()) slots else DEFAULT_TIME_SLOTS
        val endNode = (startNode + step - 1).coerceAtLeast(startNode)
        val s = effSlots.firstOrNull { it.node == startNode }?.start ?: DEFAULT_TIME_SLOTS.getOrNull(startNode - 1)?.start ?: "08:00"
        val e = effSlots.firstOrNull { it.node == endNode }?.end ?: DEFAULT_TIME_SLOTS.getOrNull(endNode - 1)?.end ?: "09:35"
        return s to e
    }

    private fun hhmmToMinutes(hhmm: String): Int? {
        val parts = hhmm.trim().split(":")
        if (parts.size != 2) return null
        val h = parts[0].toIntOrNull() ?: return null
        val m = parts[1].toIntOrNull() ?: return null
        return h * 60 + m
    }

    /** 计算 2×2 款式 B 桌面小组件当前展示课程状态 */
    fun computeWidgetCourseState(bundle: ScheduleBundle, nowMillis: Long = System.currentTimeMillis()): WidgetCourseState {
        val cal = Calendar.getInstance().apply { timeInMillis = nowMillis }
        val y = cal.get(Calendar.YEAR)
        val m = cal.get(Calendar.MONTH) + 1
        val d = cal.get(Calendar.DAY_OF_MONTH)
        val nowMinutes = cal.get(Calendar.HOUR_OF_DAY) * 60 + cal.get(Calendar.MINUTE)

        val dateLabel = "$m.$d"
        val dow = dayOfWeekIso(y, m, d)
        val weekdayStr = weekdayLabel(dow)
        val termName = bundle.settings.termName.ifBlank { DEFAULT_TERM_NAME }

        val todayCourses = coursesForDate(bundle, y, m, d)
        val slots = bundle.settings.timeSlots.ifEmpty { DEFAULT_TIME_SLOTS }

        val remainingToday = todayCourses.filter { c ->
            val (_, endStr) = slotTimeRange(slots, c.startNode, c.step)
            val endMin = hhmmToMinutes(endStr) ?: 1440
            endMin > nowMinutes
        }

        if (remainingToday.isNotEmpty()) {
            val entries = remainingToday.map { c ->
                val (cs, ce) = slotTimeRange(slots, c.startNode, c.step)
                val nodeLabel = if (c.step <= 1) "${c.startNode}节" else "${c.startNode}-${c.startNode + c.step - 1}节"
                val cleanRoom = c.room.trim()
                val roomStr = cleanRoom.ifBlank { "第${nodeLabel}" }
                val sub = if (cleanRoom.isNotEmpty()) "$cs-$ce\n$cleanRoom" else "$cs-$ce"
                WidgetCourseEntry(
                    title = c.name,
                    room = roomStr,
                    timeRange = "$cs - $ce",
                    colorHex = c.colorHex,
                    subLine = sub,
                    nodeLabel = nodeLabel
                )
            }
            val first = entries.first()
            val footer = when {
                entries.size > 2 -> "今日${entries.size}节 · 上下滑动 >"
                entries.size == 2 -> "今日共 2 节 >"
                else -> "课表与考试 >"
            }
            return WidgetCourseState(
                termName = termName,
                dateLabel = dateLabel,
                weekdayLabel = weekdayStr,
                hasCourse = true,
                courseTitle = first.title,
                courseRoom = first.room,
                courseTime = first.timeRange,
                colorHex = first.colorHex,
                footerText = footer,
                courses = entries,
                scrollHint = entries.size > 2
            )
        }

        // 今日已无剩余课程（或原本无课）：往后查找最近 7 天有课的一天预告其全部课程
        var previewLabel = termName
        var previewList: List<CourseItem> = emptyList()
        var previewDayText = ""
        for (offset in 1..7) {
            val fCal = Calendar.getInstance().apply {
                timeInMillis = nowMillis
                add(Calendar.DAY_OF_YEAR, offset)
            }
            val list = coursesForDate(
                bundle,
                fCal.get(Calendar.YEAR),
                fCal.get(Calendar.MONTH) + 1,
                fCal.get(Calendar.DAY_OF_MONTH)
            )
            if (list.isNotEmpty()) {
                previewList = list
                val fDow = dayOfWeekIso(
                    fCal.get(Calendar.YEAR),
                    fCal.get(Calendar.MONTH) + 1,
                    fCal.get(Calendar.DAY_OF_MONTH)
                )
                previewDayText = if (offset == 1) "明日" else weekdayLabel(fDow)
                if (offset == 1) previewLabel = "明日预告" else previewLabel = "${previewDayText}预告"
                break
            }
        }

        if (previewList.isNotEmpty()) {
            val entries = previewList.map { c ->
                val (cs, ce) = slotTimeRange(slots, c.startNode, c.step)
                val nodeLabel = if (c.step <= 1) "${c.startNode}节" else "${c.startNode}-${c.startNode + c.step - 1}节"
                val cleanRoom = c.room.trim()
                val roomShow = buildString {
                    if (cleanRoom.isNotEmpty()) append(cleanRoom)
                    else append("第${nodeLabel}")
                    if (previewDayText != "明日") append(" · $previewDayText")
                }
                val sub = buildString {
                    append("$cs-$ce")
                    if (previewDayText != "明日") append(" · $previewDayText")
                    if (cleanRoom.isNotEmpty()) {
                        append("\n$cleanRoom")
                    }
                }
                WidgetCourseEntry(
                    title = c.name,
                    room = roomShow,
                    timeRange = "$cs - $ce",
                    colorHex = c.colorHex,
                    subLine = sub,
                    nodeLabel = nodeLabel
                )
            }
            val first = entries.first()
            val footer = when {
                entries.size > 2 -> "${previewDayText}${entries.size}节 · 上下滑动 >"
                todayCourses.isEmpty() -> "今日无课 · 预告 >"
                else -> "今日已结课 >"
            }
            return WidgetCourseState(
                termName = previewLabel,
                dateLabel = dateLabel,
                weekdayLabel = weekdayStr,
                hasCourse = true,
                courseTitle = first.title,
                courseRoom = first.room,
                courseTime = first.timeRange,
                colorHex = first.colorHex,
                footerText = footer,
                courses = entries,
                scrollHint = entries.size > 2
            )
        }

        val pendingMemos = bundle.memos.count { !it.isDone }
        return WidgetCourseState(
            termName = termName,
            dateLabel = dateLabel,
            weekdayLabel = weekdayStr,
            hasCourse = false,
            courseTitle = if (bundle.courses.isEmpty()) "待导入课表" else "近期无课",
            courseRoom = if (bundle.courses.isEmpty()) "点此上传教务截图" else "轻松休息 · 注意备考",
            courseTime = if (pendingMemos > 0) "${pendingMemos} 项考试/备忘待办" else "点击查看课表与日历",
            colorHex = "#68D9BA",
            footerText = "课表与考试 >"
        )
    }

    /**
     * 计算桌面小组件的下一次精确刷新时间戳：
     * - 若今日还有尚未下课的课程，取最早一门下课后 +1 分钟（准点从当前课切走或切到明日预告）；
     * - 若今日已无剩余课程或原本无课，则返回次日 00:01；
     * - 至少延后 60 秒防止边界高频触发。
     */
    fun computeNextRefreshTimeMillis(bundle: ScheduleBundle, nowMillis: Long = System.currentTimeMillis()): Long {
        val cal = Calendar.getInstance().apply { timeInMillis = nowMillis }
        val y = cal.get(Calendar.YEAR)
        val m = cal.get(Calendar.MONTH) + 1
        val d = cal.get(Calendar.DAY_OF_MONTH)
        val nowMinutes = cal.get(Calendar.HOUR_OF_DAY) * 60 + cal.get(Calendar.MINUTE)

        val dayStartMillis = Calendar.getInstance().apply {
            timeInMillis = nowMillis
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis

        val tomorrowTickMillis = Calendar.getInstance().apply {
            timeInMillis = dayStartMillis
            add(Calendar.DAY_OF_YEAR, 1)
            set(Calendar.MINUTE, 1)
        }.timeInMillis

        val slots = bundle.settings.timeSlots.ifEmpty { DEFAULT_TIME_SLOTS }
        val nextEndMinutes = coursesForDate(bundle, y, m, d)
            .mapNotNull { c ->
                val (_, endStr) = slotTimeRange(slots, c.startNode, c.step)
                hhmmToMinutes(endStr)?.takeIf { it > nowMinutes }
            }
            .minOrNull()

        val candidate = if (nextEndMinutes != null) {
            minOf(dayStartMillis + (nextEndMinutes + 1) * 60_000L, tomorrowTickMillis)
        } else {
            tomorrowTickMillis
        }
        return candidate.coerceAtLeast(nowMillis + 60_000L)
    }

    /** 从单周课表截图 OCR 文本中提取「第 X 周」（自动排除 1-16周 等范围标记） */
    fun extractWeekNumberFromOcr(ocrLines: List<String>): Int? {
        val rangeRegex = Regex("\\d{1,2}\\s*[-~到至]\\s*\\d{1,2}\\s*周")
        val weekRegex = Regex("第\\s*(\\d{1,2})\\s*周")
        for (raw in ocrLines) {
            val cleaned = rangeRegex.replace(raw, " ")
            val m = weekRegex.find(cleaned) ?: continue
            val w = m.groupValues[1].toIntOrNull() ?: continue
            if (w in 1..30) return w
        }
        return null
    }

    /**
     * 多张教务截图解析结果跨图合并去重：
     * - 同一门课在重叠或连续周次区间（如 W1-8 + W9-16、W14 + W15）自动合并为连续区间；
     * - 非连续单周（如仅导入第 14 周与第 16 周）各自独立保留，不错误填满中间未上课时周次。
     */
    fun mergeParsedCourses(existing: List<CourseItem>, incoming: List<CourseItem>): List<CourseItem> {
        val grouped = LinkedHashMap<String, MutableList<CourseItem>>()
        fun addRaw(item: CourseItem) {
            val cleanName = item.name.trim()
            if (cleanName.isEmpty()) return
            val wt = item.weekType.trim().lowercase().ifEmpty { "all" }
            val sw = item.startWeek.coerceIn(1, 30)
            val ew = item.endWeek.coerceIn(sw, 30)
            val norm = item.copy(
                name = cleanName,
                room = item.room.trim(),
                teacher = item.teacher.trim(),
                startWeek = sw,
                endWeek = ew,
                weekType = wt,
                note = item.note.trim()
            )
            val key = "${cleanName.lowercase()}|${norm.dayOfWeek}|${norm.startNode}|$wt"
            grouped.getOrPut(key) { mutableListOf() }.add(norm)
        }
        existing.forEach(::addRaw)
        incoming.forEach(::addRaw)

        val out = mutableListOf<CourseItem>()
        grouped.values.forEach { bucket ->
            val sorted = bucket.sortedWith(compareBy<CourseItem> { it.startWeek }.thenBy { it.endWeek })
            val merged = mutableListOf<CourseItem>()
            for (item in sorted) {
                val last = merged.lastOrNull()
                if (last == null || item.startWeek > last.endWeek + 1) {
                    merged.add(item)
                } else {
                    val room = listOf(last.room, item.room).filter { it.isNotEmpty() }.maxByOrNull { it.length }.orEmpty()
                    val teacher = listOf(last.teacher, item.teacher).filter { it.isNotEmpty() }.maxByOrNull { it.length }.orEmpty()
                    val note = listOf(last.note, item.note).filter { it.isNotEmpty() }.maxByOrNull { it.length }.orEmpty()
                    merged[merged.lastIndex] = last.copy(
                        room = room,
                        teacher = teacher,
                        step = maxOf(last.step, item.step),
                        startWeek = minOf(last.startWeek, item.startWeek),
                        endWeek = maxOf(last.endWeek, item.endWeek),
                        note = note
                    )
                }
            }
            out.addAll(merged)
        }
        return out.sortedWith(
            compareBy<CourseItem> { it.dayOfWeek }.thenBy { it.startNode }.thenBy { it.startWeek }.thenBy { it.name }
        )
    }

    /** 多张考试/学习备忘截图解析结果跨图合并去重 */
    fun mergeParsedMemos(existing: List<StudyMemoItem>, incoming: List<StudyMemoItem>): List<StudyMemoItem> {
        val map = LinkedHashMap<String, StudyMemoItem>()
        fun absorb(item: StudyMemoItem) {
            val cleanTitle = item.title.trim()
            if (cleanTitle.isEmpty()) return
            val key = "${cleanTitle.lowercase()}|${item.examDate.trim()}|${item.startTime.trim()}"
            val old = map[key]
            if (old == null) {
                map[key] = item.copy(
                    title = cleanTitle,
                    courseName = item.courseName.trim(),
                    examDate = item.examDate.trim(),
                    startTime = item.startTime.trim(),
                    endTime = item.endTime.trim(),
                    location = item.location.trim(),
                    seat = item.seat.trim(),
                    note = item.note.trim()
                )
            } else {
                map[key] = old.copy(
                    courseName = old.courseName.ifBlank { item.courseName.trim() },
                    endTime = old.endTime.ifBlank { item.endTime.trim() },
                    location = listOf(old.location.trim(), item.location.trim())
                        .filter { it.isNotEmpty() }.maxByOrNull { it.length }.orEmpty(),
                    seat = old.seat.ifBlank { item.seat.trim() },
                    note = old.note.ifBlank { item.note.trim() }
                )
            }
        }
        existing.forEach(::absorb)
        incoming.forEach(::absorb)
        return map.values.sortedWith(
            compareBy<StudyMemoItem> { it.examDate }.thenBy { it.startTime }.thenBy { it.title }
        )
    }
}

object ScheduleParser {

    fun parseBundleJson(raw: String): ScheduleBundle? {
        if (raw.isBlank()) return null
        return runCatching {
            val obj = JSONObject(raw)
            val sObj = obj.optJSONObject("settings") ?: JSONObject()
            val slotArr = sObj.optJSONArray("time_slots")
            val slots = buildList {
                if (slotArr != null) {
                    for (i in 0 until slotArr.length()) {
                        val it = slotArr.optJSONObject(i) ?: continue
                        val node = it.optInt("node", 0)
                        val start = it.optString("start", "")
                        val end = it.optString("end", "")
                        if (node in 1..16 && start.isNotBlank() && end.isNotBlank()) {
                            add(TimeSlotItem(node, start, end))
                        }
                    }
                }
            }.ifEmpty { DEFAULT_TIME_SLOTS }

            val settings = ScheduleSettings(
                termName = sObj.optString("term_name", DEFAULT_TERM_NAME).ifBlank { DEFAULT_TERM_NAME },
                termStartDate = sObj.optString("term_start_date", DEFAULT_TERM_START).ifBlank { DEFAULT_TERM_START },
                totalWeeks = sObj.optInt("total_weeks", DEFAULT_TOTAL_WEEKS).coerceIn(1, 30),
                timeSlots = slots
            )

            val cArr = obj.optJSONArray("courses")
            val courses = buildList {
                if (cArr != null) {
                    for (i in 0 until cArr.length()) {
                        add(parseCourseJson(cArr.getJSONObject(i)))
                    }
                }
            }

            val mArr = obj.optJSONArray("memos")
            val memos = buildList {
                if (mArr != null) {
                    for (i in 0 until mArr.length()) {
                        add(parseMemoJson(mArr.getJSONObject(i)))
                    }
                }
            }

            ScheduleBundle(settings = settings, courses = courses, memos = memos)
        }.getOrNull()
    }

    fun parseCourseJson(o: JSONObject): CourseItem {
        val name = o.optString("name", "")
        val color = o.optString("color_hex", "").ifBlank { ScheduleCalculator.pickCourseColor(name) }
        return CourseItem(
            id = o.optLong("id", 0L),
            name = name,
            room = o.optString("room", ""),
            teacher = o.optString("teacher", ""),
            dayOfWeek = o.optInt("day_of_week", 1).coerceIn(1, 7),
            startNode = o.optInt("start_node", 1).coerceIn(1, 14),
            step = o.optInt("step", 2).coerceIn(1, 6),
            startWeek = o.optInt("start_week", 1).coerceIn(1, 30),
            endWeek = o.optInt("end_week", 16).coerceIn(1, 30),
            weekType = o.optString("week_type", "all").ifBlank { "all" },
            colorHex = color,
            note = o.optString("note", "")
        )
    }

    fun parseMemoJson(o: JSONObject): StudyMemoItem {
        val title = o.optString("title", "")
        val courseName = o.optString("course_name", "")
        val color = o.optString("color_hex", "").ifBlank { ScheduleCalculator.pickCourseColor(courseName.ifBlank { title }) }
        return StudyMemoItem(
            id = o.optLong("id", 0L),
            kind = o.optString("kind", "exam").ifBlank { "exam" },
            courseName = courseName,
            title = title,
            examDate = o.optString("exam_date", ""),
            startTime = o.optString("start_time", ""),
            endTime = o.optString("end_time", ""),
            location = o.optString("location", ""),
            seat = o.optString("seat", ""),
            remindDaysBefore = o.optInt("remind_days_before", 3).coerceIn(0, 30),
            isDone = o.optBoolean("is_done", false),
            colorHex = color,
            note = o.optString("note", ""),
            daysLeft = o.optInt("days_left", 999),
            isOverdue = o.optBoolean("is_overdue", false),
            isDueSoon = o.optBoolean("is_due_soon", false)
        )
    }

    fun parseScreenshotResultJson(o: JSONObject): ScheduleScreenshotParseResult {
        val cArr = o.optJSONArray("courses")
        val courses = buildList {
            if (cArr != null) {
                for (i in 0 until cArr.length()) {
                    add(parseCourseJson(cArr.getJSONObject(i)))
                }
            }
        }
        val mArr = o.optJSONArray("memos")
        val memos = buildList {
            if (mArr != null) {
                for (i in 0 until mArr.length()) {
                    add(parseMemoJson(mArr.getJSONObject(i)))
                }
            }
        }
        return ScheduleScreenshotParseResult(
            mode = o.optString("mode", "timetable"),
            termName = o.optString("term_name", ""),
            courses = courses,
            memos = memos,
            recognizedBy = o.optString("recognized_by", "")
        )
    }

    fun bundleToJson(bundle: ScheduleBundle): String {
        val sObj = JSONObject().apply {
            put("term_name", bundle.settings.termName)
            put("term_start_date", bundle.settings.termStartDate)
            put("total_weeks", bundle.settings.totalWeeks)
            put("time_slots", JSONArray().apply {
                bundle.settings.timeSlots.forEach { slot ->
                    put(JSONObject().apply {
                        put("node", slot.node)
                        put("start", slot.start)
                        put("end", slot.end)
                    })
                }
            })
        }
        val cArr = JSONArray().apply {
            bundle.courses.forEach { c ->
                put(JSONObject().apply {
                    put("id", c.id)
                    put("name", c.name)
                    put("room", c.room)
                    put("teacher", c.teacher)
                    put("day_of_week", c.dayOfWeek)
                    put("start_node", c.startNode)
                    put("step", c.step)
                    put("start_week", c.startWeek)
                    put("end_week", c.endWeek)
                    put("week_type", c.weekType)
                    put("color_hex", c.colorHex)
                    put("note", c.note)
                })
            }
        }
        val mArr = JSONArray().apply {
            bundle.memos.forEach { m ->
                put(JSONObject().apply {
                    put("id", m.id)
                    put("kind", m.kind)
                    put("course_name", m.courseName)
                    put("title", m.title)
                    put("exam_date", m.examDate)
                    put("start_time", m.startTime)
                    put("end_time", m.endTime)
                    put("location", m.location)
                    put("seat", m.seat)
                    put("remind_days_before", m.remindDaysBefore)
                    put("is_done", m.isDone)
                    put("color_hex", m.colorHex)
                    put("note", m.note)
                    put("days_left", m.daysLeft)
                    put("is_overdue", m.isOverdue)
                    put("is_due_soon", m.isDueSoon)
                })
            }
        }
        return JSONObject().apply {
            put("settings", sObj)
            put("courses", cArr)
            put("memos", mArr)
        }.toString()
    }
}

class ScheduleCache(context: Context) {
    private val sp = context.getSharedPreferences("autoledger_schedule_cache", Context.MODE_PRIVATE)

    fun saveBundle(userId: Long, bundle: ScheduleBundle) {
        sp.edit()
            .putString("bundle_$userId", ScheduleParser.bundleToJson(bundle))
            .putLong("bundle_ts_$userId", System.currentTimeMillis())
            .apply()
    }

    fun loadBundle(userId: Long): ScheduleBundle {
        val raw = sp.getString("bundle_$userId", null).orEmpty()
        return ScheduleParser.parseBundleJson(raw) ?: ScheduleBundle()
    }

    fun saveLedgerSnapshot(monthNetExpenseCents: Long, hideAmounts: Boolean) {
        sp.edit()
            .putLong("widget_month_net_cents", monthNetExpenseCents)
            .putBoolean("widget_hide_amounts", hideAmounts)
            .putLong("widget_ledger_ts", System.currentTimeMillis())
            .apply()
    }

    fun loadLedgerSnapshot(): WidgetLedgerSnapshot {
        return WidgetLedgerSnapshot(
            monthNetExpenseCents = sp.getLong("widget_month_net_cents", 0L),
            hideAmounts = sp.getBoolean("widget_hide_amounts", false),
            updatedAt = sp.getLong("widget_ledger_ts", 0L)
        )
    }
}
