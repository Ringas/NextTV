package com.nexttv

import com.nexttv.core.data.Program
import com.nexttv.core.ui.ProgrammeCaption
import com.nexttv.core.ui.programmeCaption
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId

/**
 * A125~A129：信息栏节目区的主副标题分层口径。
 *
 *  - 正在播：主标题 = 节目名，副标题 = 「接下来 HH:mm 节目名」
 *  - 此刻断档但今天还有：主标题 = 「当前暂无节目」，副标题 = 「接下来 …」
 *  - 今天播完：主标题 = 「当前暂无节目」，副标题 = 「今日节目已结束」
 *  - 整张表为空：主标题 = 「暂无节目信息」，副标题空
 */
class ProgrammeCaptionTest {
    private val zone = ZoneId.of("Asia/Shanghai")
    private fun at(hour: Int, minute: Int = 0): Long =
        LocalDate.of(2026, 12, 16).atTime(LocalTime.of(hour, minute)).atZone(zone).toInstant().toEpochMilli()

    private fun program(title: String, startHour: Int, stopHour: Int) =
        Program(channelKey = "cctv1", title = title, desc = "", start = at(startHour), stop = at(stopHour))

    @Test
    fun nowPlayingShowsTitleAndNextLine() {
        val list = listOf(program("早间新闻", 8, 9), program("生活百科", 9, 10))
        val caption = programmeCaption(list, at(8, 30), zone)
        assertEquals("早间新闻", caption.title)
        assertEquals("接下来 09:00 生活百科", caption.next)
    }

    @Test
    fun lastProgrammeOfDayHasNoNextLine() {
        val list = listOf(program("晚间新闻", 8, 9))
        val caption = programmeCaption(list, at(8, 30), zone)
        assertEquals("晚间新闻", caption.title)
        assertFalse(caption.hasNext)
    }

    @Test
    fun gapSaysCurrentNothingThenNext() {
        // 09:00-10:00 断档，10:00 有下一档：主标题说「当前暂无节目」，副标题说接下来。
        val list = listOf(program("早间新闻", 8, 9), program("午间新闻", 10, 11))
        val caption = programmeCaption(list, at(9, 30), zone)
        assertEquals(ProgrammeCaption.NOW_NOTHING, caption.title)
        assertEquals("接下来 10:00 午间新闻", caption.next)
    }

    @Test
    fun dayOverSaysTodayFinished() {
        val list = listOf(program("早间新闻", 8, 9))
        val caption = programmeCaption(list, at(23, 0), zone)
        assertEquals(ProgrammeCaption.NOW_NOTHING, caption.title)
        assertEquals(ProgrammeCaption.TODAY_OVER, caption.next)
    }

    @Test
    fun emptyTableSaysNoProgrammeInfo() {
        val caption = programmeCaption(emptyList(), at(9, 0), zone)
        assertEquals("暂无节目信息", caption.title)
        assertFalse(caption.hasNext)
    }

    @Test
    fun tableWithoutTodaySaysNoProgrammeInfo() {
        // 只有明天的表：不能说「今日节目已结束」——今天本来就一档都没有。
        val tomorrow = LocalDate.of(2026, 12, 17).atTime(LocalTime.of(9, 0)).atZone(zone).toInstant().toEpochMilli()
        val list = listOf(Program(channelKey = "cctv1", title = "明天新闻", desc = "", start = tomorrow, stop = tomorrow + 3_600_000))
        val caption = programmeCaption(list, at(9, 0), zone)
        assertEquals("接下来 明天 09:00 明天新闻", caption.next)
        assertEquals(ProgrammeCaption.NOW_NOTHING, caption.title)
    }

    @Test
    fun farFutureUsesDateStamp() {
        val later = LocalDate.of(2026, 12, 19).atTime(LocalTime.of(20, 20)).atZone(zone).toInstant().toEpochMilli()
        val list = listOf(Program(channelKey = "cctv1", title = "周末大片", desc = "", start = later, stop = later + 3_600_000))
        val caption = programmeCaption(list, at(9, 0), zone)
        assertEquals("接下来 12月19日 20:20 周末大片", caption.next)
        assertTrue(caption.hasNext)
    }
}