// SPDX-License-Identifier: GPL-3.0-only
package com.nexttv.core.tv

/**
 * 首帧看门狗：回调丢了也要把旧画面撤下来。
 *
 * 实测（r8，手机）出现过一次落台冻屏：新频道解码器已经 `start`、缓冲也有
 * （bufMs≈24 s），`settled` 一直是 false，但 `onRenderedFirstFrame` 没来，
 * 于是 `PlaybackVideoSurface` 把上一台的画面一直压在上面 —— 画面静止 60 s+，
 * 而且没有任何错误提示（只有再按一次换台才恢复）。
 *
 * 旧逻辑只有「30 s 超时就继续留着旧层」这一条，等于把偶发的回调丢失变成
 * 永久冻屏。这里补一条：解码器已就绪（STATE_READY 且 videoSize 已知）而
 * 回调迟迟不来时，按“已出帧”处理，撤掉旧层，让新频道自己出声出画。
 */
internal object FrameRevealPolicy {
    /** 回调丢失的判定窗口；正常 720P 首帧 0.2–1.1 s，4K 冷启 2.6 s。 */
    const val NO_FRAME_REVEAL_MILLIS = 3_200L

    fun revealWithoutCallback(elapsedMillis: Long, stateReady: Boolean, videoWidth: Int): Boolean =
        elapsedMillis >= NO_FRAME_REVEAL_MILLIS && stateReady && videoWidth > 0
}
