package com.nexttv.core.tv

import androidx.media3.common.C
import androidx.media3.common.ColorInfo
import org.junit.Assert.assertEquals
import org.junit.Test

/** 色彩诊断：源元数据完整进日志；源没带元数据时不冒充 SDR。 */
class ColorDiagnosticsTest {
    @Test
    fun colorInfoLogCarriesAllFields() {
        val info = ColorInfo.Builder()
            .setColorSpace(C.COLOR_SPACE_BT2020)
            .setColorTransfer(C.COLOR_TRANSFER_HLG)
            .setColorRange(C.COLOR_RANGE_LIMITED)
            .setLumaBitdepth(10)
            .setChromaBitdepth(10)
            .build()
        assertEquals(
            "space=bt2020/transfer=hlg/range=limited/luma=10/chroma=10/hdrStatic=0",
            colorInfoLogLabel(info),
        )
        assertEquals("HLG · BT.2020 · 10bit", sourceColorLabel(info))
    }

    @Test
    fun missingColorMetadataIsNotClaimedAsSdr() {
        assertEquals("none", colorInfoLogLabel(null))
        assertEquals("未标注", sourceColorLabel(null))
        val sdr = ColorInfo.Builder()
            .setColorSpace(C.COLOR_SPACE_BT709)
            .setColorTransfer(C.COLOR_TRANSFER_SDR)
            .setColorRange(C.COLOR_RANGE_LIMITED)
            .setLumaBitdepth(8)
            .build()
        assertEquals("SDR · BT.709 · 8bit", sourceColorLabel(sdr))
    }

    @Test
    fun displayModeTextFormatsRefresh() {
        assertEquals("3840x2160@50", displayModeText(3840, 2160, 50f))
    }
}
