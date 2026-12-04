// SPDX-License-Identifier: GPL-3.0-only
// Next TV — Compose for TV implementation.
package com.nexttv.core.data

import java.util.Calendar
import java.util.TimeZone

/**
 * 本地日界工具。
 *
 * 为什么不用 java.time：Next TV 的 minSdk 是 23，java.time 要 API 26 才有。为了让包体不必
 * 打包 core library desugaring（整套 java.time/stream 反糖库约 0.5 MB dex），这里用
 * java.util.Calendar 实现同样的“本地零点/第 N 天”语义；Calendar 依赖 TimeZone 的
 * 偏移表，因此夏令时切换日的 23/25 小时仍然正确（见 ProgrammeDayBoundsTest）。
 */
internal object LocalDays {

    fun startOfDay(tz: TimeZone, millis: Long): Long {
        val calendar = Calendar.getInstance(tz)
        calendar.timeInMillis = millis
        calendar.set(Calendar.HOUR_OF_DAY, 0)
        calendar.set(Calendar.MINUTE, 0)
        calendar.set(Calendar.SECOND, 0)
        calendar.set(Calendar.MILLISECOND, 0)
        return calendar.timeInMillis
    }

    /** 相对今天（dayOffset=0）的第 N 天本地零点。 */
    fun startOfDayOffset(dayOffset: Int, tz: TimeZone = TimeZone.getDefault(), now: Long = System.currentTimeMillis()): Long {
        val calendar = Calendar.getInstance(tz)
        calendar.timeInMillis = now
        calendar.set(Calendar.HOUR_OF_DAY, 0)
        calendar.set(Calendar.MINUTE, 0)
        calendar.set(Calendar.SECOND, 0)
        calendar.set(Calendar.MILLISECOND, 0)
        if (dayOffset != 0) calendar.add(Calendar.DAY_OF_MONTH, dayOffset)
        return calendar.timeInMillis
    }

    /** 距今天的自然日差（-1=昨天，0=今天，1=明天）。用四舍五入吸收夏令时造成的一小时偏差。 */
    fun dayOffsetOf(millis: Long, tz: TimeZone = TimeZone.getDefault(), now: Long = System.currentTimeMillis()): Int {
        val today = startOfDay(tz, now)
        val day = startOfDay(tz, millis)
        return Math.round((day - today).toDouble() / 86_400_000.0).toInt()
    }
}

/** 某一天的 [本地零点, 次日本地零点)，传入当天任意时刻即可。 */
internal fun programmeDayBounds(millisInDay: Long, tz: TimeZone = TimeZone.getDefault()): Pair<Long, Long> {
    val start = LocalDays.startOfDay(tz, millisInDay)
    val calendar = Calendar.getInstance(tz)
    calendar.timeInMillis = start
    calendar.add(Calendar.DAY_OF_MONTH, 1)
    return start to calendar.timeInMillis
}
