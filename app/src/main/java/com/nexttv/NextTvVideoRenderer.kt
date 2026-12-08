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
import com.nexttv.core.tv.sysPropInt
import com.nexttv.core.tv.uhdAvcRefused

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
    /** `debug.nexttv.avc4k=1` restores handing 4K H.264 to the vendor decoder (A/B only). */
    private val avcUhdVeto: Boolean = sysPropInt("debug.nexttv.avc4k", 0) == 0

    override fun getDecoderInfos(
        selector: MediaCodecSelector,
        format: Format,
        allowingCached: Boolean,
    ): List<MediaCodecInfo> {
        // 4K H.264: refuse before configure(). The vendor AVC decoder advertises
        // 4096x2304 but throws on configure, and the wedged OMX component then
        // kills every later H.264 tune in this process (see uhdAvcRefused).
        // Returning an empty list makes media3 report the track as unsupported,
        // so the player fails fast and the route/hop logic can move on — no codec
        // is ever configured, no component is left broken.
        if (avcUhdVeto && uhdAvcRefused(format.sampleMimeType, format.width, format.height)) {
            Log.w(
                "NextTVSwitch",
                "veto uhd avc ${format.width}x${format.height} codecs=${format.codecs} -> 不交给解码器，交回上层换线路",
            )
            return emptyList()
        }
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
    private var timeoutLogged = false

    override fun shouldDiscardDecoderInputBuffer(buffer: DecoderInputBuffer): Boolean {
        if (!awaitingRandomAccess) return super.shouldDiscardDecoderInputBuffer(buffer)
        val randomAccess = isRandomAccessPoint(videoMime(), buffer.data, buffer.isKeyFrame, containerMime())
        if (randomAccess) {
            awaitingRandomAccess = false
            val waited = if (discardStartedAt == 0L) 0L else SystemClock.elapsedRealtime() - discardStartedAt
            OpenGopState.markReady(if (buffer.isKeyFrame) "key" else "nal", waited)
            Log.w(
                TAG,
                "open-GOP guard: ready after $waited ms, skipped $discardedBeforeAccess samples" +
                    " (keyFlag=${buffer.isKeyFrame})"
            )
            return super.shouldDiscardDecoderInputBuffer(buffer)
        }
        val now = SystemClock.elapsedRealtime()
        if (discardStartedAt == 0L) discardStartedAt = now
        // 等到真正的起点为止。旧实现在 1 s 就放弃、把 mid-GOP 样本硬塞给解码器，
        // 换台后的第一张画就是参考帧缺失的花屏。现在上一层保留帧一直挡着，多等
        // 1~2 s 没有观感代价；真坏掉的线路由 8 s / 30 s 的首帧看门狗判死。
        val waited = now - discardStartedAt
        if (waited >= maxOpenGopWaitMillis()) {
            if (!timeoutLogged) {
                timeoutLogged = true
                OpenGopState.markTimeout(waited)
                Log.w(
                    TAG,
                    "open-GOP guard: still no random-access point after " + waited +
                        " ms (limit ${maxOpenGopWaitMillis()} ms), dropping mid-GOP samples"
                )
            }
            discardedBeforeAccess++
            return true
        }
        discardedBeforeAccess++
        if (!firstDiscardLogged) {
            firstDiscardLogged = true
            Log.w(TAG, "open-GOP guard: stream starts mid-GOP, waiting for random access point")
        }
        return true
    }

    override fun onPositionReset(positionUs: Long, joining: Boolean, allowReadingAhead: Boolean) {
        awaitingRandomAccess = true
        discardStartedAt = 0L
        discardedBeforeAccess = 0
        firstDiscardLogged = false
        timeoutLogged = false
        super.onPositionReset(positionUs, joining, allowReadingAhead)
    }

    private fun videoMime(): String? =
        runCatching { getCodecInputFormat()?.sampleMimeType }.getOrNull()

    /** Only MPEG-TS samples are Annex-B; other containers need the extractor flag. */
    private fun containerMime(): String? =
        runCatching { getCodecInputFormat()?.containerMimeType }.getOrNull()

    /** 只决定「等待超时」何时记诊断；HEVC 开 GOP 的 CRA 间隔可以超过 2 s。 */
    private fun maxOpenGopWaitMillis(): Long =
        if (videoMime() == androidx.media3.common.MimeTypes.VIDEO_H265) 3_000L else 2_000L

    private companion object {
        const val TAG = "NextTVGop"
    }
}
