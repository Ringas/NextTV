// SPDX-License-Identifier: GPL-3.0-only
@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
package com.nexttv.core.tv

import com.nexttv.core.log.LogTags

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

/** One data loader shares the main playback looper/allocator. It does not create video decoders. */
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
 }

 private val thread=HandlerThread("NextTV-media").apply{start()}
 val looper get()=thread.looper
 private val activityManager=context.getSystemService(Context.ACTIVITY_SERVICE) as android.app.ActivityManager
 private val lowRam=activityManager.isLowRamDevice
 private val memoryClass=activityManager.memoryClass
 // Keep the playback budget conservative: preload already has its own small
 // ceiling, and an explicit 192/256 MB byte budget can make a 32-bit TV
 // process hit its address-space limit before the first frame.
 // minBufferMs must be >= bufferForPlaybackAfterRebufferMs. The old 800 ms
 // value with a 1 s rebuffer made Media3 throw before the first frame.
 // 四个数都可以用 `settings put global nexttv_playback_*_ms` 热调，钳制在 PerfTuning 里。
 private val playbackMinBufferMs=PerfTuning.int(
  "playback_min_buffer_ms",DataPreloadPool.PLAYBACK_MIN_BUFFER_MS.toInt(),300,60_000)
 private val playbackMaxBufferMs=PerfTuning.int(
  "playback_max_buffer_ms",DataPreloadPool.PLAYBACK_MAX_BUFFER_MS.toInt(),playbackMinBufferMs,120_000)
 val playbackLoadControl=DefaultLoadControl.Builder()
  .setBufferDurationsMs(
   playbackMinBufferMs,
   playbackMaxBufferMs,
   PerfTuning.int("playback_for_playback_ms",DataPreloadPool.PLAYBACK_FOR_PLAYBACK_MS.toInt(),100,playbackMinBufferMs),
   PerfTuning.int("playback_after_rebuffer_ms",DataPreloadPool.PLAYBACK_AFTER_REBUFFER_MS.toInt(),100,playbackMinBufferMs),
  )
  .setTargetBufferBytes(PerfTuning.int(
   "playback_bytes",DataPreloadPool.PLAYBACK_TARGET_BYTES,2*1024*1024,256*1024*1024))
  .build()
 // 180 ms is enough for live TS/HLS to start; a 5 s preload ceiling keeps
 // neighbor channels from holding a 4K-sized byte budget.
 val loadControl=DefaultLoadControl.Builder()
  .setBufferDurationsMs(
   PerfTuning.int("preload_min_buffer_ms",300,100,10_000),
   PerfTuning.int("preload_max_buffer_ms",5_000,1_000,30_000),
   PerfTuning.int("preload_for_playback_ms",120,50,5_000),
   PerfTuning.int("preload_after_rebuffer_ms",300,50,10_000),
  )
  .setTargetBufferBytes(PerfTuning.int("preload_bytes",32*1024*1024,2*1024*1024,128*1024*1024))
  .build()
 // 起播前打一行"这次实际跑什么参数"，调参时不用猜有没有生效。
 init {
  runCatching{android.util.Log.i(LogTags.PERF,
   "playback min=${playbackMinBufferMs} max=${playbackMaxBufferMs} overrides=[${PerfTuning.overrides().joinToString(" ")}]")}
 }
 private val bufferMillis=PreloadPolicy.bufferMillis(memoryClass,lowRam)
 private val lightBufferMillis=PreloadPolicy.lightBufferMillis(memoryClass,lowRam)
 // 单槽：规范明确不做双槽。同一时刻只保留一个 DefaultPreloadManager，
 // 相邻台的预热由 PlaybackPreloader 串行、错开 2 秒执行。
 private var managerRef:DefaultPreloadManager?=null
 private val manager:DefaultPreloadManager get()=managerRef?:buildManager().also{managerRef=it}
 private fun buildManager():DefaultPreloadManager{
  val control=TargetPreloadStatusControl<Int,DefaultPreloadManager.PreloadStatus>{kind->
   when{
    kind==KIND_DEEP&&bufferMillis>0L->DefaultPreloadManager.PreloadStatus.specifiedRangeLoaded(bufferMillis)
    // 第 2 层：清单 + 开头一小段分片，不建完整会话。
    kind==KIND_SHALLOW&&lightBufferMillis>0L->DefaultPreloadManager.PreloadStatus.specifiedRangeLoaded(lightBufferMillis)
    else->DefaultPreloadManager.PreloadStatus.PRELOAD_STATUS_SOURCE_PREPARED
   }
  }
  return DefaultPreloadManager.Builder(context,control).setPreloadLooper(looper).setLoadControl(loadControl)
   .setRenderersFactory(DecoderCompatibility.renderers(context)).build().also{m->
    m.addListener(object:PreloadManagerListener {
     override fun onCompleted(mediaItem:MediaItem){entries.values.firstOrNull{it.item==mediaItem}?.let{it.ready=true;it.result.complete(null)}}
     override fun onError(error:PreloadException){entries.values.firstOrNull{it.item==error.mediaItem}?.let{it.failed=true;it.result.complete(error)}}
    })
   }
 }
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
 fun add(channelId:String,source:MediaSource,routeIndex:Int,deep:Boolean,manifestOnly:Boolean=false):Entry?{
  if(channelId in entries)return null
  val m=manager
  val hls=source.mediaItem.localConfiguration?.mimeType==com.nexttv.net.HLS_MIME
  // manifestOnly：浅预热只停在“清单已准备”，不继续拉开头分片。
  m.add(source,when{
   !deep&&manifestOnly->KIND_SOURCE
   !deep->KIND_SHALLOW
   hls->KIND_DEEP
   else->KIND_SOURCE
  })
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
 fun deepCount()=entries.values.count{it.deep}
 fun shallowCount()=entries.values.count{!it.deep}
 fun size()=entries.size
 fun release(){clear();releaseBorrowed();runCatching{managerRef?.release()};managerRef=null;thread.quitSafely()}
}
