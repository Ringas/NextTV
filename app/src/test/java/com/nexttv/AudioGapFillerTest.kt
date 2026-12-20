package com.nexttv

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.exoplayer.audio.AudioSink
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.lang.reflect.Proxy
import java.nio.ByteBuffer
import java.nio.ByteOrder
import com.nexttv.player.AudioGapFillerSink
import com.nexttv.player.AudioGapLog
import com.nexttv.player.alignedGapBytes

class AudioGapFillerTest {
    @Before fun silenceLog() {
        AudioGapLog.logger = {}
    }

    private data class Fed(val ptsUs: Long, val bytes: Int, val allZero: Boolean)

    private fun pcm(frames: Int, fill: Byte = 1): ByteBuffer {
        val bytes = frames * 4
        val buf = ByteBuffer.allocateDirect(bytes).order(ByteOrder.LITTLE_ENDIAN)
        repeat(bytes) { buf.put(fill) }
        buf.flip()
        return buf
    }

    private fun fakeSink(fed: MutableList<Fed>): AudioSink =
        Proxy.newProxyInstance(AudioSink::class.java.classLoader, arrayOf(AudioSink::class.java)) { _, method, args ->
            when (method.name) {
                "handleBuffer" -> {
                    val buf = args[0] as ByteBuffer
                    val pts = args[1] as Long
                    val bytes = buf.remaining()
                    val dup = buf.duplicate()
                    var allZero = true
                    while (dup.hasRemaining()) {
                        if (dup.get().toInt() != 0) {
                            allZero = false
                            break
                        }
                    }
                    fed += Fed(pts, bytes, allZero)
                    buf.position(buf.limit())
                    true
                }
                else -> when (method.returnType) {
                    java.lang.Boolean.TYPE -> false
                    java.lang.Integer.TYPE -> 0
                    java.lang.Long.TYPE -> 0L
                    else -> null
                }
            }
        } as AudioSink

    private fun newSink(fed: MutableList<Fed>): AudioGapFillerSink {
        val sink = AudioGapFillerSink(fakeSink(fed))
        val format = Format.Builder()
            .setSampleRate(48_000)
            .setChannelCount(2)
            .setPcmEncoding(C.ENCODING_PCM_16BIT)
            .setSampleMimeType(MimeTypes.AUDIO_RAW)
            .build()
        sink.configure(format, 0, null)
        return sink
    }

    // 48 kHz stereo 16-bit PCM: 192000 bytes/s, 4 bytes per frame, 1024 frames per AAC frame (21333 us).
    @Test fun `one missing AAC frame becomes one frame of silence`() {
        assertEquals(4096, alignedGapBytes(21_333L, 192_000L, 4))
    }

    @Test fun `ten missing AAC frames become ten frames of silence`() {
        assertEquals(40_960, alignedGapBytes(213_334L, 192_000L, 4))
    }

    @Test fun `gap bytes are rounded to whole frames and non-positive drift is ignored`() {
        assertEquals(4, alignedGapBytes(21L, 192_000L, 4))
        assertEquals(0, alignedGapBytes(0L, 192_000L, 4))
        assertEquals(0, alignedGapBytes(-5_000L, 192_000L, 4))
    }

    @Test fun `small audio PTS gap is filled with silence so delegate sees continuous timestamps`() {
        val fed = mutableListOf<Fed>()
        val sink = newSink(fed)
        assertTrue(sink.handleBuffer(pcm(1024), 0L, 0))
        assertTrue(sink.handleBuffer(pcm(1024), 21_333L, 0))
        // Source skipped one AAC frame: PTS jumps to 63_999 us while 42_666 us was expected.
        assertTrue(sink.handleBuffer(pcm(1024), 63_999L, 0))
        assertEquals(4, fed.size)
        assertEquals(Fed(0L, 4096, false), fed[0])
        assertEquals(Fed(21_333L, 4096, false), fed[1])
        assertEquals(Fed(42_666L, 4096, true), fed[2])
        assertEquals(Fed(63_999L, 4096, false), fed[3])
    }

    @Test fun `large discontinuity is passed through untouched`() {
        val fed = mutableListOf<Fed>()
        val sink = newSink(fed)
        assertTrue(sink.handleBuffer(pcm(1024), 0L, 0))
        assertTrue(sink.handleBuffer(pcm(1024), 1_000_000L, 0))
        assertEquals(2, fed.size)
        assertEquals(Fed(1_000_000L, 4096, false), fed[1])
    }
}
