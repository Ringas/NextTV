package com.nexttv

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import com.nexttv.player.isRandomAccessPoint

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
}
