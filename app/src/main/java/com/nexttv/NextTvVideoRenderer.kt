// SPDX-License-Identifier: GPL-3.0-only
package com.nexttv

import android.content.Context
import android.os.Handler
import androidx.media3.common.Format
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.mediacodec.MediaCodecAdapter
import androidx.media3.exoplayer.mediacodec.MediaCodecInfo
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.video.MediaCodecVideoRenderer
import androidx.media3.exoplayer.video.VideoRendererEventListener

/**
 * Media3 normally falls back to any decoder after a 4K decoder failure. On TV
 * boxes that often means a software decoder (or a decoder that only claims 4K),
 * which is worse than stopping and switching to another route. For UHD formats
 * keep only non-software decoders; the selector's OEM order is preserved.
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
        if (!isUhd(format)) return infos
        // If the TV only advertises a software codec for this 4K stream, keep
        // it rather than returning an empty list and killing the channel.
        return infos.filterNot(::isSoftware).ifEmpty { infos }
    }

    private fun isUhd(format: Format): Boolean =
        format.height >= 2160 || format.width >= 3840

    /** Vendor names are more reliable than the hardware flag on several TV SoCs. */
    private fun isSoftware(info: MediaCodecInfo): Boolean =
        info.softwareOnly ||
            info.name.startsWith("OMX.google.", ignoreCase = true) ||
            info.name.startsWith("c2.android.", ignoreCase = true)
}
