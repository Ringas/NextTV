// SPDX-License-Identifier: GPL-3.0-only
package com.nexttv.core.tv
internal object PreloadPolicy {
 const val MAX_CHANNELS=3
 const val MAX_ROUTES=3
 const val ATTEMPT_TIMEOUT_MS=4_000L
 /** 深度加载探针（[PlaybackPreloader.deepLoadProbe]）单独给更长的窗口。 */
 const val DEEP_ATTEMPT_TIMEOUT_MS=12_000L
 const val DIRECTION_TIMEOUT_MS=14_000L
 const val SHALLOW_TIMEOUT_MS=8_000L
 /** 第 3 层真播到首帧的耐心上限。 */
 const val DEEP_PLAY_TIMEOUT_MS=10_000L
 /**
  * 第 2 层只留清单和开头一小段分片，不建完整会话。
  *
  * 目标时长必须盖住「一个分片」：HLS 常见 2–6 秒一片，只预热 1 秒时播放器
  * 拿到手的缓存还没到片尾，换台后仍要等下一片才能出画，命中就等于没命中。
  * 取 2 秒是折中——能覆盖短分片，1080p 下不过多占 1–2 MB，且仍明显小于整片。
  */
 const val LIGHT_BUFFER_MS=2_000L
 const val FAILURE_TTL_MS=20_000L
 /** Lets a route-health transition settle before the preload plan is locked. */
 const val PLAN_SETTLE_MS=150L

 data class Target(val index:Int,val slot:Int,val deep:Boolean)

 fun indices(size:Int,current:Int,direction:Int,limit:Int=size-1):Sequence<Int> {
  if(size<2||current !in 0 until size)return emptySequence()
  return (1..limit.coerceAtMost(size-1)).asSequence().map{(current+direction*it+size)%size}
 }

 /**
  * 第一候选是主方向邻居；同方向后两个候选只探测是否可用；另一方向最多保留一个浅候选。
  * mode=1/2 按设置固定下一台/上一台，mode=3 跟随传入的方向（由最近十次换台统计得出）。
  * 第 2 层清单无论哪个档位都双向铺；第 3 层真播只走主方向（8 秒），20 秒才补次方向。
  */
 fun plan(size:Int,current:Int,direction:Int,mode:Int):List<Target> {
  if(mode==0||size<2||current !in 0 until size)return emptyList()
  val primaryDirection=when(mode){1->1;2->-1;3->if(direction<0)-1 else 1;else->0}
  if(primaryDirection==0)return emptyList()
  val primary=indices(size,current,primaryDirection,MAX_CHANNELS)
   .mapIndexed{i,index->Target(index,0,i==0)}
   .toList()
  if(primary.isEmpty())return emptyList()
  val opposite=if(mode==3)
   indices(size,current,-primaryDirection,1).map{Target(it,1,false)}.toList()
  else emptyList()
  return (primary+opposite).distinctBy{it.index}
 }

 fun routeAttempts(count:Int,preferred:Int):List<Int> =
  if(count==1)listOf(0,0) else (listOf(preferred)+(0 until count)).distinct().take(MAX_ROUTES)

 fun directions(mode:Int):List<Int> = when(mode){1->listOf(1);2->listOf(-1);3->listOf(1,-1);else->emptyList()}
 fun bufferMillis(heapMb:Int,lowRam:Boolean=false):Long = when{lowRam||heapMb<128->0;heapMb<192->1200;else->2500}
 /** 第 2 层开头分片缓存上限：低内存设备只取清单。 */
 fun lightBufferMillis(heapMb:Int,lowRam:Boolean=false):Long {
  val budget=bufferMillis(heapMb,lowRam)
  return if(budget<=0L)0L else minOf(budget,LIGHT_BUFFER_MS)
 }
 fun refreshIntervalMillis(heapMb:Int,lowRam:Boolean):Long =
  if(bufferMillis(heapMb,lowRam)==0L)24_000L else 8_000L
 fun deepTtlMillis(heapMb:Int,lowRam:Boolean):Long = refreshIntervalMillis(heapMb,lowRam)
 fun shallowTtlMillis(heapMb:Int,lowRam:Boolean):Long =
  if(bufferMillis(heapMb,lowRam)==0L)60_000L else 30_000L
}
