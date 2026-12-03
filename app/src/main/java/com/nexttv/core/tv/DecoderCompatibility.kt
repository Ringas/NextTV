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
 fun softwareSupports(context:Context,format:Format):Boolean {
  if(format.drmInitData!=null||format.cryptoType!=androidx.media3.common.C.CRYPTO_TYPE_NONE)return false
  val mime=format.sampleMimeType?:return false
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
