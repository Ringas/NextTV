package com.nexttv

import com.nexttv.core.data.LocalDays
import com.nexttv.core.data.programmeDayBounds
import java.util.Calendar
import java.util.TimeZone
import org.junit.Assert.assertEquals
import org.junit.Test

class ProgrammeDayBoundsTest {

    private fun noon(zone: TimeZone, year: Int, month: Int, day: Int): Long =
        Calendar.getInstance(zone).apply {
            clear()
            set(year, month - 1, day, 12, 0, 0)
        }.timeInMillis

    @Test
    fun followsLocalMidnightThroughDaylightSavingTransitions() {
        val zone = TimeZone.getTimeZone("America/New_York")
        for ((month, day, hours) in listOf(
            Triple(3, 8, 23),
            Triple(11, 1, 25),
            Triple(11, 2, 24),
        )) {
            val (start, end) = programmeDayBounds(noon(zone, 2026, month, day), zone)
            assertEquals("2026-$month-$day length", hours * 3_600_000L, end - start)
            assertEquals("next day start", end, programmeDayBounds(end + 3_600_000L, zone).first)
        }
    }

    @Test
    fun dayOffsetsSurviveDaylightSavingTransitions() {
        val zone = TimeZone.getTimeZone("America/New_York")
        val today = noon(zone, 2026, 3, 8)
        assertEquals(0, LocalDays.dayOffsetOf(noon(zone, 2026, 3, 8), zone, today))
        assertEquals(1, LocalDays.dayOffsetOf(noon(zone, 2026, 3, 9), zone, today))
        assertEquals(-1, LocalDays.dayOffsetOf(noon(zone, 2026, 3, 7), zone, today))
        assertEquals(noon(zone, 2026, 3, 9), LocalDays.startOfDayOffset(1, zone, today) + 12 * 3_600_000L)
    }

    @Test
    fun fixedOffsetCalendarDayIsExact() {
        val zone = TimeZone.getTimeZone("Asia/Shanghai")
        val (start, end) = programmeDayBounds(noon(zone, 2026, 12, 4), zone)
        assertEquals(24 * 3_600_000L, end - start)
        assertEquals(0L, start % 3_600_000L)
    }
}
