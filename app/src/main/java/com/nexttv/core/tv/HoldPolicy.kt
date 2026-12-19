// SPDX-License-Identifier: GPL-3.0-only
package com.nexttv.core.tv

/**
 * 「这台车所有线路都在这家上游的冷却里，要不要原地等」这一个判断。
 *
 * 单独抽出来是因为它是纯算术：`failed()` 里那一段同时管着取消任务、改文案、排定时器，
 * 真机上也很难把剩余冷却卡在某个区间。把它剥成纯函数，边界就能用单测钉死。
 */
internal object HoldPolicy {
    /**
     * 值得等的上限。
     *
     * 上游自报的冷却常常是十几秒（relay 网关就说「17 秒后再来」），等完再出画就是
     * 十几二十秒黑屏；那段时间直接跳台、回头再试，体感好得多。8 s 以内才值得等。
     */
    const val MAX_WAIT_MS = 8_000L

    /** 太短的冷却（比如只剩 20 ms）不值得为它排一个定时器，给一个下限。 */
    const val MIN_WAIT_MS = 150L

    /**
     * 还要等多久；返回 null 表示「等不起，去跳台」。
     *
     * @param remainMs 该线族此刻剩余冷却毫秒数
     */
    fun familyWaitMs(remainMs: Long): Long? =
        if (remainMs > MAX_WAIT_MS) null else remainMs.coerceAtLeast(MIN_WAIT_MS)
}
