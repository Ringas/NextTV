// SPDX-License-Identifier: GPL-3.0-only
package com.nexttv.player

import com.nexttv.core.log.LogTags

import android.content.Context
import android.os.Handler
import android.util.Log
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.audio.AudioRendererEventListener
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.video.VideoRendererEventListener
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Prefer system audio; retain JLayer MP2 when unsupported or an explicit bounded fallback is requested. */
@UnstableApi
class NextTvRenderersFactory(
    context: Context,
    private val preferMp2Software: Boolean = false,
    private val forcePcm: Boolean = false,
    /** True only when the user manually forced software decode for this session. */
    private val allowUhdSoftware: Boolean = false,
) : DefaultRenderersFactory(context) {
    companion object { const val PLAIN_VIDEO = false }

    override fun buildVideoRenderers(
        context: Context,
        extensionRendererMode: Int,
        mediaCodecSelector: MediaCodecSelector,
        enableDecoderFallback: Boolean,
        eventHandler: Handler,
        eventListener: VideoRendererEventListener,
        allowedJoiningTimeMs: Long,
        out: ArrayList<Renderer>
    ) {
        if (PLAIN_VIDEO) {
            super.buildVideoRenderers(context, extensionRendererMode, mediaCodecSelector,
                enableDecoderFallback, eventHandler, eventListener, allowedJoiningTimeMs, out)
            return
        }
        // 这里曾经把 eventListener 包一层只转发 onDroppedFrames（为了打丢帧日志）。
        // VideoRendererEventListener 其余方法是接口默认空实现，包一层等于把
        // onRenderedFirstFrame / onVideoSizeChanged / onVideoDecoderInitialized 全
        // 吞掉：画面明明在播，播放会话却永远 rendered=false、videoSize=0x0、
        // decoder 为空，30 秒后被首帧看门狗判超时并自动跳台——所有终端都被这条
        // 链路拖垮。丢帧日志改由 AnalyticsListener.onDroppedVideoFrames 记录，
        // 事件监听器必须原样透传给 media3。
        // UHD refuses silent software fallback unless the user explicitly chose it.
        out.add(
            NextTvVideoRenderer(
                context = context,
                codecAdapterFactory = codecAdapterFactory,
                mediaCodecSelector = mediaCodecSelector,
                allowedJoiningTimeMs = allowedJoiningTimeMs,
                enableDecoderFallback = enableDecoderFallback,
                eventHandler = eventHandler,
                eventListener = eventListener,
                maxDroppedFramesToNotify = DefaultRenderersFactory.MAX_DROPPED_VIDEO_FRAME_COUNT_TO_NOTIFY,
                allowUhdSoftware = allowUhdSoftware,
            )
        )
    }

    override fun buildAudioSink(context:Context,enableFloatOutput:Boolean,enableAudioTrackPlaybackParams:Boolean):AudioSink? {
        val sink = if(!forcePcm)super.buildAudioSink(context,enableFloatOutput,enableAudioTrackPlaybackParams)
        else androidx.media3.exoplayer.audio.DefaultAudioSink.Builder(context)
            .setAudioCapabilities(androidx.media3.exoplayer.audio.AudioCapabilities.DEFAULT_AUDIO_CAPABILITIES)
            .setEnableFloatOutput(false).setEnableAudioTrackPlaybackParams(enableAudioTrackPlaybackParams).build()
        return sink?.let(::AudioGapFillerSink)
    }


    override fun buildAudioRenderers(
        context: Context,
        extensionRendererMode: Int,
        mediaCodecSelector: MediaCodecSelector,
        enableDecoderFallback: Boolean,
        audioSink: AudioSink,
        eventHandler: Handler,
        eventListener: AudioRendererEventListener,
        out: ArrayList<Renderer>
    ) {
        if(preferMp2Software)out.add(Mp2AudioRenderer(eventHandler,eventListener,audioSink))
        super.buildAudioRenderers(
            context,
            extensionRendererMode,
            mediaCodecSelector,
            enableDecoderFallback,
            audioSink,
            eventHandler,
            eventListener,
            out
        )
        if(!preferMp2Software)out.add(Mp2AudioRenderer(eventHandler,eventListener,audioSink))
    }
}

/**
 * Some live streams drop a few audio frames now and then, so the audio PTS
 * occasionally jumps forward by 1–6 AAC frames (21–128 ms). Media3 plays the
 * remaining frames back-to-back and only notices the drift once it exceeds
 * 200 ms; it then resyncs the audio clock forward and makes the video renderer
 * drop ~10 frames to catch up, which shows up as a periodic ~0.2 s stutter.
 * Filling those small gaps with silence keeps the audio timeline continuous,
 * so the video renderer never has to drop frames and A/V stays in sync.
 */
@UnstableApi
internal class AudioGapFillerSink(private val delegate: AudioSink) : AudioSink by delegate {
    private var bytesPerFrame = 0
    private var bytesPerSecond = 0L
    private var expectedPtsUs = C.TIME_UNSET
    private var currentPtsUs = C.TIME_UNSET
    private var currentStartBytes = 0
    private var pendingPtsUs = C.TIME_UNSET
    private var silence: ByteBuffer? = null
    private var silencePtsUs = 0L

    override fun configure(inputFormat: Format, specifiedBufferSize: Int, outputChannels: IntArray?) {
        resetTracking()
        val channels = inputFormat.channelCount.takeIf { it > 0 } ?: 2
        val bytesPerSample = when (inputFormat.pcmEncoding) {
            C.ENCODING_PCM_8BIT -> 1
            C.ENCODING_PCM_24BIT -> 3
            C.ENCODING_PCM_32BIT, C.ENCODING_PCM_FLOAT -> 4
            else -> 2
        }
        val sampleRate = inputFormat.sampleRate.takeIf { it > 0 } ?: 48000
        bytesPerFrame = channels * bytesPerSample
        bytesPerSecond = bytesPerFrame.toLong() * sampleRate
        delegate.configure(inputFormat, specifiedBufferSize, outputChannels)
    }

    override fun handleBuffer(buffer: ByteBuffer, presentationTimeUs: Long, encodedAccessUnitCount: Int): Boolean {
        if (bytesPerFrame <= 0 || bytesPerSecond <= 0L) {
            return delegate.handleBuffer(buffer, presentationTimeUs, encodedAccessUnitCount)
        }
        silence?.let { pending ->
            if (!delegate.handleBuffer(pending, silencePtsUs, 0)) return false
            silence = null
        }
        if (currentPtsUs != presentationTimeUs) {
            currentPtsUs = presentationTimeUs
            currentStartBytes = buffer.remaining()
            var delegatePtsUs = presentationTimeUs
            if (currentStartBytes > 0 && expectedPtsUs != C.TIME_UNSET) {
                val driftUs = presentationTimeUs - expectedPtsUs
                if (driftUs in MIN_GAP_US..MAX_GAP_US) {
                    val gapBytes = alignedGapBytes(driftUs, bytesPerSecond, bytesPerFrame)
                    if (gapBytes >= bytesPerFrame) {
                        val zeros = ByteBuffer.allocateDirect(gapBytes).order(ByteOrder.LITTLE_ENDIAN)
                        val gapDurationUs = gapBytes * 1_000_000L / bytesPerSecond
                        val silencePts = expectedPtsUs
                        delegatePtsUs = silencePts + gapDurationUs
                        AudioGapLog.logger("fill audio gap pts=$presentationTimeUs expected=$expectedPtsUs gapMs=${driftUs / 1000} bytes=$gapBytes")
                        if (!delegate.handleBuffer(zeros, silencePts, 0)) {
                            silence = zeros
                            silencePtsUs = silencePts
                            pendingPtsUs = delegatePtsUs
                            return false
                        }
                    }
                }
            }
            pendingPtsUs = delegatePtsUs
        }
        val consumed = delegate.handleBuffer(buffer, pendingPtsUs, encodedAccessUnitCount)
        if (consumed) {
            expectedPtsUs = pendingPtsUs + currentStartBytes * 1_000_000L / bytesPerSecond
            currentPtsUs = C.TIME_UNSET
        }
        return consumed
    }

    override fun handleDiscontinuity() {
        resetTracking()
        delegate.handleDiscontinuity()
    }

    override fun flush() {
        resetTracking()
        delegate.flush()
    }

    override fun reset() {
        resetTracking()
        delegate.reset()
    }

    override fun release() {
        resetTracking()
        delegate.release()
    }

    private fun resetTracking() {
        expectedPtsUs = C.TIME_UNSET
        currentPtsUs = C.TIME_UNSET
        currentStartBytes = 0
        pendingPtsUs = C.TIME_UNSET
        silence = null
        silencePtsUs = 0L
    }

    private companion object {
        const val MIN_GAP_US = 10_000L
        const val MAX_GAP_US = 350_000L
    }
}

internal object AudioGapLog {
    var logger: (String) -> Unit = { message -> Log.i(LogTags.AUDIO_GAP, message) }
}

internal fun alignedGapBytes(driftUs: Long, bytesPerSecond: Long, bytesPerFrame: Int): Int {
    if (driftUs <= 0L || bytesPerSecond <= 0L || bytesPerFrame <= 0) return 0
    val raw = (driftUs * bytesPerSecond) / 1_000_000L
    return (((raw + bytesPerFrame / 2) / bytesPerFrame) * bytesPerFrame).toInt()
}
