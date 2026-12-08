// SPDX-License-Identifier: GPL-3.0-only
package com.nexttv.core.tv

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Dual-slot handoff is expensive (two decoders, one extra Z-order swap) and is
 * only justified when the outgoing frame cannot survive on a single surface:
 * a resolution-class change (holder resize drops the buffer) or an HDR format
 * change (panel dataspace switch clears the layer). Same-class SDR zaps use
 * the industry-standard single surface + pause path.
 *
 * 4K HLG ↔ 4K HLG 曾经走过渡卡、不进双槽。卡停用后这一档必须走双槽，
 * 否则旧帧会被 clearVideoSurfaceView 清掉 → 闪黑。这组用例把这个行为锁死。
 */
class NeedsDualHandoffTest {
    private val sdr = 0
    private val hlg = 7
    private val pq = 6

    @Test
    fun sameClassSdrZapStaysOnSingleSlot() {
        assertFalse(needsDualHandoff(false, false, sdr, sdr)) // 1080 -> 720
        assertFalse(needsDualHandoff(false, false, sdr, sdr)) // 720  -> 1080
        assertFalse(needsDualHandoff(false, false, sdr, sdr)) // 1080 -> 1080
    }

    @Test
    fun resolutionClassChangeNeedsDual() {
        assertTrue(needsDualHandoff(true, false, sdr, sdr))   // SDR -> 4K
        assertTrue(needsDualHandoff(false, true, sdr, sdr))   // 4K -> SDR
        // 4K SDR <-> 4K SDR: user confirmed the device runs two SDR UHD decoders,
        // so keep both layers to preserve the outgoing frame.
        assertTrue(needsDualHandoff(true, true, sdr, sdr))    // 4K SDR -> 4K SDR
    }

    @Test
    fun uhdHdrToUhdHdrNowNeedsDual() {
        // 关键回归点：过渡卡停用后，4K HLG↔HLG 必须靠双槽保帧。
        assertTrue(needsDualHandoff(true, true, hlg, hlg))    // 4K HLG -> 4K HLG
        assertTrue(needsDualHandoff(true, true, pq, pq))      // 4K PQ  -> 4K PQ
        assertTrue(needsDualHandoff(true, true, hlg, pq))     // 4K HLG -> 4K PQ
    }

    @Test
    fun uhdSdrToUhdHdrNeedsDual() {
        assertTrue(needsDualHandoff(true, true, sdr, hlg))    // 4K SDR -> 4K HDR
        assertTrue(needsDualHandoff(true, true, hlg, sdr))    // 4K HDR -> 4K SDR
    }

    @Test
    fun hdrFormatChangeAtSameClassStaysSingleSlot() {
        // 非 4K 的跨 HDR 改走单槽：双槽在 TCL MT5879 上不可靠（一块没出帧的层会把
        // 另一块挡住 / 把画面锁死在上一台），而 720/1080 档的面板切换发生在首帧之后，
        // 单槽 + pause 就能保住旧帧。这条锁住「非 4K 一律单槽」。
        assertFalse(needsDualHandoff(false, false, sdr, hlg))  // 720 SDR -> 720 HDR
        assertFalse(needsDualHandoff(false, false, hlg, sdr))  // 720 HDR -> 720 SDR
        // 真实回归点：CCTV17 这种 720p 台也会上报 7(ST2084)，而目标台还是 0（未上报）。
        // 旧判据把「已知 HDR ↔ 未知」当成跨 HDR，导致 720↔720 也判双槽。
        assertFalse(needsDualHandoff(false, false, hlg, sdr))
    }

    @Test
    fun bothChangesStillNeedDual() {
        assertTrue(needsDualHandoff(true, false, hlg, hlg))   // 4K HDR -> 4K+ HDR
    }

    @Test
    fun stableHdrChannelDoesNotTriggerHandoff() {
        // 1080 HLG -> 1080 HLG：同类同格式，单槽 + pause 即可，双槽只是白付开销。
        assertFalse(needsDualHandoff(false, false, hlg, hlg))
    }
}
