// SPDX-License-Identifier: GPL-3.0-only
@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
package com.nexttv.core.tv

import android.content.Context
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.Tracks
import com.nexttv.core.tv.PlaybackSession.AudioChoice
import com.nexttv.core.tv.PlaybackSession.DecoderChoice

/**
 * Label for the manual software entry. Kept pure so the emulator wording can be
 * pinned by a unit test: on a real device 4K software must keep warning about
 * stutter, and no device may ever read "emulator" there.
 */
internal fun softwareChoiceDetail(onEmulator:Boolean,formatKnown:Boolean,hasSoftware:Boolean,claimsFormat:Boolean,comfortable:Boolean,emulatorTenBit:Boolean=false):String=when{
 !formatKnown->"视频加载后可选"
 !hasSoftware->"当前视频不可用"
 emulatorTenBit->"模拟器不支持 10-bit，可能解码失败"
 onEmulator->"模拟器软解：8-bit 4K 可播放，帧率偏低"
 !claimsFormat->"系统支持软解，当前规格可能无法播放"
 comfortable->"硬解异常时可尝试"
 else->"可能严重卡顿"
}

internal fun videoDecoderChoices(context:Context,format:Format?,memoryClass:Int,onEmulator:Boolean=LaunchPolicy.isEmulator()):List<DecoderChoice>{
  val clear=format!=null&&format.drmInitData==null&&format.cryptoType==C.CRYPTO_TYPE_NONE
  val mime=format?.sampleMimeType
  // Full mime list (no format filter): 4K HLG/10bit often makes isFormatSupported
  // false for Google software codecs even when the decoder is installed.
  val mimeCodecs=if(clear&&mime!=null)runCatching{androidx.media3.exoplayer.mediacodec.MediaCodecUtil.getDecoderInfos(mime,false,false)}.getOrDefault(emptyList())else emptyList()
  val formatSupported=if(format!=null)mimeCodecs.filter{runCatching{it.isFormatSupported(context,format)}.getOrDefault(false)}else emptyList()
  val hardware=formatSupported.any{!softwareCodec(it)}
  // Manual software: any software codec for this mime counts — including UHD.
  // Auto recovery still uses softwareVideoBudget + isFormatSupported and never
  // UHD on a real device.
  val hasSoftware=clear&&mimeCodecs.any{softwareCodec(it)}
  val softwareClaimsFormat=format!=null&&(formatSupported.any{softwareCodec(it)}||(onEmulator&&emulatorSoftwareEligible(mime,format.codecs,format.width,format.height)))
  val emulatorTenBit=onEmulator&&format!=null&&mime==VIDEO_HEVC&&hevcProfileIdc(format.codecs)==2
  val cores=Runtime.getRuntime().availableProcessors()
  val comfortable=format!=null&&softwareVideoComfortable(mime,format.width,format.height,format.frameRate,memoryClass,cores,false)
  val softwareDetail=softwareChoiceDetail(onEmulator,format!=null,hasSoftware,softwareClaimsFormat,comfortable,emulatorTenBit)
  return listOf(
   DecoderChoice("hardware","硬件解码",if(hardware)"使用硬件解码，降低处理器占用"else if(format==null)"视频加载后可选"else "当前视频不可用",hardware),
   DecoderChoice("software","软件解码",softwareDetail,hasSoftware&&!emulatorTenBit)
  )
 }

internal fun playerAudioChoices(tracks:Tracks):List<AudioChoice> {
 val choices=buildList {
  tracks.groups.forEachIndexed{groupIndex,g->if(g.type==C.TRACK_TYPE_AUDIO)for(i in 0 until g.length){
   val f=g.getTrackFormat(i)
   val language=f.language?.takeIf{it.isNotBlank()&&it!="und"}?.let{java.util.Locale.forLanguageTag(it).getDisplayLanguage(java.util.Locale.SIMPLIFIED_CHINESE)}
   val label=com.nexttv.format.audioCodecLabel(f.sampleMimeType)?:"音轨 ${size+1}"
   val role=when{(f.roleFlags and C.ROLE_FLAG_DESCRIBES_VIDEO)!=0->"无障碍解说";(f.roleFlags and C.ROLE_FLAG_COMMENTARY)!=0->"解说";else->null}
   val detail=listOfNotNull(language?.takeIf{it.isNotBlank()&&it!=f.language},f.channelCount.takeIf{it>0}?.let{com.nexttv.format.audioChannelLabel(it)},role,if(!g.isTrackSupported(i))"当前设备不支持"else null).joinToString(" · ")
   add(AudioChoice("$groupIndex:$i",label,detail,g.isTrackSelected(i),g.isTrackSupported(i),g,i))
  }}
 }
 val counts=choices.groupingBy{it.label}.eachCount()
 val seen=mutableMapOf<String,Int>()
 return choices.map{choice->if((counts[choice.label]?:0)>1){val n=(seen[choice.label]?:0)+1;seen[choice.label]=n;choice.copy(label="${choice.label} $n")}else choice}
 }
