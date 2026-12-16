// SPDX-License-Identifier: GPL-3.0-only
package com.nexttv

import android.content.Context
import android.os.Handler
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.audio.AudioRendererEventListener
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.video.VideoRendererEventListener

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

    override fun buildAudioSink(context:Context,enableFloatOutput:Boolean,enableAudioTrackPlaybackParams:Boolean):AudioSink? =
        if(!forcePcm)super.buildAudioSink(context,enableFloatOutput,enableAudioTrackPlaybackParams)
        else androidx.media3.exoplayer.audio.DefaultAudioSink.Builder(context)
            .setAudioCapabilities(androidx.media3.exoplayer.audio.AudioCapabilities.DEFAULT_AUDIO_CAPABILITIES)
            .setEnableFloatOutput(false).setEnableAudioTrackPlaybackParams(enableAudioTrackPlaybackParams).build()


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
