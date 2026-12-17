package com.nexttv

import com.nexttv.core.tv.DecoderPreferences
import com.nexttv.core.tv.emulatorSoftwareEligible
import com.nexttv.core.tv.hevcProfileIdc
import com.nexttv.core.tv.softwareChoiceDetail
import com.nexttv.core.tv.softwareVideoBudget
import com.nexttv.core.tv.uhdSoftwareAllowed
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A 方案（模拟器豁免）的护栏。
 *
 * 真机行为必须逐条不变：4K 永远不进自动软解预算，模拟器标识只能决定
 * “允不允许软解”，绝不能改预算数值。
 */
class EmulatorDecodePolicyTest {

    @Test
    fun budgetNeverCoversUhdEvenWithGenerousHardware() {
        // 8 核 / 512MB 堆 / 30fps 的“理想”条件，4K 仍必须被拒。
        assertFalse(softwareVideoBudget("video/hevc", 3840, 2160, 30f, 512, 8, false))
        assertFalse(softwareVideoBudget("video/hevc", 1920, 2160, 30f, 512, 8, false))
        assertFalse(softwareVideoBudget("video/avc", 4096, 2160, 30f, 512, 8, false))
    }

    @Test
    fun budgetStillAllowsHdHevcOnCapableDevice() {
        assertTrue(softwareVideoBudget("video/hevc", 1920, 1080, 30f, 256, 4, false))
        assertTrue(softwareVideoBudget("video/avc", 1280, 720, 60f, 256, 2, false))
    }

    @Test
    fun realDeviceAutoModeNeverUnlocksUhdSoftware() {
        assertFalse(uhdSoftwareAllowed(DecoderPreferences(), onEmulator = false))
        assertFalse(uhdSoftwareAllowed(DecoderPreferences(videoHardwareOnly = true), onEmulator = false))
    }

    @Test
    fun emulatorUnlocksUhdSoftware() {
        assertTrue(uhdSoftwareAllowed(DecoderPreferences(), onEmulator = true))
    }

    @Test
    fun manualSoftwareUnlocksUhdOnRealDevice() {
        assertTrue(uhdSoftwareAllowed(DecoderPreferences(videoSoftwareMime = "video/hevc"), onEmulator = false))
    }

    @Test
    fun realDeviceUhdSoftwareKeepsStutterWarning() {
        val label = softwareChoiceDetail(
            onEmulator = false, formatKnown = true, hasSoftware = true,
            claimsFormat = true, comfortable = false,
        )
        assertEquals("可能严重卡顿", label)
        assertFalse(label.contains("模拟器"))
    }

    @Test
    fun emulatorUhdSoftwareExplainsTheCeiling() {
        val label = softwareChoiceDetail(
            onEmulator = true, formatKnown = true, hasSoftware = true,
            claimsFormat = false, comfortable = false,
        )
        assertEquals("模拟器软解：8-bit 4K 可播放，帧率偏低", label)
    }

    @Test
    fun emulatorTenBitIsNamedAsTheRealLimit() {
        val label = softwareChoiceDetail(
            onEmulator = true, formatKnown = true, hasSoftware = true,
            claimsFormat = false, comfortable = false, emulatorTenBit = true,
        )
        assertEquals("模拟器不支持 10-bit，可能解码失败", label)
    }

    @Test
    fun unsupportedAndUnknownStatesWinOverEmulatorWording() {
        assertEquals(
            "视频加载后可选",
            softwareChoiceDetail(true, formatKnown = false, hasSoftware = false, claimsFormat = false, comfortable = false),
        )
        assertEquals(
            "系统支持软解，当前规格可能无法播放",
            softwareChoiceDetail(false, formatKnown = true, hasSoftware = true, claimsFormat = false, comfortable = false),
        )
        assertEquals(
            "硬解异常时可尝试",
            softwareChoiceDetail(false, formatKnown = true, hasSoftware = true, claimsFormat = true, comfortable = true),
        )
        // On an emulator the wording must stay emulator-specific even when the
        // declaration gate would have accepted the format.
        assertEquals(
            "模拟器软解：8-bit 4K 可播放，帧率偏低",
            softwareChoiceDetail(true, formatKnown = true, hasSoftware = true, claimsFormat = true, comfortable = true),
        )
    }

    @Test
    fun profileIdcParsesRfc6381HevcStrings() {
        assertEquals(2, hevcProfileIdc("hvc1.2.4.H153.B0"))
        assertEquals(1, hevcProfileIdc("hvc1.1.2.L153.80"))
        assertEquals(2, hevcProfileIdc("hev1.2.4.L120.B0"))
        assertEquals(null, hevcProfileIdc("avc1.640028"))
        assertEquals(null, hevcProfileIdc(""))
        assertEquals(null, hevcProfileIdc(null))
    }

    /**
     * 模拟器豁免的边界：只放行 ≤4K 的 8-bit，10-bit / 超 4K 一律拒绝。
     * 这是实测结论的固化：4K 8-bit 能出画，1080p 10-bit 也会 fatal。
     */
    @Test
    fun emulatorRelaxationStopsAtTenBitAndFourK() {
        assertTrue(emulatorSoftwareEligible("video/hevc", "hvc1.1.2.L120.90", 1920, 1080))
        assertTrue(emulatorSoftwareEligible("video/hevc", "hvc1.1.6.L150.90", 3840, 2160))
        assertFalse(emulatorSoftwareEligible("video/hevc", "hvc1.2.4.H153.B0", 3840, 2160))
        assertFalse(emulatorSoftwareEligible("video/hevc", "hvc1.2.4.L123.90", 1920, 1080))
        // Unknown profile string: cannot prove 10-bit, keep the relaxation.
        assertTrue(emulatorSoftwareEligible("video/hevc", null, 1920, 1080))
        assertFalse(emulatorSoftwareEligible("video/hevc", "hvc1.1.6.L150.90", 7680, 4320))
        assertFalse(emulatorSoftwareEligible("audio/mp4a-latm", null, 1920, 1080))
    }
}
