package com.nexttv

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer

class OpenGopGuardTest {
    private fun sample(vararg values: Int): ByteBuffer =
        ByteBuffer.wrap(ByteArray(values.size) { values[it].toByte() })

    @Test fun avcIdrIsAccepted() {
        assertTrue(isRandomAccessPoint("video/avc", sample(0, 0, 0, 1, 0x65, 0x88), false))
    }

    @Test fun avcOpenGopIFrameIsRejectedEvenWhenFlaggedKey() {
        // NAL type 1: an I/P frame that may be marked as a key frame by TS.
        assertFalse(isRandomAccessPoint("video/avc", sample(0, 0, 0, 1, 0x41, 0x9a), true))
    }

    @Test fun avcSpsPpsBeforeIdrIsAccepted() {
        val bytes = sample(
            0, 0, 0, 1, 0x67, 0x42,
            0, 0, 0, 1, 0x68, 0xce,
            0, 0, 0, 1, 0x65, 0x88,
        )
        assertTrue(isRandomAccessPoint("video/avc", bytes, false))
    }

    @Test fun hevcIrapIsAccepted() {
        // NAL type 19 (IDR_W_RADL): header 0x26.
        assertTrue(isRandomAccessPoint("video/hevc", sample(0, 0, 0, 1, 0x26, 0x01), false))
        // NAL type 21 (CRA): header 0x2a.
        assertTrue(isRandomAccessPoint("video/hevc", sample(0, 0, 1, 0x2a, 0x01), false))
    }

    @Test fun hevcOpenGopFrameIsRejected() {
        // NAL type 1 (TRAIL_R): header 0x02.
        assertFalse(isRandomAccessPoint("video/hevc", sample(0, 0, 0, 1, 0x02, 0x01), true))
    }

    @Test fun otherCodecsKeepExtractorKeyFlag() {
        assertTrue(isRandomAccessPoint("video/mpeg2", sample(0, 0, 1, 0), true))
        assertFalse(isRandomAccessPoint("video/mpeg2", sample(0, 0, 1, 0), false))
    }

    @Test fun missingDataFallsBackToKeyFlag() {
        assertTrue(isRandomAccessPoint("video/avc", null, true))
        assertFalse(isRandomAccessPoint("video/avc", null, false))
    }

    /**
     * fMP4/Matroska 的样本是长度前缀而不是 Annex-B start code，扫不出 NAL 就
     * 无从判断。这时必须信提取器的关键帧标志，否则 HLS-FMP4 会被永久当成
     * mid-GOP 丢掉。MPEG-TS 仍然走严格的 NAL 判定。
     */
    @Test fun nonTsContainerFallsBackToKeyFlag() {
        val avcc = sample(0, 0, 0, 0x12, 0x65, 0x88, 0x84)
        assertTrue(isRandomAccessPoint("video/avc", avcc, true, "video/mp4"))
        assertFalse(isRandomAccessPoint("video/avc", avcc, false, "video/mp4"))
        // 即使扫得到 start code，非 TS 容器也不拿它当起解依据（可能是长度前缀巧合）。
        assertTrue(isRandomAccessPoint("video/avc", sample(0, 0, 0, 1, 0x41, 0x9a), true, "video/mp4"))
    }

    @Test fun unknownContainerWithoutStartCodesFallsBackToKeyFlag() {
        val avcc = sample(0, 0, 0, 0x12, 0x65, 0x88, 0x84)
        assertTrue(isRandomAccessPoint("video/avc", avcc, true))
        assertFalse(isRandomAccessPoint("video/avc", avcc, false))
    }

    /**
     * open-GOP 的 CGTN 类流（实测 4.7 s 分片里 232 个切片全是 NAL type 1、type 5 一个
     * 都没有）只靠 SEI recovery_point 声明可起解点。旧实现不认它，于是每次换台都要
     * 空等到 5 s 上限，然后强行喂 mid-GOP 样本 —— 用户看到的就是「卡住几秒 + 花屏」。
     */
    @Test fun avcSeiRecoveryPointIsAccepted() {
        // NAL type 6 (SEI), payload type 6 (recovery_point), size 1, payload 0x00.
        assertTrue(isRandomAccessPoint("video/avc", sample(0, 0, 0, 1, 0x06, 0x06, 0x01, 0x00), false))
    }

    @Test fun avcSeiWithoutRecoveryPointIsRejected() {
        // payload type 5 (user_data_unregistered), size 2.
        assertFalse(isRandomAccessPoint("video/avc", sample(0, 0, 0, 1, 0x06, 0x05, 0x02, 0xaa, 0xbb), false))
    }

    @Test fun hevcPrefixSeiRecoveryPointIsAccepted() {
        // HEVC NAL type 39 (PREFIX_SEI): header 0x4e.
        assertTrue(isRandomAccessPoint("video/hevc", sample(0, 0, 0, 1, 0x4e, 0x06, 0x01, 0x00), false))
    }

    @Test fun truncatedSeiDoesNotCrash() {
        assertFalse(isRandomAccessPoint("video/avc", sample(0, 0, 0, 1, 0x06, 0xff), false))
    }
}
