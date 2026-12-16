package com.nexttv.core.tv

import android.content.Context
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.os.Build

internal object LaunchPolicy {
 internal var televisionOverride:Boolean?=null
 /** Shared emulator fingerprint used by launch routing and playback surface policy. */
 fun isEmulator(hardware:String=Build.HARDWARE,model:String=Build.MODEL,product:String=Build.PRODUCT):Boolean{
  val identity=(hardware+" "+model+" "+product).lowercase()
  if(listOf("ranchu","goldfish","cuttlefish","qemu","emulator","sdk_gphone","sdk_phone","mumu","nox","memu","vbox",
      "leidian","ldplayer","genymotion","andy","waydroid","microvirt").any{it in identity}) return true
  if(model.lowercase().contains("android sdk")) return true
  // x86/x86_64 的 Android 只可能是模拟器或容器（真机、盒子、电视都是 arm）。
  // 雷电这类模拟器 Build.HARDWARE 是 android_x86_64，上面那串标识一个都不命中，
  // 会被误判成真机，于是普通频道被推上 SurfaceView；模拟器的 HWC 合成不可靠，
  // 表现为一直"正在连接"、video=0x0、永远等不到首帧。
  return runCatching { Build.SUPPORTED_ABIS.any { it=="x86"||it=="x86_64" } }.getOrDefault(false)
}
 fun classify(tvMode:Boolean,tvFeature:Boolean,touch:Boolean,hardware:String,model:String,product:String):Boolean{
  return !isEmulator(hardware,model,product)&&(tvMode||tvFeature||!touch)
 }
 fun resetOnReturn(context:Context):Boolean=televisionOverride?:classify(
  context.resources.configuration.uiMode and Configuration.UI_MODE_TYPE_MASK==Configuration.UI_MODE_TYPE_TELEVISION,
  context.packageManager.hasSystemFeature(PackageManager.FEATURE_LEANBACK)||context.packageManager.hasSystemFeature(PackageManager.FEATURE_TELEVISION),
  context.packageManager.hasSystemFeature(PackageManager.FEATURE_TOUCHSCREEN),Build.HARDWARE,Build.MODEL,Build.PRODUCT)
}

/** Resolve the initial destination directly, after the real channel cache is available. */
internal fun initialPlaybackChannel(channels:List<com.nexttv.core.data.Channel>,startLive:Boolean,lastId:String):com.nexttv.core.data.Channel? =
 if(startLive)channels.firstOrNull{it.id==lastId}?:channels.firstOrNull{c->c.playbackRoutes.any{it.originalId==lastId}}?:channels.firstOrNull()else null
