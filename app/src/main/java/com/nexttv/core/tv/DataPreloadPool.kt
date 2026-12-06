// SPDX-License-Identifier: GPL-3.0-only
@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
package com.nexttv.core.tv

import android.content.Context
import android.os.HandlerThread
import android.os.SystemClock
import androidx.media3.common.MediaItem
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.preload.*
import kotlinx.coroutines.CompletableDeferred

/**
 * Number of preloaded streams currently holding a network connection.
 * RouteHealthProbe uses it to leave room for preloading instead of competing
 * with it; the counter is process-wide because only one playback pool is live.
 */
internal object PreloadActivity {
 private val active=java.util.concurrent.atomic.AtomicInteger()
 fun added(){active.incrementAndGet()}
 fun removed(){decrement(1)}
 fun cleared(count:Int){decrement(count)}
 private fun decrement(count:Int){
  while(true){
   val current=active.get()
   val next=(current-count).coerceAtLeast(0)
   if(active.compareAndSet(current,next))return
  }
 }
 val count:Int get()=active.get()
}

/** Two data loaders share the main playback looper/allocator. They do not create video decoders. */
internal class DataPreloadPool(private val context:Context) {
 // Playback buffer shape lives here too, so the diagnostics dialog reports the
 // same numbers the load control actually runs with.
 internal companion object {
  const val KIND_SOURCE=0
  const val KIND_DEEP=1
  const val KIND_SHALLOW=2
  const val PLAYBACK_MIN_BUFFER_MS=3_000L
  const val PLAYBACK_MAX_BUFFER_MS=20_000L
  const val PLAYBACK_FOR_PLAYBACK_MS=500L
  // 40 Mbps 的 4K 直播一旦掉到重缓冲，只攒 1 s 就续播会立刻再次断流（实测同一
  // 频道 2 次重缓冲共 2.2 s）。续播门槛提到 2.5 s，宁可多等一次也不反复闪断。
  const val PLAYBACK_AFTER_REBUFFER_MS=2_500L
  /** 4K 20 s 缓冲按 40 Mbps 算要 100 MB，电视端进程扛不住，用字节预算封顶。 */
  const val PLAYBACK_TARGET_BYTES=48*1024*1024
  /**
   * UHD 起播多等一点缓冲再出画：40 Mbps 的 4K 首帧本来就 2~6 s，500 ms 就开播
   * 会让渲染器一起播就撞上下一次缓冲不足。续播门槛也抬高，避免掉一次再断一次。
   */
  const val PLAYBACK_UHD_MIN_BUFFER_MS=5_000L
  const val PLAYBACK_UHD_FOR_PLAYBACK_MS=1_000L
  const val PLAYBACK_UHD_AFTER_REBUFFER_MS=3_000L
 }

 private val thread=HandlerThread("NextTV-media").apply{start()}
 val looper get()=thread.looper
 private val activityManager=context.getSystemService(Context.ACTIVITY_SERVICE) as android.app.ActivityManager
 private val lowRam=activityManager.isLowRamDevice
 private val memoryClass=activityManager.memoryClass
 // Keep the playback budget conservative: preload already has its own small
 // ceiling, and an explicit 192/256 MB byte budget can make a 32-bit TV
 // process hit its address-space limit before the first frame.
 val playbackLoadControl=DefaultLoadControl.Builder()
  // minBufferMs must be >= bufferForPlaybackAfterRebufferMs. The old 800 ms
  // value with a 1 s rebuffer made Media3 throw before the first frame.
  .setBufferDurationsMs(
   DataPreloadPool.PLAYBACK_MIN_BUFFER_MS.toInt(),
   DataPreloadPool.PLAYBACK_MAX_BUFFER_MS.toInt(),
   DataPreloadPool.PLAYBACK_FOR_PLAYBACK_MS.toInt(),
   DataPreloadPool.PLAYBACK_AFTER_REBUFFER_MS.toInt(),
  )
  .setTargetBufferBytes(DataPreloadPool.PLAYBACK_TARGET_BYTES)
  .build()
 /**
  * 4K 专用：更厚的启动/续播缓冲。字节预算在 32 位低内存电视上仍压到 48 MB，
  * 其余给 64 MB；播放器实例按目标分辨率在两者间选择（见 PlaybackSession.makePlayer）。
  */
 val playbackUhdLoadControl=DefaultLoadControl.Builder()
  .setBufferDurationsMs(
   DataPreloadPool.PLAYBACK_UHD_MIN_BUFFER_MS.toInt(),
   DataPreloadPool.PLAYBACK_MAX_BUFFER_MS.toInt(),
   DataPreloadPool.PLAYBACK_UHD_FOR_PLAYBACK_MS.toInt(),
   DataPreloadPool.PLAYBACK_UHD_AFTER_REBUFFER_MS.toInt(),
  )
  .setTargetBufferBytes(if(lowRam||memoryClass<192) 48*1024*1024 else 64*1024*1024)
  .build()
 // 180 ms is enough for live TS/HLS to start; a 5 s preload ceiling keeps
 // neighbor channels from holding a 4K-sized byte budget.
 val loadControl=DefaultLoadControl.Builder()
  .setBufferDurationsMs(300,5000,120,300)
  .setTargetBufferBytes(32*1024*1024)
  .build()
 private val bufferMillis=PreloadPolicy.bufferMillis(memoryClass,lowRam)
 private val builders=mutableMapOf<Int,DefaultPreloadManager>()
 internal data class Entry(
  val channelId:String,
  val manager:DefaultPreloadManager,
  val item:MediaItem,
  val source:MediaSource,
  val routeIndex:Int,
  val deep:Boolean,
  val createdAt:Long=SystemClock.elapsedRealtime(),
  var ready:Boolean=false,
  var failed:Boolean=false,
 ){
  val result=CompletableDeferred<PreloadException?>()
 }
 private val entries=linkedMapOf<String,Entry>()
 private var borrowed:Entry?=null
 private fun manager(slot:Int)=builders.getOrPut(slot){
  val control=TargetPreloadStatusControl<Int,DefaultPreloadManager.PreloadStatus>{kind->
   if(kind==KIND_DEEP&&bufferMillis>0L)DefaultPreloadManager.PreloadStatus.specifiedRangeLoaded(bufferMillis)
   else DefaultPreloadManager.PreloadStatus.PRELOAD_STATUS_SOURCE_PREPARED
  }
  DefaultPreloadManager.Builder(context,control).setPreloadLooper(looper).setLoadControl(loadControl)
   .setRenderersFactory(DecoderCompatibility.renderers(context)).build().also{m->
    m.addListener(object:PreloadManagerListener {
     override fun onCompleted(mediaItem:MediaItem){entries.values.firstOrNull{it.item==mediaItem}?.let{it.ready=true;it.result.complete(null)}}
     override fun onError(error:PreloadException){entries.values.firstOrNull{it.item==error.mediaItem}?.let{it.failed=true;it.result.complete(error)}}
    })
   }
 }
 fun add(channelId:String,slot:Int,source:MediaSource,routeIndex:Int,deep:Boolean):Entry?{
  if(channelId in entries)return null
  val m=manager(slot)
  val hls=source.mediaItem.localConfiguration?.mimeType==com.nexttv.HLS_MIME
  m.add(source,when{!deep->KIND_SHALLOW;hls->KIND_DEEP;else->KIND_SOURCE})
  val wrapped=m.getMediaSource(source.mediaItem)?:error("预热源创建失败")
  val entry=Entry(channelId,m,source.mediaItem,wrapped,routeIndex,deep)
  entries[channelId]=entry
  PreloadActivity.added()
  m.invalidate()
  return entry
 }
 fun existing(channelId:String):Entry?=entries[channelId]
 fun routeIndex(channelId:String):Int?=entries[channelId]?.takeUnless{it.failed}?.routeIndex
 fun take(channelId:String,index:Int):Entry?=entries[channelId]?.takeIf{it.routeIndex==index&&!it.failed}?.also{
  entries.remove(channelId)
  PreloadActivity.removed()
 }
 fun remove(channelId:String):Entry?{
  val entry=entries.remove(channelId) ?: return null
  PreloadActivity.removed()
  entry.manager.remove(entry.item)
  return entry
 }
 fun discard(entry:Entry){
  if(entries[entry.channelId]!==entry)return
  remove(entry.channelId)
 }
 fun retain(keepIds:Set<String>){
  entries.keys.toList().filterNot{it in keepIds}.forEach{remove(it)}
 }
 fun pruneStale(now:Long,deepTtl:Long,shallowTtl:Long){
  entries.values.toList().forEach{entry->
   val ttl=if(entry.deep)deepTtl else shallowTtl
   if(now-entry.createdAt>=ttl)discard(entry)
  }
 }
 fun adopt(entry:Entry){borrowed=entry}
 fun releaseBorrowed(){borrowed?.let{it.manager.remove(it.item)};borrowed=null}
 fun clear(){val count=entries.size;entries.values.toList().forEach{it.manager.remove(it.item)};entries.clear();PreloadActivity.cleared(count)}
 fun readyIds()=entries.values.filter{it.ready}.map{it.channelId}
 /** 这个频道是否已预热就绪（跳台优先挑它，命中即复用同一条额度、起播 ~0.4 s）。 */
 fun isReady(channelId:String):Boolean{val entry=entries[channelId]?:return false;return entry.ready&&!entry.failed}
 fun deepCount()=entries.values.count{it.deep}
 fun shallowCount()=entries.values.count{!it.deep}
 fun size()=entries.size
 fun release(){clear();releaseBorrowed();builders.values.forEach{it.release()};builders.clear();thread.quitSafely()}
}
