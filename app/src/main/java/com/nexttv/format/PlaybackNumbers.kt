package com.nexttv.format

import java.util.Locale

/**
 * 播放详情里那些「一个小数 + 一个单位」的数字，统一在这里生成。
 *
 * 之前它们散在对话框的四个角落各写一遍 `String.format(Locale.ROOT, "%.1f"…)`，
 * 结果是同一种数字在不同卡片上可能一位/两位小数不一致，改单位也要四处找。
 * 这里只负责数字形状，单位由调用方拼——因为「Mbps」「%」「L3.1」的拼法各不相同。
 */
fun mbpsValue(bitsPerSecond: Number): String =
    String.format(Locale.ROOT, "%.1f", bitsPerSecond.toDouble() / 1_000_000.0)

fun percentValue(percent: Double): String =
    String.format(Locale.ROOT, "%.1f%%", percent)

/** AVC profile level 的十进制写法：31 → 3.1。 */
fun levelValue(level: Double): String =
    String.format(Locale.ROOT, "%.1f", level)