// SPDX-License-Identifier: GPL-3.0-only
package com.nexttv.core.tv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 台标卡兜底的计时判据。
 *
 * 用户口径：开启「换台保留画面」后，所有档位的兜底都是台标卡 —— 但只有真的
 * 没画面时才盖。这三个数就是「旧帧还能撑多久」的建模，改动必须同时满足：
 *  1. 换台那刻就没帧 → 立刻盖（下面本来就是黑的）；
 *  2. 旧解码器被提前放掉（4K↔4K）→ 也立刻盖（冻结帧 ~0.3 s 就消失，而它下面那块
 *     被回收过的层会露出更早频道的画面，晚盖半拍就是串台）；
 *  3. 旧播放器只 pause → 给足 2 s，正常换台根本不会触发，避免盖住还活着的旧画面。
 */
class TuneCardTrustTest {
    @Test
    fun `no picture at tune shows the card immediately`() {
        assertEquals(0L, tuneCardTrustMs(priorPictureAtTune = false, retainedDecoderReleased = false))
        // 没有旧画面时，解码器放没放都不影响：屏上本来就没有东西可等。
        assertEquals(0L, tuneCardTrustMs(priorPictureAtTune = false, retainedDecoderReleased = true))
    }

    /**
     * 4K↔4K 必须**立刻**盖卡，不能再等 320 ms。
     *
     * 回归点：`old.release()` 之后冻结帧在 0.2–0.3 s 消失，而它下面那块「上一跳被
     * releaseLayer 回收、本跳又被 prepareLayer 重新 VISIBLE」的层，会露出它自己上一次
     * 的画面。用户实测 CCTV17 → CCTV4K → CCTV8K，切 8K 时 0.3 s 处闪出的正是 CCTV17。
     * 卡在冻结帧下面，提前盖上不会遮挡还活着的 4K 帧，只会在它消失的同一帧接住屏幕。
     */
    @Test
    fun `released outgoing decoder shows the card immediately`() {
        assertEquals(0L, tuneCardTrustMs(priorPictureAtTune = true, retainedDecoderReleased = true))
    }

    @Test
    fun `paused outgoing player is trusted for the whole normal tune window`() {
        assertEquals(2_000L, tuneCardTrustMs(priorPictureAtTune = true, retainedDecoderReleased = false))
    }

    @Test
    fun `trust window is ordered - covered now, or kept until the new frame`() {
        val none = tuneCardTrustMs(false, false)
        val released = tuneCardTrustMs(true, true)
        val paused = tuneCardTrustMs(true, false)
        // 前两种都必须在换台那一帧就盖住（下面没有可信画面可等）。
        assertEquals(0L, none)
        assertEquals(0L, released)
        assertTrue(released < paused)
        // 2 s 必须盖住 4K 首帧（实测 1.0–2.2 s）的大部分，否则会盖住活着的旧画面。
        assertTrue(paused >= 2_000L)
    }

    /**
     * 台标卡判据与「换台预加载」档位解耦：trust 描述的是旧帧还能撑多久（硬件决定），
     * 不是新帧多久到（预热决定）。预热命中时首帧 0.35 s < 320 ms 自然不盖卡，
     * 预热关时首帧 1–2 s > 320 ms 自然盖卡 —— 靠 rendered 先后自适应，不需要
     * 把预热档位塞进这个函数。这里锁住「遍历所有档位、trust 值不变」。
     */
    @Test
    fun `trust is independent of preload mode`() {
        val snapshots = (0..3).map { mode ->
            GatewayQuota.reset()
            GatewayQuota.configure(mode)
            Triple(
                tuneCardTrustMs(false, false),
                tuneCardTrustMs(true, true),
                tuneCardTrustMs(true, false),
            )
        }
        assertTrue(snapshots.all { it == snapshots.first() })
        assertEquals(Triple(0L, 0L, 2_000L), snapshots.first())
        GatewayQuota.reset()
    }
}
