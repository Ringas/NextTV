// SPDX-License-Identifier: GPL-3.0-only
package com.nexttv.core.ui

import com.nexttv.core.data.Program
import com.nexttv.core.data.programmeWindow
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/**
 * 信息栏节目区的两句文案：主标题只说「现在」，副标题说「接下来」。
 *
 * A125~A129 的口径是分层的，不能一句话混着说：
 *
 * - 正在播：主标题 = 节目名，副标题 = 「接下来 HH:mm 节目名」；
 * - 此刻断档但今天还有节目：主标题 = 「当前暂无节目」，副标题 = 「接下来 …」；
 * - 今天的表播完了：主标题 = 「当前暂无节目」，副标题 = 「今日节目已结束」；
 * - 整张表都没有（没配节目单 / 源里没这个台）：主标题 = 「暂无节目信息」，副标题空。
 *
 * 之前一律写「暂无节目信息」，把「这一刻刚好断档」和「根本没有节目单」说成了一件事，
 * 观众看到的是「明明节目单里有内容，信息栏却说没有」。
 */
internal data class ProgrammeCaption(val title: String, val next: String?) {
    val hasNext: Boolean get() = !next.isNullOrBlank()

    companion object {
        val EMPTY = ProgrammeCaption("暂无节目信息", null)
        const val NOW_NOTHING = "当前暂无节目"
        const val TODAY_OVER = "今日节目已结束"
    }
}

internal fun programmeCaption(
    programmes: List<Program>,
    now: Long,
    zone: ZoneId = ZoneId.systemDefault(),
): ProgrammeCaption {
    if (programmes.isEmpty()) return ProgrammeCaption.EMPTY
    val (current, next) = programmeWindow(programmes, now)
    if (current != null) return ProgrammeCaption(current.title, next?.let { nextLine(it, now, zone) })
    if (next != null) return ProgrammeCaption(ProgrammeCaption.NOW_NOTHING, nextLine(next, now, zone))
    val today = LocalDate.ofInstant(Instant.ofEpochMilli(now), zone)
    val todayHasProgramme = programmes.any { programme ->
        // 跨零点的节目两头都算今天：只要它和今天的任意一刻相交。
        val start = LocalDate.ofInstant(Instant.ofEpochMilli(programme.start), zone)
        val stop = LocalDate.ofInstant(Instant.ofEpochMilli((programme.stop - 1).coerceAtLeast(programme.start)), zone)
        !today.isBefore(start) && !today.isAfter(stop)
    }
    return if (todayHasProgramme) ProgrammeCaption(ProgrammeCaption.NOW_NOTHING, ProgrammeCaption.TODAY_OVER)
    else ProgrammeCaption.EMPTY
}

/** 「接下来 21:00 …」；跨到明天就说「明天 00:20 …」，再远就说几号。 */
private fun nextLine(programme: Program, now: Long, zone: ZoneId): String {
    val today = LocalDate.ofInstant(Instant.ofEpochMilli(now), zone)
    val day = LocalDate.ofInstant(Instant.ofEpochMilli(programme.start), zone)
    val stamp = when {
        day == today -> ProgrammeTimeLabels.time(programme.start, zone)
        day == today.plusDays(1) -> "明天 " + ProgrammeTimeLabels.time(programme.start, zone)
        else -> "${day.monthValue}月${day.dayOfMonth}日 " + ProgrammeTimeLabels.time(programme.start, zone)
    }
    return "接下来 $stamp ${programme.title}"
}