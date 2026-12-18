// SPDX-License-Identifier: GPL-3.0-only
// Next TV — Compose for TV implementation.
// AudioCapabilities / MediaCodecUtil 属于 media3 的 UnstableApi，此文件统一 opt-in。
@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.nexttv.core.tv

import android.content.Context
import androidx.media3.common.C
import androidx.media3.common.MimeTypes
import androidx.media3.exoplayer.audio.AudioCapabilities
import androidx.media3.exoplayer.mediacodec.MediaCodecUtil

/**
 * What this device can actually do with a surround audio track.
 *
 * Two separate questions decide whether an AC3/EAC3/AC4 stream is audible:
 * can the HDMI path take the bitstream untouched (passthrough), and is there a
 * local decoder that can turn it into PCM. A TV box that answers "no" to both
 * will either fail the track or go silent until the user finds the PCM switch
 * by hand — which is exactly the manual step this policy removes.
 */
internal object AudioOutputPolicy {
    private val surroundMimes = setOf(
        MimeTypes.AUDIO_AC3,
        MimeTypes.AUDIO_E_AC3,
        MimeTypes.AUDIO_E_AC3_JOC,
        MimeTypes.AUDIO_AC4,
        MimeTypes.AUDIO_DTS,
        MimeTypes.AUDIO_DTS_HD,
        MimeTypes.AUDIO_DTS_EXPRESS,
        MimeTypes.AUDIO_TRUEHD,
    )

    fun isSurround(mime: String?): Boolean = mime != null && mime in surroundMimes

    /** The HDMI/optical path accepts the compressed bitstream as-is. */
    fun passesThrough(context: Context): Boolean = runCatching {
        val capabilities = AudioCapabilities.getCapabilities(context)
        capabilities.supportsEncoding(C.ENCODING_AC3) ||
            capabilities.supportsEncoding(C.ENCODING_E_AC3) ||
            capabilities.supportsEncoding(C.ENCODING_E_AC3_JOC)
    }.getOrDefault(false)

    /** A local decoder exists that can produce PCM out of the compressed track. */
    fun canDecodeSurround(): Boolean = runCatching {
        listOf(MimeTypes.AUDIO_AC3, MimeTypes.AUDIO_E_AC3).any { mime ->
            MediaCodecUtil.getDecoderInfos(mime, false, false).isNotEmpty()
        }
    }.getOrDefault(false)

    /**
     * Decode locally instead of asking the TV to do it: only when the bitstream
     * cannot be passed through but a decoder can turn it into stereo PCM.
     */
    fun shouldForcePcm(context: Context): Boolean = !passesThrough(context) && canDecodeSurround()

    /** True when neither passthrough nor a decoder can carry this track. */
    fun surroundUnplayable(context: Context, mime: String?): Boolean =
        isSurround(mime) && !passesThrough(context) && !canDecodeSurround()
}