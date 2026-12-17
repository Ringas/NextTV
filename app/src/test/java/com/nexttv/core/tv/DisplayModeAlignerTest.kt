package com.nexttv.core.tv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** 4K 显示模式对齐：只选 4K@素材帧率，绝不降级 1080p；TCL Android 11 保持原生。 */
class DisplayModeAlignerTest {
    private val modes = listOf(
        DisplayModeOption(1, 1920, 1080, 50f),
        DisplayModeOption(2, 1920, 1080, 60f),
        DisplayModeOption(3, 3840, 2160, 50f),
        DisplayModeOption(4, 3840, 2160, 60f),
    )

    @Test
    fun uhdMatchesSourceFrameRate() {
        assertEquals(3, DisplayModeAligner.chooseUhdMode(modes, 50f)?.id)
        assertEquals(4, DisplayModeAligner.chooseUhdMode(modes, 60f)?.id)
        // 25fps 素材按倍频匹配 50Hz
        assertEquals(3, DisplayModeAligner.chooseUhdMode(modes, 25f)?.id)
        // 帧率未知时按 50fps 素材优先
        assertEquals(3, DisplayModeAligner.chooseUhdMode(modes, 0f)?.id)
    }

    @Test
    fun neverDowngradesTo1080p() {
        // 电视只报 1080p 模式（TCL Q10K 现场就是这样）：保持原生，不选 1080p
        assertNull(DisplayModeAligner.chooseUhdMode(modes.filter { it.width == 1920 }, 50f))
        // 有 4K 模式但不匹配素材帧率：保持原生，不降级
        val uhd30 = modes.filter { it.width == 1920 } + DisplayModeOption(5, 3840, 2160, 30f)
        assertNull(DisplayModeAligner.chooseUhdMode(uhd30, 50f))
        assertNull(DisplayModeAligner.chooseUhdMode(emptyList(), 50f))
    }

    @Test
    fun prefers3840OverDci4096() {
        val dci = listOf(
            DisplayModeOption(1, 4096, 2160, 50f),
            DisplayModeOption(2, 3840, 2160, 50f),
        )
        assertEquals(2, DisplayModeAligner.chooseUhdMode(dci, 50f)?.id)
    }

    @Test
    fun tclAndroid11KeepsNativeMode() {
        assertEquals(true, DisplayModeAligner.keepsNativeMode(sdk = 30, maker = "TCL"))
        assertEquals(true, DisplayModeAligner.keepsNativeMode(sdk = 30, maker = "tcl mt5879"))
        assertEquals(false, DisplayModeAligner.keepsNativeMode(sdk = 31, maker = "TCL"))
        assertEquals(false, DisplayModeAligner.keepsNativeMode(sdk = 30, maker = "Xiaomi"))
    }
}
