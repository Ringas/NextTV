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
  * 第一候选是主方向邻居；同方向后两个候选只探测是否可用。
  *
  * 只有两档：0=关闭，1=智能。智能档不让用户预设「我通常看哪一边」，主方向直接
  * 跟着传入的 [direction] 走——扫台时是实时按键方向，静止时是最近十次换台的统计
  * 方向。原因是实测：默认档写死 +1 时，用户朝 UP 连扫 7 个台，预热全打在 +1 方向，
  * 命中 1/7、首帧 745–1684 ms；改成跟随实时方向后 6/7、187–511 ms。方向本来就在
  * 手指上，问用户不如读用户。
  *
  * 反方向不在这里出槽位：由 [PlaybackPreloader.warm] 兜底取「与主方向相对那一侧」，
  * 第 2 层清单仍然是双向铺（静止时 2 s 主方向、4 s 反方向）；第 3 层真播只走主方向
  * （8 s），20 s 才补次方向。
  */
 fun plan(size:Int,current:Int,direction:Int,mode:Int):List<Target> {
  if(mode==0||size<2||current !in 0 until size)return emptyList()
  val primaryDirection=if(direction<0)-1 else 1
  return indices(size,current,primaryDirection,MAX_CHANNELS)
   .mapIndexed{i,index->Target(index,0,i==0)}
   .toList()
 }

 fun routeAttempts(count:Int,preferred:Int):List<Int> =
  if(count==1)listOf(0,0) else (listOf(preferred)+(0 until count)).distinct().take(MAX_ROUTES)

 fun bufferMillis(heapMb:Int,lowRam:Boolean=false):Long = when{lowRam||heapMb<128->0;heapMb<192->1200;else->2500}
 /** 第 2 层开头分片缓存上限：低内存设备只取清单。 */
 fun lightBufferMillis(heapMb:Int,lowRam:Boolean=false):Long {
  val budget=bufferMillis(heapMb,lowRam)
  return if(budget<=0L)0L else minOf(budget,LIGHT_BUFFER_MS)
 }
 fun refreshIntervalMillis(heapMb:Int,lowRam:Boolean):Long =
  if(bufferMillis(heapMb,lowRam)==0L)24_000L else 8_000L

 /**
  * 播放中用的巡检周期。
  *
  * 主方向与反方向各错开 2 s，所以「每 8 s 一轮」实际是每 4 s 打一次上游。
  * 当当前台是 4K 且已经出画时，链路和解码器都在满负荷，这一次接触只是为了让
  * 邻台清单不过期（浅条目 TTL 30 s，12 s 足够），把周期放大到 1.5 倍
  * （4 s → 6 s）能直接砍掉三分之一的预热 CPU，而换台那一刻手里仍是新鲜清单。
  * 4K 在播实测 `NextTV-media` 占 35.8%，这是唯一不损失起播速度的减法。
  */
 fun playbackRefreshMillis(heapMb:Int,lowRam:Boolean,uhdPlaying:Boolean):Long {
  val base=refreshIntervalMillis(heapMb,lowRam)
  return if(uhdPlaying)base+base/2 else base
 }
 fun deepTtlMillis(heapMb:Int,lowRam:Boolean):Long = refreshIntervalMillis(heapMb,lowRam)
 fun shallowTtlMillis(heapMb:Int,lowRam:Boolean):Long =
  if(bufferMillis(heapMb,lowRam)==0L)60_000L else 30_000L
}
