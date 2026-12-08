// SPDX-License-Identifier: GPL-3.0-only
@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
package com.nexttv.core.tv
import androidx.core.graphics.createBitmap
import androidx.core.graphics.get
import android.graphics.Bitmap
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.PixelCopy
import android.view.SurfaceView
import android.view.TextureView
import androidx.compose.runtime.*
import android.view.View
import android.view.ViewGroup

/** A fully black HDR/PixelCopy result is not a usable retained frame. */
private const val MIN_BLACK_FRAME_VARIATION=6

/**
 * 很多 IPTV 源的清单里没有 VIDEO-RANGE / 色彩传输特性，Media3 拿不到 colorInfo，
 * 但解码器实际吐的是 10bit BT.2020。这种情况下只能“先照 8bit 拷，黑了再按 HLG 拷”。
 */
internal val TRANSFER_HLG=androidx.media3.common.C.COLOR_TRANSFER_HLG
internal val TRANSFER_PQ=androidx.media3.common.C.COLOR_TRANSFER_ST2084
private fun hasVisibleFrame(frame:Bitmap):Boolean{
 var low=255;var high=0
 for(y in 1..7)for(x in 1..11){
  val pixel=frame[frame.width*x/12,frame.height*y/8]
  val value=(android.graphics.Color.red(pixel)+android.graphics.Color.green(pixel)+android.graphics.Color.blue(pixel))/3
  low=minOf(low,value);high=maxOf(high,value)
 }
 return high-low>=MIN_BLACK_FRAME_VARIATION
}

/** Captures the actual video surface, independently of PlayerView's reset shutter. */
internal class RetainedVideoFrame {
 var surfaceRoot:View?=null
 var bitmap by mutableStateOf<Bitmap?>(null);private set
 var captureVersion by mutableIntStateOf(0);private set
 var lastCaptureMs=0L;private set
 var lastResult="none";private set
 var lastSourceWidth=0;private set
 var lastSourceHeight=0;private set
 var lastDestWidth=0;private set
 var lastDestHeight=0;private set
 /** True when [bitmap] came from an HDR capture and therefore needs a longer cover. */
 var hdrFrame by mutableStateOf(false);private set
 /** 这张位图是为哪一次换台（tuneSerial）抓的。-1 = 没有多可用的位图。
  *  必须按它校验：位图抓成功一次后会一直留到 clear()，中间某跳没抓
  *  （onScreenPicture=false 时不抓）就会把好几台之前的画面盖到屏上。 */
 var captureGen=-1;private set
 /** 只有抓自**本次换台**的位图才允许当兜底。 */
 fun usableFor(gen:Int):Boolean=bitmap!=null&&captureGen==gen
 private var generation=0
 private var ticket=0
 private var inFlight=0
 private var latestNeed:(()->Boolean)?=null
 fun clear(){generation++;bitmap=null;latestNeed=null;hdrFrame=false;captureGen=-1}

 /**
  * Copying an HDR (HLG / HDR10) surface into a sRGB ARGB_8888 target makes the
  * driver return pure black: the plane is BT.2020/10bit and the format converter
  * refuses to tone-map. That is why 4K 10bit tunes had no retained frame at all
  * while 4K 8bit worked. Capture into a matching BT.2020 RGBA_F16 target first,
  * then tone-map down to 8bit for the on-screen cover.
  */
 private fun namedColorSpace(name:String):android.graphics.ColorSpace?=
  runCatching{android.graphics.ColorSpace.get(android.graphics.ColorSpace.Named.valueOf(name))}.getOrNull()

 private fun hdrCaptureTarget(width:Int,height:Int,transfer:Int):Bitmap?{
  if(Build.VERSION.SDK_INT<26)return null
  // 只能用名字反射：Named.BT2020_HLG / BT2020_PQ 是 API 29 才加的枚举字段，
  // 直接引用在 Android 9 上会抛 NoSuchFieldError（R8 还会把它提到 try 外，进程直接崩）。
  // 目标位图的色彩空间越接近源越不容易被硬件转换器拒绝，逐级降级：
  // 对应 HDR 传输特性 → BT2020 → 线性扩展 sRGB（三者都足以承接 10bit 平面）。
  val order=if(transfer==TRANSFER_PQ)listOf("BT2020_PQ","BT2020_HLG","BT2020","EXTENDED_SRGB")
   else listOf("BT2020_HLG","BT2020_PQ","BT2020","EXTENDED_SRGB")
  for(name in order){
   val space=namedColorSpace(name)?:continue
   val result=runCatching{Bitmap.createBitmap(width,height,Bitmap.Config.RGBA_F16,false,space)}
   result.onSuccess{return it}
   android.util.Log.w("NextTVFrame","f16 $name failed ${result.exceptionOrNull()}")
  }
  return null
 }

 /** GPU tone-map of the captured HDR plane onto an 8bit cover bitmap. */
 private fun toneMapToSdr(source:Bitmap):Bitmap?{
  val output=runCatching{Bitmap.createBitmap(source.width,source.height,Bitmap.Config.ARGB_8888)}.getOrNull()?:return null
  val canvas=runCatching{android.graphics.Canvas(output)}.getOrNull()?:return null
  val paint=android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG)
  runCatching{canvas.drawBitmap(source,0f,0f,paint)}.onFailure{return null}
  return output
 }

 fun capture(replace:Boolean=false,hdrTransfer:Int=0,hdrFallback:Int=0,gen:Int=-1,stillNeeded:()->Boolean){
  latestNeed=stillNeeded
  if(inFlight!=0){if(replace)generation++;return}
  if(bitmap!=null&&!replace)return
  val surface=findVideoSurface(surfaceRoot)?:run{lastResult="noSurface";return}
  if(surface.width<=0||surface.height<=0){lastResult="emptySurface";return}
  val started=android.os.SystemClock.elapsedRealtime()
  lastSourceWidth=surface.width;lastSourceHeight=surface.height
  val memory=surface.context.getSystemService(android.content.Context.ACTIVITY_SERVICE)as android.app.ActivityManager
  val edge=if(memory.isLowRamDevice||memory.memoryClass<192)640f else 960f
  val scale=minOf(1f,edge/surface.width,edge/surface.height)
  val width=(surface.width*scale).toInt().coerceAtLeast(1);val height=(surface.height*scale).toInt().coerceAtLeast(1)
  lastDestWidth=width;lastDestHeight=height
  val output=(if(hdrTransfer>0)hdrCaptureTarget(width,height,hdrTransfer)
   else runCatching{createBitmap(width,height,Bitmap.Config.ARGB_8888)}.getOrNull())
   ?:run{lastResult=if(hdrTransfer>0)"hdrTargetFail" else "allocFail";return}
  val hdrTarget=hdrTransfer>0
  val request=++ticket;val requestedGeneration=generation;inFlight=request
  fun finish(success:Boolean){
   if(inFlight!=request)return
   inFlight=0
   lastCaptureMs=android.os.SystemClock.elapsedRealtime()-started
   val display=if(success&&hdrTarget)toneMapToSdr(output)else output
   val usable=success&&display!=null&&hasVisibleFrame(display)
   lastResult=when{!success->"fail";display==null->"toneMapFail";!usable->"black";else->"success"}
   android.util.Log.w("NextTVFrame","copy hdr=$hdrTarget transfer=$hdrTransfer ${lastCaptureMs}ms result=$lastResult ${width}x$height")
   val need=latestNeed
   if(usable&&requestedGeneration==generation&&need?.invoke()==true){bitmap=display;hdrFrame=hdrTarget;captureGen=gen;captureVersion++}
   else if(requestedGeneration!=generation&&need?.invoke()==true)capture(replace=true,hdrTransfer=hdrTransfer,hdrFallback=hdrFallback,gen=gen,stillNeeded=need)
   // 8bit 拷出来是黑的，而上一台确实是 4K：多半是 10bit 表面，改按 HLG 再拷一次。
   else if(!usable&&hdrTransfer==0&&hdrFallback>0&&requestedGeneration==generation&&need?.invoke()==true)
    capture(replace=true,hdrTransfer=hdrFallback,hdrFallback=0,gen=gen,stillNeeded=need)
  }
  if(surface is SurfaceView&&Build.VERSION.SDK_INT>=24){
   runCatching{PixelCopy.request(surface,output,{result->finish(result==PixelCopy.SUCCESS)},Handler(Looper.getMainLooper()))}.onFailure{finish(false)}
  }else if(surface is TextureView){runCatching{surface.getBitmap(output)!=null}.fold({finish(it)},{finish(false)})}
  else finish(false)
 }
 fun diagnostics():org.json.JSONObject {
  val frame=bitmap;var low=255;var high=0
  if(frame!=null)for(y in 1..7)for(x in 1..11){val pixel=frame[frame.width*x/12,frame.height*y/8];val value=(android.graphics.Color.red(pixel)+android.graphics.Color.green(pixel)+android.graphics.Color.blue(pixel))/3;low=minOf(low,value);high=maxOf(high,value)}
  return org.json.JSONObject().put("pendingCopy",inFlight!=0).put("retained",frame!=null).put("hdr",hdrFrame).put("width",frame?.width?:0).put("height",frame?.height?:0).put("variation",if(frame!=null)high-low else 0).put("captureMs",lastCaptureMs).put("captureResult",lastResult).put("sourceW",lastSourceWidth).put("sourceH",lastSourceHeight).put("destW",lastDestWidth).put("destH",lastDestHeight)
 }
 fun dispose(){surfaceRoot=null;clear()}
}

/** Shared with the official Compose video host; no dependency on PlayerView internals. */
internal fun findVideoSurface(root:View?):View? {
 if(root==null||root.visibility!=View.VISIBLE)return null
 if(root is SurfaceView||root is TextureView)return root
 if(root is ViewGroup)for(i in 0 until root.childCount)findVideoSurface(root.getChildAt(i))?.let{return it}
 return null
}
