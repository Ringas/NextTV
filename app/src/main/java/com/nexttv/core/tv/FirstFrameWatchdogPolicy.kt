// SPDX-License-Identifier: GPL-3.0-only
package com.nexttv.core.tv

/**
 * First-frame watchdog policy for slow but healthy upstreams.
 *
 * The old watchdog killed every attempt after a fixed short deadline even when
 * bytes were still arriving. This policy keeps waiting while the source makes
 * progress, and only fails when the source stops producing data for a while or
 * the absolute first-frame budget is exhausted.
 */
internal object FirstFrameWatchdogPolicy {
    const val MAX_HARD_WAIT_MILLIS = 30_000L
    const val MAX_ZERO_DATA_WAIT_MILLIS = 10_000L
    // 上游冷会话实测要 4.6 s 才吐出第一个字节；原来 4 s 的阈值比它还短，
    // 于是把"还在建会话"误判成"上游没数据"。留出余量后，只有真的哑了才报错。
    const val MIN_ZERO_DATA_WAIT_MILLIS = 7_000L

    /**
     * Budget for tunes that are known to be slow: a retained-frame hand-off, a
     * software decoder, or a manual software override. 4K HEVC in software needs
     * far more than the normal 12 s stall timeout to put out its first frame, and
     * killing it there is what made the next channel look black.
     */
    const val SLOW_FIRST_FRAME_BUDGET_MILLIS = 30_000L

    fun budgetMillis(retained: Boolean, slowDecoder: Boolean, stallMillis: Long): Long =
        if (retained || slowDecoder) SLOW_FIRST_FRAME_BUDGET_MILLIS else stallMillis

    data class Failure(val code: String, val message: String)

    fun hardWaitMillis(budgetMillis: Long): Long =
        minOf(MAX_HARD_WAIT_MILLIS, budgetMillis.coerceAtLeast(1L))

    fun zeroDataWaitMillis(budgetMillis: Long): Long =
        minOf(MAX_ZERO_DATA_WAIT_MILLIS, (budgetMillis / 3).coerceAtLeast(MIN_ZERO_DATA_WAIT_MILLIS))

    fun failure(elapsedMillis: Long, sinceDataMillis: Long, budgetMillis: Long): Failure? {
        val zeroDataWait = zeroDataWaitMillis(budgetMillis)
        val hardWait = hardWaitMillis(budgetMillis)
        if (sinceDataMillis >= zeroDataWait) {
            return Failure(
                "FIRST_FRAME_NO_DATA",
                "等待首帧或缓冲超时（上游 ${zeroDataWait / 1000} 秒无数据）",
            )
        }
        // 字节一直在进来，说明这条路是活的，只是首帧还没出来。网关的
        // /ysp-cast/ 转封装通道，1080P 单片就有十几 MB，1.5 MB/s 的链路上
        // 15 s 往往只差几秒——CGTN 就是这么被我们判死的（relay 官方 403，
        // cast 明明在下数据，却在第 15 秒被切走）。有流量时把硬等待放宽到
        // 1.6 倍；真的哑掉的线路走上面那条「无数据」分支，不受影响。
        val effective = if (sinceDataMillis < 1_500L) {
            minOf(MAX_HARD_WAIT_MILLIS, hardWait * 8 / 5)
        } else {
            hardWait
        }
        if (elapsedMillis >= effective) {
            return Failure(
                "FIRST_FRAME_OR_BUFFER_TIMEOUT",
                "等待首帧或缓冲超时（已等待 ${effective / 1000} 秒）",
            )
        }
        return null
    }
}
