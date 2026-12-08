// SPDX-License-Identifier: GPL-3.0-only
package com.nexttv.core.tv

import org.junit.Assert.assertFalse
import org.junit.Test

/**
 * 过渡卡已全面停用，任意组合都不得出卡 —— 包括 4K HLG↔4K HLG。
 *
 * 电视实测（相邻 CCTV4K ↔ CCTV8K，上下键切换）12/12 保帧成功：先
 * pause+release 旧解码器、旧层只 showRetained() 冻结最后一帧、新解码器绑
 * 另一层，单解码器 + 双图层就能保帧。卡一旦出现就会盖住已经留在屏上的旧
 * 画面，观感反而变差（卡自身 YAVG≈36，与黑屏几乎无差别）。
 *
 * 这组用例同时锁住回退边界：若将来真要恢复 4K HDR↔HDR 的过渡卡，必须
 * 同步改这里的期望值，避免「悄悄退回卡」而无人察觉。
 */
class NeedsTuneCardTest {
    private val sdr = 0
    private val hlg = 7
    private val pq = 6 // ST2084

    @Test
    fun uhdHdrToUhdHdrNoLongerUsesCard() {
        // 关键回归点：这一档曾经是唯一用卡的组合，现在必须保帧。
        assertFalse(needsTuneCard(true, true, hlg, hlg))   // 4K HLG -> 4K HLG
        assertFalse(needsTuneCard(true, true, pq, pq))     // 4K PQ  -> 4K PQ
        assertFalse(needsTuneCard(true, true, hlg, pq))    // 4K HLG -> 4K PQ
    }

    @Test
    fun uhdSdrToUhdSdrKeepsFrameNoCard() {
        assertFalse(needsTuneCard(true, true, sdr, sdr))   // 4K SDR -> 4K SDR
    }

    @Test
    fun uhdSdrToUhdHdrKeepsFrameNoCard() {
        assertFalse(needsTuneCard(true, true, sdr, hlg))   // 4K SDR -> 4K HDR
        assertFalse(needsTuneCard(true, true, hlg, sdr))   // 4K HDR -> 4K SDR
    }

    @Test
    fun sdrResolutionZapsNeverUseCard() {
        assertFalse(needsTuneCard(false, false, sdr, hlg)) // 1080 SDR -> HDR
        assertFalse(needsTuneCard(true, false, sdr, sdr))  // 1080 -> 4K
        assertFalse(needsTuneCard(false, true, sdr, sdr))  // 4K -> 1080
    }

    @Test
    fun unknownTargetHdrFavorsKeepingFrame() {
        // 切台瞬间目标 HDR 尚未上报（hint=0）：走保帧，不盖卡。
        assertFalse(needsTuneCard(true, true, hlg, sdr))
        assertFalse(needsTuneCard(true, true, hlg, 0))
    }

    @Test
    fun cardIsDisabledForEveryCombination() {
        // 穷举 2×2×2×2，任何一个组合都不许出卡。
        val hdrValues = intArrayOf(sdr, hlg)
        for (targetUhd in booleanArrayOf(false, true)) {
            for (outgoingUhd in booleanArrayOf(false, true)) {
                for (prev in hdrValues) {
                    for (hint in hdrValues) {
                        assertFalse(
                            "card must stay off: targetUhd=$targetUhd outgoingUhd=$outgoingUhd prev=$prev hint=$hint",
                            needsTuneCard(targetUhd, outgoingUhd, prev, hint),
                        )
                    }
                }
            }
        }
    }
}
