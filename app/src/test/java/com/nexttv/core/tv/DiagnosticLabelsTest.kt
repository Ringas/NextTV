package com.nexttv.core.tv

import org.junit.Assert.assertEquals
import org.junit.Test

/** Locks the panel's rule that a dash always carries its reason. */
class DiagnosticLabelsTest {
    @Test
    fun liveDashWithoutReasonStaysBare() {
        assertEquals("—", notedLabel(0L, ""))
        assertEquals("—", notedText("—", ""))
        assertEquals("起播中", startupTotalLabel(0L, failed = false))
    }

    @Test
    fun deadAttemptNamesDecodeFailureOnEveryDash() {
        assertEquals("—（解码失败）", notedLabel(0L, "解码失败"))
        assertEquals("—（解码失败）", notedText("—", "解码失败"))
        assertEquals("失败", startupTotalLabel(0L, failed = true))
        // A failure note must never overwrite a value that was actually measured.
        assertEquals("1.2 s", notedLabel(1200L, "解码失败"))
        assertEquals("1080P", notedText("1080P", "解码失败"))
    }

    @Test
    fun measuredStartupStillWinsOverFailedFlag() {
        assertEquals("1.5 s", startupTotalLabel(1500L, failed = true))
    }
}

class FailureDisplayTest {
    private val decodeFailed = PlaybackSession.FailureInfo(
        code = "ERROR_CODE_DECODING_FAILED",
        message = "音视频解码失败",
        format = null,
    )

    @Test
    fun decodeFailureNeverReadsAsLoading() {
        val d = failureDisplay(decodeFailed, totalMs = 0L, packetMs = 0L, prepareMs = 900L, readyAt = 0L, firstFrameAt = 0L, decoderLabel = "OMX.google.hevc.decoder")
        assertEquals("失败", startupTotalLabel(0L, d.failed))
        assertEquals("解码失败", d.frameNote)
        assertEquals("解码失败·未见 READY", d.packetNote)
        // The first byte did arrive, so do not claim otherwise.
        assertEquals("", d.bytesNote)
        assertEquals("失败原因", d.rowLabel)
        assertEquals("ERROR_CODE_DECODING_FAILED · 音视频解码失败 · OMX.google.hevc.decoder", d.rowValue)
    }

    @Test
    fun noFirstByteSaysNoDataInsteadOfBlamingTheDecoder() {
        val d = failureDisplay(decodeFailed, totalMs = 0L, packetMs = 0L, prepareMs = 0L, readyAt = 0L, firstFrameAt = 0L, decoderLabel = "OMX.google.hevc.decoder")
        assertEquals("未读到数据", d.bytesNote)
        assertEquals("—（未读到数据）", notedLabel(0L, d.bytesNote))
    }

    @Test
    fun midPlayErrorIsAnInterruptionNotAStartupFailure() {
        val d = failureDisplay(decodeFailed, totalMs = 1500L, packetMs = 0L, prepareMs = 800L, readyAt = 1500L, firstFrameAt = 1500L, decoderLabel = "c2.qti.hevc.decoder")
        assertEquals(false, d.failed)
        assertEquals("", d.deadNote)
        assertEquals("中断原因", d.rowLabel)
        assertEquals("1.5 s", startupTotalLabel(1500L, d.failed))
    }

    @Test
    fun healthyStartupHasNoFailureRowAndKeepsPlainDashes() {
        val d = failureDisplay(null, totalMs = 1400L, packetMs = 0L, prepareMs = 700L, readyAt = 1400L, firstFrameAt = 1400L, decoderLabel = "OMX.qcom.video.decoder.avc")
        assertEquals(null, d.rowLabel)
        // READY arrived with the first frame: still explained, never bare.
        assertEquals("READY 晚于出画", d.packetNote)
        assertEquals("—（READY 晚于出画）", notedLabel(0L, d.packetNote))
    }
}
