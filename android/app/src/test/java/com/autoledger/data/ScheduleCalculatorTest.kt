package com.autoledger.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar

class ScheduleCalculatorTest {

    @Test
    fun weekNumberAndDateCourseFilteringWorks() {
        // 2026-08-31 为第 1 周周一，2026-12-04 应为第 14 周周五
        assertEquals(1, ScheduleCalculator.weekNumberForDate("2026-08-31", 2026, 8, 31))
        assertEquals(14, ScheduleCalculator.weekNumberForDate("2026-08-31", 2026, 12, 4))
        assertEquals(5, ScheduleCalculator.dayOfWeekIso(2026, 12, 4))

        val bundle = ScheduleBundle(
            settings = ScheduleSettings(termName = "大二上", termStartDate = "2026-08-31", totalWeeks = 20),
            courses = listOf(
                CourseItem(id = 1, name = "商法概论", room = "南教一 111", dayOfWeek = 5, startNode = 3, step = 2, startWeek = 1, endWeek = 16, weekType = "all"),
                CourseItem(id = 2, name = "单周实验", room = "实验室A", dayOfWeek = 5, startNode = 5, step = 2, startWeek = 1, endWeek = 16, weekType = "odd"),
                CourseItem(id = 3, name = "双周讨论", room = "南教四 202", dayOfWeek = 5, startNode = 7, step = 2, startWeek = 2, endWeek = 16, weekType = "even")
            )
        )

        // 第 14 周（双周）周五：只应包含 商法概论 + 双周讨论
        val dec4Courses = ScheduleCalculator.coursesForDate(bundle, 2026, 12, 4)
        assertEquals(listOf("商法概论", "双周讨论"), dec4Courses.map { it.name })

        // 精确 1~10 节作息检查：第 3-4 节应为 10:05 - 11:40
        val (s34, e34) = ScheduleCalculator.slotTimeRange(bundle.settings.timeSlots, 3, 2)
        assertEquals("10:05", s34)
        assertEquals("11:40", e34)
    }

    @Test
    fun widgetStateTransitionsFromBeforeClassToPreview() {
        val bundle = ScheduleBundle(
            settings = ScheduleSettings(termName = "大二上", termStartDate = "2026-08-31", totalWeeks = 20),
            courses = listOf(
                CourseItem(id = 1, name = "马哲", room = "南教四 114", dayOfWeek = 5, startNode = 1, step = 2, colorHex = "#6498CC"),
                CourseItem(id = 2, name = "商法概论", room = "南教一 111", dayOfWeek = 5, startNode = 3, step = 2, colorHex = "#68D9BA"),
                CourseItem(id = 3, name = "刑分", room = "南教四 120", dayOfWeek = 1, startNode = 5, step = 2, colorHex = "#E397AA")
            )
        )

        // 2026-12-04 10:16（第1-2节已结束，第3-4节商法概论正在上）
        val morningCal = Calendar.getInstance().apply {
            set(2026, Calendar.DECEMBER, 4, 10, 16, 0)
        }
        val stateMorning = ScheduleCalculator.computeWidgetCourseState(bundle, morningCal.timeInMillis)
        assertTrue(stateMorning.hasCourse)
        assertEquals("商法概论", stateMorning.courseTitle)
        assertEquals("3-4节", stateMorning.courses.first().nodeLabel)
        assertEquals("10:05-11:40\n南教一 111", stateMorning.courses.first().subLine)
        assertEquals("南教一 111", stateMorning.courseRoom)
        assertEquals("10:05 - 11:40", stateMorning.courseTime)
        assertEquals("课表与考试 >", stateMorning.footerText)

        // 08:15 时今日有两门课（正在上的马哲 + 稍后的商法概论）-> 不需滚动，2 节全展示
        val earlyCal = Calendar.getInstance().apply {
            set(2026, Calendar.DECEMBER, 4, 8, 15, 0)
        }
        val stateEarly = ScheduleCalculator.computeWidgetCourseState(bundle, earlyCal.timeInMillis)
        assertEquals("马哲", stateEarly.courseTitle)
        assertEquals(2, stateEarly.courses.size)
        assertEquals(listOf("1-2节", "3-4节"), stateEarly.courses.map { it.nodeLabel })
        assertFalse(stateEarly.scrollHint)
        assertEquals("今日共 2 节 >", stateEarly.footerText)

        // 若今日超过 2 节课（3 节）-> scrollHint = true，支持上下滑动全部课程
        val busyBundle = bundle.copy(
            courses = bundle.courses + CourseItem(id = 4, name = "数码摄影", room = "南教四 416", dayOfWeek = 5, startNode = 7, step = 2)
        )
        val stateBusy = ScheduleCalculator.computeWidgetCourseState(busyBundle, earlyCal.timeInMillis)
        assertEquals(3, stateBusy.courses.size)
        assertTrue(stateBusy.scrollHint)
        assertTrue(stateBusy.footerText.contains("上下滑动"))

        // 21:00 晚间：自动预告下周周一刑分
        val nightCal = Calendar.getInstance().apply {
            set(2026, Calendar.DECEMBER, 4, 21, 0, 0)
        }
        val stateNight = ScheduleCalculator.computeWidgetCourseState(bundle, nightCal.timeInMillis)
        assertTrue(stateNight.hasCourse)
        assertEquals("刑分", stateNight.courseTitle)
        assertTrue(stateNight.courseRoom.contains("周一"))

        // 空课表兜底
        val emptyState = ScheduleCalculator.computeWidgetCourseState(ScheduleBundle(), nightCal.timeInMillis)
        assertFalse(emptyState.hasCourse)
        assertEquals("待导入课表", emptyState.courseTitle)
    }

    @Test
    fun mergesMultiScreenshotCoursesAndMemosWithoutDuplicates() {
        val shot1Courses = listOf(
            CourseItem(name = "商法概论", room = "南教一 111", teacher = "", dayOfWeek = 5, startNode = 3, step = 2, startWeek = 1, endWeek = 8),
            CourseItem(name = "马哲", room = "南教四 114", dayOfWeek = 5, startNode = 1, step = 2, startWeek = 1, endWeek = 16)
        )
        val shot2Courses = listOf(
            CourseItem(name = "商法概论", room = "南教一 111", teacher = "李老师", dayOfWeek = 5, startNode = 3, step = 2, startWeek = 9, endWeek = 16),
            CourseItem(name = "刑分", room = "南教四 120", teacher = "陈文涛", dayOfWeek = 1, startNode = 5, step = 2, startWeek = 1, endWeek = 16)
        )
        val mergedCourses = ScheduleCalculator.mergeParsedCourses(shot1Courses, shot2Courses)
        assertEquals(3, mergedCourses.size)
        val shangfa = mergedCourses.first { it.name == "商法概论" }
        assertEquals(1, shangfa.startWeek)
        assertEquals(16, shangfa.endWeek)
        assertEquals("李老师", shangfa.teacher)

        val shot1Memos = listOf(
            StudyMemoItem(kind = "exam", title = "商法概论期末考试", examDate = "2026-12-18", startTime = "09:00", location = "", seat = "")
        )
        val shot2Memos = listOf(
            StudyMemoItem(kind = "exam", title = "商法概论期末考试", examDate = "2026-12-18", startTime = "09:00", location = "南教一 204", seat = "28"),
            StudyMemoItem(kind = "exam", title = "刑分期末考试", examDate = "2026-12-21", startTime = "14:00", location = "南教四 107", seat = "15")
        )
        val mergedMemos = ScheduleCalculator.mergeParsedMemos(shot1Memos, shot2Memos)
        assertEquals(2, mergedMemos.size)
        assertEquals("南教一 204", mergedMemos[0].location)
        assertEquals("28", mergedMemos[0].seat)
    }

    @Test
    fun extractsSingleWeekFromOcrAndPreservesNonConsecutiveSingleWeeks() {
        assertEquals(
            14,
            ScheduleCalculator.extractWeekNumberFromOcr(listOf("2026/12/4", "第 14 周 周五", "商法概论"))
        )
        assertEquals(
            null,
            ScheduleCalculator.extractWeekNumberFromOcr(listOf("商法概论 第1-16周"))
        )

        // 连续周 W14 + W15 -> 合并为 14-15；非连续周 W14 + W16 -> 各自保留
        val w14 = CourseItem(name = "商法概论", dayOfWeek = 5, startNode = 3, step = 2, startWeek = 14, endWeek = 14)
        val w15 = CourseItem(name = "商法概论", dayOfWeek = 5, startNode = 3, step = 2, startWeek = 15, endWeek = 15)
        val w16 = CourseItem(name = "商法概论", dayOfWeek = 5, startNode = 3, step = 2, startWeek = 16, endWeek = 16)

        val consecutiveMerged = ScheduleCalculator.mergeParsedCourses(listOf(w14), listOf(w15))
        assertEquals(1, consecutiveMerged.size)
        assertEquals(14, consecutiveMerged[0].startWeek)
        assertEquals(15, consecutiveMerged[0].endWeek)

        val nonConsecutive = ScheduleCalculator.mergeParsedCourses(listOf(w14), listOf(w16))
        assertEquals(2, nonConsecutive.size)
        assertEquals(listOf(14 to 14, 16 to 16), nonConsecutive.map { it.startWeek to it.endWeek })
    }

    @Test
    fun widgetRefreshTimeTargetsClassEndPlusOneMinuteOrMidnight() {
        val bundle = ScheduleBundle(
            settings = ScheduleSettings(termStartDate = "2026-08-31", totalWeeks = 20),
            courses = listOf(
                CourseItem(name = "马哲", dayOfWeek = 5, startNode = 1, step = 2, startWeek = 1, endWeek = 16),
                CourseItem(name = "商法概论", dayOfWeek = 5, startNode = 3, step = 2, startWeek = 1, endWeek = 16)
            )
        )
        // 08:15 正在上 1-2 节 (08:00-09:35) -> 下次刷新 09:36
        val morningCal = Calendar.getInstance().apply { set(2026, Calendar.DECEMBER, 4, 8, 15, 0) }
        morningCal.set(Calendar.MILLISECOND, 0)
        val next1 = ScheduleCalculator.computeNextRefreshTimeMillis(bundle, morningCal.timeInMillis)
        val n1Cal = Calendar.getInstance().apply { timeInMillis = next1 }
        assertEquals(9, n1Cal.get(Calendar.HOUR_OF_DAY))
        assertEquals(36, n1Cal.get(Calendar.MINUTE))

        // 12:00 今日课程全部结束 -> 次日 00:01
        val noonCal = Calendar.getInstance().apply { set(2026, Calendar.DECEMBER, 4, 12, 0, 0) }
        noonCal.set(Calendar.MILLISECOND, 0)
        val next2 = ScheduleCalculator.computeNextRefreshTimeMillis(bundle, noonCal.timeInMillis)
        val n2Cal = Calendar.getInstance().apply { timeInMillis = next2 }
        assertEquals(5, n2Cal.get(Calendar.DAY_OF_MONTH))
        assertEquals(0, n2Cal.get(Calendar.HOUR_OF_DAY))
        assertEquals(1, n2Cal.get(Calendar.MINUTE))

        // 周六全天无课 -> 次日 00:01
        val satCal = Calendar.getInstance().apply { set(2026, Calendar.DECEMBER, 5, 10, 0, 0) }
        satCal.set(Calendar.MILLISECOND, 0)
        val next3 = ScheduleCalculator.computeNextRefreshTimeMillis(bundle, satCal.timeInMillis)
        val n3Cal = Calendar.getInstance().apply { timeInMillis = next3 }
        assertEquals(6, n3Cal.get(Calendar.DAY_OF_MONTH))
        assertEquals(0, n3Cal.get(Calendar.HOUR_OF_DAY))
        assertEquals(1, n3Cal.get(Calendar.MINUTE))
    }
}
