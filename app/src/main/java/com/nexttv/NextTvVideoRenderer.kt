// SPDX-License-Identifier: GPL-3.0-only
package com.nexttv

import android.content.Context
import android.os.Handler
import android.os.SystemClock
import android.util.Log
import androidx.media3.common.Format
import androidx.media3.decoder.DecoderInputBuffer
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.mediacodec.MediaCodecAdapter
import androidx.media3.exoplayer.mediacodec.MediaCodecInfo
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.video.MediaCodecVideoRenderer
import androidx.media3.exoplayer.video.VideoRendererEventListener

/**
 * Media3 normally falls back to any decoder after a 4K decoder failure. On TV
 * boxes that often means a software decoder, which is worse than stopping and
 * switching to another route. For UHD formats keep only non-software decoders
 * unless the user explicitly chose software ([allowUhdSoftware]).
 */
@UnstableApi
internal class NextTvVideoRenderer(
    context: Context,
    codecAdapterFactory: MediaCodecAdapter.Factory,
    mediaCodecSelector: MediaCodecSelector,
    allowedJoiningTimeMs: Long,
    enableDecoderFallback: Boolean,
    eventHandler: Handler,
    eventListener: VideoRendererEventListener,
    maxDroppedFramesToNotify: Int,
    private val allowUhdSoftware: Boolean = false,
) : MediaCodecVideoRenderer(
    context,
    codecAdapterFactory,
    mediaCodecSelector,
    allowedJoiningTimeMs,
    enableDecoderFallback,
    eventHandler,
    eventListener,
    maxDroppedFramesToNotify,
) {
    override fun getDecoderInfos(
        selector: MediaCodecSelector,
        format: Format,
        allowingCached: Boolean,
    ): List<MediaCodecInfo> {
        val infos = super.getDecoderInfos(selector, format, allowingCached)
        if (!isUhd(format) || allowUhdSoftware) return infos
        // Auto / hardware path: never silently fall into software on UHD.
        // If the device only advertises software for this 4K stream, keep it
        // rather than returning an empty list and killing the channel.
        return infos.filterNot(::isSoftware).ifEmpty { infos }
    }

    private fun isUhd(format: Format): Boolean =
        format.height >= 2160 || format.width >= 3840

    /** Vendor names are more reliable than the hardware flag on several TV SoCs. */
    private fun isSoftware(info: MediaCodecInfo): Boolean =
        info.softwareOnly ||
            info.name.startsWith("OMX.google.", ignoreCase = true) ||
            info.name.startsWith("c2.android.", ignoreCase = true)

    // A live TS join usually starts in the middle of an open GOP. Feeding P/B
    // frames whose references were never decoded produces a corrupt first
    // picture (or a decoder error) on several TV SoCs. Drop video samples until
    // the first true random-access point, then hand the stream to MediaCodec.
    private var awaitingRandomAccess = true
    private var discardStartedAt = 0L
    private var discardedBeforeAccess = 0
    private var firstDiscardLogged = false

    override fun shouldDiscardDecoderInputBuffer(buffer: DecoderInputBuffer): Boolean {
        if (!awaitingRandomAccess) return super.shouldDiscardDecoderInputBuffer(buffer)
        val randomAccess = isRandomAccessPoint(videoMime(), buffer.data, buffer.isKeyFrame)
        if (randomAccess) {
            awaitingRandomAccess = false
            if (discardedBeforeAccess > 0) {
                Log.i(
                    TAG,
                    "open-GOP guard: skipped $discardedBeforeAccess samples in " +
                        (SystemClock.elapsedRealtime() - discardStartedAt) + " ms before IDR"
                )
            }
            return super.shouldDiscardDecoderInputBuffer(buffer)
        }
        val now = SystemClock.elapsedRealtime()
        if (discardStartedAt == 0L) discardStartedAt = now
        // Never hide a channel forever because its encoder only emits CRA/BLA
        // frames or the extractor cannot expose NAL types. Five seconds is
        // longer than a normal live GOP.
        if (now - discardStartedAt >= MAX_OPEN_GOP_WAIT_MS) {
            awaitingRandomAccess = false
            Log.w(
                TAG,
                "open-GOP guard: no random-access point after " +
                    (now - discardStartedAt) + " ms, feeding samples anyway"
            )
            return super.shouldDiscardDecoderInputBuffer(buffer)
        }
        discardedBeforeAccess++
        if (!firstDiscardLogged) {
            firstDiscardLogged = true
            Log.i(TAG, "open-GOP guard: stream starts mid-GOP, waiting for IDR")
        }
        return true
    }

    override fun onPositionReset(positionUs: Long, joining: Boolean, allowReadingAhead: Boolean) {
        awaitingRandomAccess = true
        discardStartedAt = 0L
        discardedBeforeAccess = 0
        firstDiscardLogged = false
        super.onPositionReset(positionUs, joining, allowReadingAhead)
    }

    private fun videoMime(): String? =
        runCatching { getCodecInputFormat()?.sampleMimeType }.getOrNull()

    private companion object {
        const val TAG = "NextTVGop"
        const val MAX_OPEN_GOP_WAIT_MS = 5000L
    }
}
