// SPDX-License-Identifier: GPL-3.0-only
package com.nexttv.core.tv

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 4K H.264 必须在交给解码器之前就拒掉。
 *
 * 现场证据（TCL MT5879，2026-12-08 01:37-01:40）：
 *  `OMX.MS.AVC.Decoder` 在 media_codecs.xml 里声明 `size max="4096x2304"`，
 *  media3 因此判 `format_supported=YES` 并去 configure，结果 native_configure
 *  抛 IllegalArgumentException；更致命的是该 OMX 组件随后卡死，同一进程内
 *  之后 6 个 720p/1080p 频道连续 DECODER_INIT_FAILED（只有 force-stop 才能恢复）。
 *  用户看到的现象是「什么台都播不出」，被误判成上游 ysp 挂了。
 */
class UhdAvcRefusalTest {

    @Test
    fun `uhd avc is refused`() {
        assertTrue(uhdAvcRefused("video/avc", 3840, 2160))
        assertTrue(uhdAvcRefused("video/avc", 4096, 2160))
        assertTrue(uhdAvcRefused("video/avc", 3840, 1600))
    }

    @Test
    fun `hevc uhd stays allowed`() {
        // CCTV4K 实测 HEVC 3840x2160 HLG 首帧 2.1s 正常出画，不能被误伤。
        assertFalse(uhdAvcRefused("video/hevc", 3840, 2160))
        assertFalse(uhdAvcRefused("video/hevc", 4096, 2160))
    }

    @Test
    fun `hd avc stays allowed`() {
        assertFalse(uhdAvcRefused("video/avc", 1920, 1080))
        assertFalse(uhdAvcRefused("video/avc", 1920, 1088))
        assertFalse(uhdAvcRefused("video/avc", 1280, 720))
    }

    @Test
    fun `other codecs and unknown mime are untouched`() {
        assertFalse(uhdAvcRefused("video/mpeg2", 3840, 2160))
        assertFalse(uhdAvcRefused("video/av01", 3840, 2160))
        assertFalse(uhdAvcRefused(null, 3840, 2160))
    }
}
