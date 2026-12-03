package com.nexttv

import com.nexttv.core.tv.DecoderPreferences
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
            claimsFormat = true, comfortable = false,
        )
        assertEquals("模拟器软解，可出画，帧率约 20", label)
    }

    @Test
    fun unsupportedAndUnknownStatesWinOverEmulatorWording() {
        assertEquals(
            "加载视频后可选",
            softwareChoiceDetail(true, formatKnown = false, hasSoftware = false, claimsFormat = false, comfortable = false),
        )
        assertEquals(
            "系统有软解，当前规格可能无法出画",
            softwareChoiceDetail(true, formatKnown = true, hasSoftware = true, claimsFormat = false, comfortable = false),
        )
        assertEquals(
            "硬解异常时可尝试",
            softwareChoiceDetail(true, formatKnown = true, hasSoftware = true, claimsFormat = true, comfortable = true),
        )
    }
}
