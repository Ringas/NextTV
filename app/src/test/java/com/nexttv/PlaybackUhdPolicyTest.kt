package com.nexttv

import com.nexttv.core.tv.ASPECT_FILL
import com.nexttv.core.tv.ASPECT_ORIGINAL
import com.nexttv.core.tv.AspectRatioVideoLayout
import com.nexttv.core.tv.UhdCollapseAction
import com.nexttv.core.tv.UhdCollapsePolicy
import com.nexttv.core.tv.isUhdVideo
import com.nexttv.core.tv.playerResizeMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybackUhdPolicyTest {
    @Test fun uhdRecognizesBoth4KShapes() {
        assertTrue(isUhdVideo(3840, 2160))
        assertTrue(isUhdVideo(4096, 2160))
        assertTrue(isUhdVideo(1920, 2160))
        assertFalse(isUhdVideo(1920, 1080))
        assertFalse(isUhdVideo(1280, 720))
    }

    @Test fun uhdFillUsesSurfaceCropInsteadOfTextureStretch() {
        assertEquals(AspectRatioVideoLayout.RESIZE_FILL, playerResizeMode(ASPECT_FILL, false))
        assertEquals(AspectRatioVideoLayout.RESIZE_ZOOM, playerResizeMode(ASPECT_FILL, true))
    }

    @Test fun originalStillUsesFitWithSurface() {
        assertEquals(AspectRatioVideoLayout.RESIZE_FIT, playerResizeMode(ASPECT_ORIGINAL, true))
    }

    @Test fun uhdCollapseBurstNeeds40DroppedFramesWithin3s() {
        assertTrue(UhdCollapsePolicy.isCollapseBurst(40, 3_000))
        assertTrue(UhdCollapsePolicy.isCollapseBurst(55, 1_200))
        assertFalse(UhdCollapsePolicy.isCollapseBurst(39, 3_000))
        assertFalse(UhdCollapsePolicy.isCollapseBurst(40, 3_001))
    }

    /**
     * 起播头几秒的成批丢帧是 4K 必经的 pin/configure 代价，不算塌陷。
     *
     * 现场：`dropped=50 in 1946ms` → 第 2 秒就重建视频层 → 画面花一下、音频断一下，
     * 之后 60 秒一帧不丢。这就是「4K 一开播就卡、就花」的全部来源。
     */
    @Test fun startupDropBurstIsNotACollapse() {
        assertFalse(UhdCollapsePolicy.isSustainedCollapse(1_946, 50, 1_946))
        assertFalse(UhdCollapsePolicy.isSustainedCollapse(5_999, 50, 2_000))
        assertTrue(UhdCollapsePolicy.isSustainedCollapse(6_000, 40, 2_000))
        assertFalse("宽限期后偶尔丢几帧不算", UhdCollapsePolicy.isSustainedCollapse(20_000, 3, 2_000))
    }

    @Test fun uhdCollapseUsesThreePlaneRecoveriesThenDowngrades() {
        for (done in 0 until UhdCollapsePolicy.MAX_PLANE_RECOVERIES) {
            assertEquals(
                UhdCollapseAction.PLANE_RECOVERY,
                UhdCollapsePolicy.decide(
                    uhd = true, foreground = true, replay = false,
                    bufferedMs = 5_000, sinceLastMs = 8_000,
                    planeRecoveries = done, alreadyDowngraded = false,
                ),
            )
        }
        assertEquals(
            UhdCollapseAction.DOWNGRADE,
            UhdCollapsePolicy.decide(
                uhd = true, foreground = true, replay = false,
                bufferedMs = 5_000, sinceLastMs = 8_000,
                planeRecoveries = UhdCollapsePolicy.MAX_PLANE_RECOVERIES,
                alreadyDowngraded = false,
            ),
        )
        assertEquals(
            UhdCollapseAction.NONE,
            UhdCollapsePolicy.decide(
                uhd = true, foreground = true, replay = false,
                bufferedMs = 5_000, sinceLastMs = 8_000,
                planeRecoveries = UhdCollapsePolicy.MAX_PLANE_RECOVERIES,
                alreadyDowngraded = true,
            ),
        )
    }

    @Test fun uhdCollapseGuardSkipsCooldownLowBufferAndIneligibleStates() {
        fun decide(
            uhd: Boolean = true,
            foreground: Boolean = true,
            replay: Boolean = false,
            bufferedMs: Long = 5_000,
            sinceLastMs: Long = 8_000,
        ) = UhdCollapsePolicy.decide(
            uhd = uhd, foreground = foreground, replay = replay,
            bufferedMs = bufferedMs, sinceLastMs = sinceLastMs,
            planeRecoveries = 0, alreadyDowngraded = false,
        )
        assertEquals(UhdCollapseAction.NONE, decide(uhd = false))
        assertEquals(UhdCollapseAction.NONE, decide(foreground = false))
        assertEquals(UhdCollapseAction.NONE, decide(replay = true))
        assertEquals(UhdCollapseAction.NONE, decide(bufferedMs = 2_999))
        assertEquals(UhdCollapseAction.NONE, decide(sinceLastMs = 7_999))
    }
}
