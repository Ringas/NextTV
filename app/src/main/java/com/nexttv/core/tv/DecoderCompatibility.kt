// SPDX-License-Identifier: GPL-3.0-only
@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
package com.nexttv.core.tv

import android.content.Context
import androidx.media3.common.Format
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.mediacodec.MediaCodecUtil
import com.nexttv.NextTvRenderersFactory

internal data class DecoderPreferences(val videoSoftwareMime:String?=null,val audioSoftwareMime:String?=null,val preferMp2Software:Boolean=false,val forcePcm:Boolean=false,val discouragedVideoNames:Set<String> = emptySet(),val videoHardwareOnly:Boolean=false){
 val defaultSelection get()=videoSoftwareMime==null&&audioSoftwareMime==null&&!preferMp2Software&&!forcePcm&&!videoHardwareOnly
}
/** Mime string of HEVC; media3's MimeTypes has no constant for it in this version. */
internal const val VIDEO_HEVC="video/hevc"

/** Some platform aliases report neither flag; known system software names are still software. */
internal fun knownSoftwareDecoder(name:String,declaredSoftware:Boolean)=declaredSoftware||name.startsWith("OMX.google.",true)||name.startsWith("c2.android.",true)
internal fun softwareCodec(info:androidx.media3.exoplayer.mediacodec.MediaCodecInfo)=knownSoftwareDecoder(info.name,info.softwareOnly)

/**
 * Auto software-video retry budget only. Stays tight on purpose: never unlocks
 * UHD, and only allows SD/HD when the device is likely to finish frames in time.
 * Manual software selection does **not** use this gate.
 */
internal fun softwareVideoBudget(mime:String?,width:Int,height:Int,fps:Float,heapMb:Int,cores:Int,encrypted:Boolean):Boolean {
 if(encrypted||width<=0||height<=0||width.toLong()*height>1920L*1080||height>1080||heapMb<192)return false
 val rate=if(fps>0)fps else 30f
 return when(mime){
  "video/avc","video/mpeg2","video/mp4v-es"->cores>=2&&rate<=60f
  "video/hevc","video/x-vnd.on2.vp9"->cores>=4&&rate<=30f
  "video/av01"->cores>=8&&heapMb>=256&&rate<=30f
  else->false
 }
}

/**
 * UHD may only reach software when the viewer forced it, or on an emulator.
 * The emulator has no hardware decoder at all, so refusing software there means
 * refusing 4K outright. Real devices stay hardware-only: this predicate is the
 * single place that decides, never [softwareVideoBudget], whose 1080p ceiling
 * must stay absolute.
 */
internal fun uhdSoftwareAllowed(preferences:DecoderPreferences,onEmulator:Boolean):Boolean =
 preferences.videoSoftwareMime!=null||onEmulator

/**
 * Looser comfort check used only for manual software **copy**.
 * Option stays enabled whenever a software codec exists; this only softens or
 * hardens the subtitle (normal hint vs “可能严重卡顿”).
 */
internal fun softwareVideoComfortable(mime:String?,width:Int,height:Int,fps:Float,heapMb:Int,cores:Int,encrypted:Boolean):Boolean {
 if(softwareVideoBudget(mime,width,height,fps,heapMb,cores,encrypted))return true
 if(encrypted||width<=0||height<=0||heapMb<512||cores<6)return false
 if(width.toLong()*height>3840L*2160L||height>2160)return false
 val rate=if(fps>0)fps else 30f
 return when(mime){
  "video/avc","video/mpeg2","video/mp4v-es"->rate<=60f
  "video/hevc","video/x-vnd.on2.vp9"->rate<=30f
  "video/av01"->cores>=8&&rate<=30f
  else->false
 }
}

/**
 * HEVC profile idc from an RFC 6381 codec string (`hvc1.2.4.H153.B0` -> 2).
 * Null when the string is absent or is not an HEVC form at all.
 */
internal fun hevcProfileIdc(codecs:String?):Int? {
 val text=codecs?.trim().orEmpty()
 if(text.isEmpty())return null
 val parts=text.split('.')
 if(parts.size<2)return null
 val prefix=parts[0].lowercase()
 if(prefix!="hvc1"&&prefix!="hev1")return null
 return parts[1].trim().takeWhile{it.isDigit()}.toIntOrNull()
}

/**
 * Emulator-only escape from the codec **declaration** table.
 *
 * The x86 system images ship a libhevc build that declares HEVC Main only up to
 * MainTierLevel51 and no Main10 at all, while real IPTV UHD arrives as
 * hvc1.2.4.H153.B0 (Main10, Level 5.3). The declared level is a lie in practice:
 * with the declaration bypassed, `c2.android.hevc.decoder` decodes 3840x2160
 * 50fps **8-bit** Main and renders frames normally. Two limits are real and stay:
 *  - 10-bit HEVC (profile idc 2) fails at configure on these images (codec 0xe/14),
 *  - past 4K the decoder has no pixel budget at all.
 * Real devices never reach this predicate: their hardware decoders honour levels.
 */
internal fun emulatorSoftwareEligible(mime:String?,codecs:String?,width:Int,height:Int):Boolean {
 if(mime==null||!mime.startsWith("video/"))return false
 if(width<=0||height<=0||width>4096||height>2304)return false
 if(mime==VIDEO_HEVC&&hevcProfileIdc(codecs)==2)return false
 return true
}

/**
 * 4K H.264 must never reach the vendor AVC decoder on MT5879.
 *
 * `OMX.MS.AVC.Decoder` declares `size max="4096x2304"` in media_codecs.xml, so
 * media3 accepts the format and configures it; `MediaCodec.configure()` then
 * throws `IllegalArgumentException` (native_configure). The real damage comes
 * after: the OMX component is left wedged and **every later H.264 tune in the
 * same process dies with DECODER_INIT_FAILED** — measured on the TCL box, one
 * 4K AVC 江苏卫视 tune killed six consecutive 720p/1080p channels until the app
 * was force-stopped. The stream is unplayable either way, so refusing it up
 * front costs nothing and keeps the AVC component healthy for the next tune.
 *
 * HEVC 4K stays allowed: `OMX.MS.HEVC.Decoder` really does decode it (measured
 * 3840x2160 HLG first frame in 2.1s). `debug.nexttv.avc4k=1` re-enables the
 * legacy behaviour for A/B on a box whose AVC decoder genuinely handles UHD.
 */
internal fun uhdAvcRefused(mime:String?,width:Int,height:Int):Boolean =
 mime=="video/avc"&&(height>=2160||width>=3840)

internal object DecoderCompatibility {
 fun renderers(context:Context,preferences:DecoderPreferences=DecoderPreferences(),videoPrewarm:Boolean=false,onEmulator:Boolean=LaunchPolicy.isEmulator(),preferredName:(String)->String?={null}):DefaultRenderersFactory =
  // allowUhdSoftware only when the user explicitly forced software for this mime,
  // or when there is no hardware decoder to prefer in the first place.
  NextTvRenderersFactory(context,preferences.preferMp2Software,preferences.forcePcm,allowUhdSoftware=uhdSoftwareAllowed(preferences,onEmulator)).setEnableDecoderFallback(true)
   .also{factory->if(videoPrewarm)factory.experimentalSetEnableMediaCodecVideoRendererPrewarming(true)}
   .setMediaCodecSelector{mime,secure,tunnel->
    val codecs=MediaCodecUtil.getDecoderInfos(mime,secure,tunnel)
    val preferred=preferredName(mime)
    if(mime.startsWith("video/")&&preferences.videoHardwareOnly)codecs.filter{!softwareCodec(it)}
    else if(mime.startsWith("video/")&&preferences.videoSoftwareMime!=null){if(!secure&&!tunnel&&mime==preferences.videoSoftwareMime)codecs.filter{softwareCodec(it)}else emptyList()}

    else if(!secure&&!tunnel&&mime==preferences.audioSoftwareMime)codecs.filter{softwareCodec(it)}
    // Emulator: the goldfish host decoder is either broken (Error 0x80000000 on
    // API 33) or never produces a frame (API 35), while the AOSP software HEVC
    // decoder does render 8-bit 4K once the declaration gate is lifted. Put the
    // software decoder first instead of last, so a 4K tune no longer dies on a
    // decoder that cannot output anything at all. HEVC only: H.264 has no such
    // problem there, and the blast radius of this branch stays as small as possible.
    else if(mime==VIDEO_HEVC&&onEmulator)codecs.sortedWith(
     compareBy<androidx.media3.exoplayer.mediacodec.MediaCodecInfo>(
      { if(softwareCodec(it))0 else 1 },
      { if(it.name==preferred)0 else 1 },
      { if(it.name in preferences.discouragedVideoNames)1 else 0 },
     ),
    )
    // Keep the OEM codec order. The old sort promoted codecs by an unreliable
    // hardware flag and demoted a vendor decoder after one failure; on TV boxes
    // that is how a working 4K decoder gets replaced by a software/less capable
    // one. Prefer the last known-good codec, then put discouraged codecs last,
    // but never let the score-based ordering reinvent the vendor list.
    else codecs.sortedWith(
     compareBy<androidx.media3.exoplayer.mediacodec.MediaCodecInfo>(
      { if(it.name==preferred)0 else 1 },
      { if(it.name in preferences.discouragedVideoNames)1 else 0 },
      { if(softwareCodec(it))1 else 0 },
     ),
    )
   }
 fun softwareSupports(context:Context,format:Format,allowEmulatorRelaxation:Boolean=false):Boolean {
  if(format.drmInitData!=null||format.cryptoType!=androidx.media3.common.C.CRYPTO_TYPE_NONE)return false
  val mime=format.sampleMimeType?:return false
  // Emulator first: it must not depend on isFormatSupported, whose level table
  // rejects every real UHD stream before the decoder ever sees a packet.
  if(allowEmulatorRelaxation)return emulatorSoftwareEligible(mime,format.codecs,format.width,format.height)&&
   runCatching{MediaCodecUtil.getDecoderInfos(mime,false,false).any{softwareCodec(it)}}.getOrDefault(false)
  return runCatching{MediaCodecUtil.getDecoderInfos(mime,false,false).any{softwareCodec(it)&&it.isFormatSupported(context,format)}}.getOrDefault(false)
 }
}

/** Missing tracks are valid; advertised tracks with no supported or selected alternative need recovery. */
internal fun unsupportedTrackFormat(tracks:androidx.media3.common.Tracks,type:Int):Format? {
 var first:Format?=null
 for(group in tracks.groups)if(group.type==type){
  for(i in 0 until group.length){if(group.isTrackSelected(i)||group.isTrackSupported(i))return null;if(first==null)first=group.getTrackFormat(i)}
 }
 return first
}

internal fun unsupportedAudioFormat(tracks:androidx.media3.common.Tracks):Format?=unsupportedTrackFormat(tracks,androidx.media3.common.C.TRACK_TYPE_AUDIO)
