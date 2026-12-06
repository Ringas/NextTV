// SPDX-License-Identifier: GPL-3.0-only
package com.nexttv.core.tv

/**
 * 首帧看门狗：区分「上游是慢」和「上游是死」。
 *
 * 两档判据，因为两件事完全不同：
 *
 *  - **非 4K**：先看有没有字节。1.2 s 一个字节都没有，这条线路此刻就是不通
 *    （实测正常首字节 0.10–0.45 s）；字节到了却 2 s 不涨，同样是死。只有「数据
 *    一直在进但还没出画」才允许等到 [AutoRecoveryPolicy.FIRST_FRAME_DEADLINE_MILLIS]，
 *    因为慢台 4.9 s 出画是正常的（大立电视台实测），不能杀。
 *  - **4K**：沿用宽预算。4K HEVC 首包可能几十秒才来，按 1.2 s 判死会把本来能播
 *    的台跳掉。宁可让 4K 等，也不让 4K 乱跳。
 *
 * 这里返回的失败只是「这条线路判死」：先换线路、再跳邻台，不会直接变成红卡。
 */
internal object FirstFrameWatchdogPolicy {
    const val MAX_HARD_WAIT_MILLIS = 30_000L
    const val MAX_ZERO_DATA_WAIT_MILLIS = 10_000L
    const val MIN_ZERO_DATA_WAIT_MILLIS = 500L

    /**
     * Budget for tunes that are known to be slow: a retained-frame hand-off, a
     * software decoder, or a manual software override. 4K HEVC in software needs
     * far more than the normal 12 s stall timeout to put out its first frame, and
     * killing it there is what made the next channel look black.
     */
    const val SLOW_FIRST_FRAME_BUDGET_MILLIS = 30_000L

    /**
     * 4K 解码器已经初始化却这么久拿不到首帧：这不是「上游慢」，是这块 UHD
     * 硬解被别的会话占着/卡死（MT5879 只有一个 UHD 解码块）。冷启动实测
     * 6.2 s 出画，12 s 仍无帧足以判死，且远早于 30 s 的宽预算。
     */
    const val UHD_DECODER_STALL_MILLIS = 12_000L

    fun budgetMillis(retained: Boolean, slowDecoder: Boolean, stallMillis: Long): Long =
        if (retained || slowDecoder) SLOW_FIRST_FRAME_BUDGET_MILLIS else stallMillis

    data class Failure(val code: String, val message: String)

    fun hardWaitMillis(budgetMillis: Long): Long =
        minOf(MAX_HARD_WAIT_MILLIS, budgetMillis.coerceAtLeast(1L))

    fun zeroDataWaitMillis(budgetMillis: Long): Long =
        minOf(MAX_ZERO_DATA_WAIT_MILLIS, (budgetMillis / 3).coerceAtLeast(MIN_ZERO_DATA_WAIT_MILLIS))

    /**
     * [firstByteSeen] 表示这条线路已经拿到过数据；[tight] 为非 4K 的快速判死档。
     */
    fun failure(
        elapsedMillis: Long,
        sinceDataMillis: Long,
        budgetMillis: Long,
        firstByteSeen: Boolean = true,
        tight: Boolean = false,
    ): Failure? {
        if (tight) {
            if (!firstByteSeen && elapsedMillis >= AutoRecoveryPolicy.FIRST_BYTE_DEADLINE_MILLIS) {
                return Failure(
                    "FIRST_BYTE_DEAD",
                    "线路无响应（${AutoRecoveryPolicy.FIRST_BYTE_DEADLINE_MILLIS / 1000} 秒无首字节）",
                )
            }
            if (firstByteSeen && sinceDataMillis >= AutoRecoveryPolicy.NO_PROGRESS_DEADLINE_MILLIS) {
                return Failure(
                    "TUNE_NO_PROGRESS",
                    "线路数据中断（${AutoRecoveryPolicy.NO_PROGRESS_DEADLINE_MILLIS / 1000} 秒无新数据）",
                )
            }
            if (elapsedMillis >= AutoRecoveryPolicy.FIRST_FRAME_DEADLINE_MILLIS) {
                return Failure(
                    "FIRST_FRAME_SLOW",
                    "等待首帧超时（已等待 ${AutoRecoveryPolicy.FIRST_FRAME_DEADLINE_MILLIS / 1000} 秒）",
                )
            }
            return null
        }
        val zeroDataWait = zeroDataWaitMillis(budgetMillis)
        val hardWait = hardWaitMillis(budgetMillis)
        if (sinceDataMillis >= zeroDataWait) {
            return Failure(
                "FIRST_FRAME_NO_DATA",
                "等待首帧或缓冲超时（上游 ${zeroDataWait / 1000} 秒无数据）",
            )
        }
        if (elapsedMillis >= hardWait) {
            return Failure(
                "FIRST_FRAME_OR_BUFFER_TIMEOUT",
                "等待首帧或缓冲超时（已等待 ${hardWait / 1000} 秒）",
            )
        }
        return null
    }
}
