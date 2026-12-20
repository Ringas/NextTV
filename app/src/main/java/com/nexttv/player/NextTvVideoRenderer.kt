// SPDX-License-Identifier: GPL-3.0-only
package com.nexttv.player

import com.nexttv.core.log.LogTags

import android.content.Context
import android.os.Handler
import android.os.SystemClock
import android.util.Log
import androidx.media3.common.Format
import androidx.media3.decoder.DecoderInputBuffer
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.mediacodec.MediaCodecAdapter
import androidx.media3.exoplayer.mediacodec.MediaCodecInfo
import com.nexttv.core.tv.isUhdVideo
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
        // 4K/8K 只走硬件解码。设备只报了软件解码器时**返回空**，让播放明确失败，
        // 由会话给出「该设备不支持超高清」——不再退回软解。4K 软解就算能出画也
        // 只有个位数帧率，观感等同黑屏，但会让"没画面"这件事拖到永远不报错。
        // 观众要软解，可以在播放详情里手动切，那条路径由 allowUhdSoftware 放行。
        return infos.filterNot(::isSoftware)
    }

    private fun isUhd(format: Format): Boolean = isUhdVideo(format.width, format.height)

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
    private var gaveUpLogged = false

    override fun shouldDiscardDecoderInputBuffer(buffer: DecoderInputBuffer): Boolean {
        // A76：open-GOP guard 默认关闭。A88（4K 能出画的那一版）没有这一层，
        // 它是后来为"直播中途加入出花屏"加的。实测 4K HEVC 上解码器只收到极少输入
        // （To NativeWindow 1 之后就没有下文），需要排除 guard 认不出 TS 内 HEVC
        // 关键帧、从而一直丢帧的可能。保留实现，只用一个开关控制。
        if (!OPEN_GOP_GUARD) return super.shouldDiscardDecoderInputBuffer(buffer)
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
        // Never feed P/B frames whose references are missing: a corrupt first
        // picture is not an acceptable trade for a shorter wait.
        //
        // 上限 5 s：超过就不再把它当成「马上就有 IDR」，只用于日志与兜底判定。
        // 注意实际出画时间由上游 IDR 到点决定，不由这个常量决定——实测 CGTN
        // 无论上限 5 s 还是 8.5 s，都是 6.4 s 左右出画（IDR 在那一刻才到）。
        // 所以抬到 8.5 s 并没有换来更快，只是把黑屏期写得更长，体验更差。
        //
        // 超过上限也**不再强喂**：继续丢帧，等真正的 IDR。这样既不会为了凑
        // 时长去喂 P 帧（花屏），也不会卡死——只要上游按周期给 IDR 就会放行；
        // 真的一直没有 IDR，由首帧看门狗判超时、换线路或报错。
        if (now - discardStartedAt >= MAX_OPEN_GOP_WAIT_MS) {
            discardedBeforeAccess++
            if (!gaveUpLogged) {
                gaveUpLogged = true
                Log.w(
                    TAG,
                    "open-GOP guard: still no IDR after " +
                        (now - discardStartedAt) + " ms, keeping P frames dropped " +
                        "(watchdog decides); discarded=$discardedBeforeAccess"
                )
            }
            return true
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
        gaveUpLogged = false
        super.onPositionReset(positionUs, joining, allowReadingAhead)
    }

    private fun videoMime(): String? =
        runCatching { getCodecInputFormat()?.sampleMimeType }.getOrNull()

    private companion object {
        const val TAG = LogTags.GOP
        // 只作日志/兜底判定；实际出画由上游 IDR 到点决定。
        const val MAX_OPEN_GOP_WAIT_MS = 5000L
        const val OPEN_GOP_GUARD = false
    }
}
