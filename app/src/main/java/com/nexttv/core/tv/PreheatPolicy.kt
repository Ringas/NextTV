// SPDX-License-Identifier: GPL-3.0-only
package com.nexttv.core.tv

import android.os.SystemClock

/**
 * 事前竞速 + 预热一共三层（纯逻辑，方便单测）：
 *  - 第 1 层「筛选」：事前竞速，换台时 0.7s 短窗口只筛出给出真清单的线路；
 *  - 第 2 层「轻度预热」：预热做，双向取清单+开头分片，不建完整会话；
 *  - 第 3 层「深度预热」：预热做，停满 8 秒主方向真播到首帧，20 秒补次方向。
 *
 * 4K 频道只接入到第 2 层（1 层筛选 + 2 层轻度预热，不做第 3 层深度真播）；
 * 其他非 4K 频道三层都接入。
 * 相邻两台预热至少错开 2 秒、不许并发；每台累计不超过 6 次接触，全局每分钟
 * 不超过 12 次，任何时刻在途不超过 2 路（换台时最多 3 路）。
 */
internal object PreheatPolicy {
 /** 第 1 层：事前竞速筛选。 */
 const val LAYER_RACE=1
 /** 第 2 层：轻度预热（清单+开头分片）。 */
 const val LAYER_LIGHT=2
 /** 第 3 层：深度预热（真播到首帧）。 */
 const val LAYER_DEEP=3
 /** 停满这么久才算"停在这台"，低于它不做任何预热。 */
 const val TRIGGER_DWELL_MS=2_000L
 /** 第 2 层：双向清单层（主方向）。 */
 const val MANIFEST_AT_MS=2_000L
 /** 相邻两台预热至少错开这么久，且同一时刻只做一台。 */
 const val NEIGHBOR_GAP_MS=2_000L
 /** 第 2 层次方向：主方向发起后错开 2 秒再取。 */
 const val MANIFEST_OPPOSITE_AT_MS=MANIFEST_AT_MS+NEIGHBOR_GAP_MS
 /** 第 3 层主方向：真播到首帧。 */
 const val DEEP_PRIMARY_AT_MS=8_000L
 /** 第 3 层次方向：真播到首帧。 */
 const val DEEP_SECONDARY_AT_MS=20_000L
 /**
  * 第 3 层只在"停稳"之后才启动：低于这个停留时长一律让路给第 2 层。
  *
  * 真播探针要建解码器、拉一段真实分片、跑满首帧，结果只写线路耗时账本，
  * **不进缓存池、对下一次换台没有加速**；但它每分钟占一次接触配额。用户在
  * 连按浏览时正是第 2 层最需要配额的时刻（浅预热 2 秒发起、反方向 4 秒发起），
  * 探针插进来只会把配额提前打满，后续频道全变冷启。
  */
 const val DEEP_QUIET_DWELL_MS=15_000L
 /**
  * 第 3 层总开关。真播探针只写线路耗时账本、不入缓存池，却要建一次真播放器
  * 吃掉一个硬解实例（实测手机单台停留就要 1.0–2.3 秒真播）。电视上这个实例
  * 会和主播放抢解码器，收益为零，故默认关闭；需要重新评估线路耗时再临时打开。
  *
  * 2026-12-18 另做过一条实验：让第 3 层改为把邻台预热成 KIND_DEEP 缓存条目
  * （目标 6 秒，见 [PlaybackPreloader.deepLoadProbe]）。深加载本身很快
  * （488–1713 ms，全部成功），但换台首帧 473/502/541 ms，与浅预热基线
  * 315–627 ms 无差异。原因是直播：预加载的是「过去 6 秒」，换台时播放器要的是
  * live edge，缓存早已滑出窗口，pull 仍要 120–201 ms。
  * 结论：直播预热的收益上限是「握手成本」，不是「内容缓存」，多拉数据无用。
  * 想再加速只剩「让目标频道保持一个正在播的实例」这条路，代价是抢硬解通道。
  */
 const val DEEP_PROBE_ENABLED=false
 /** 调度粒度，用于跨边界时对齐。 */
 const val TICK_MS=500L

 /** 某个分辨率档位接入哪几层：4K 接入第 1+2 层，非 4K 三层全接入。 */
 fun layersFor(isUhd:Boolean): Set<Int> =
  if(isUhd)setOf(LAYER_RACE,LAYER_LIGHT) else setOf(LAYER_RACE,LAYER_LIGHT,LAYER_DEEP)

 /** 第 1 层事前竞速是否对该档位开放。 */
 fun raceAllowed(isUhd:Boolean)=LAYER_RACE in layersFor(isUhd)

 /** 第 2 层轻度预热是否对该档位开放。 */
 fun lightAllowed(isUhd:Boolean)=LAYER_LIGHT in layersFor(isUhd)

 enum class Layer { NONE, MANIFEST, DEEP_PRIMARY, DEEP_SECONDARY }

 /** 当前停留在 [dwellMs] 时应该做到哪一层。 */
 fun layerFor(dwellMs:Long):Layer = when {
  dwellMs<TRIGGER_DWELL_MS->Layer.NONE
  dwellMs<DEEP_PRIMARY_AT_MS->Layer.MANIFEST
  dwellMs<DEEP_SECONDARY_AT_MS->Layer.DEEP_PRIMARY
  else->Layer.DEEP_SECONDARY
 }

 /** 清单层是否应该在这一刻发起（每个周期一次）。 */
 fun manifestDue(dwellMs:Long)=dwellMs>=MANIFEST_AT_MS

 /** 反方向清单层到期：与主方向错开至少 2 秒，不并发。 */
 fun manifestOppositeDue(dwellMs:Long)=dwellMs>=MANIFEST_OPPOSITE_AT_MS

 /**
  * 预热连续失败后的静默时长。
  *
  * 现场日志里出现过「每 4 秒打一次、一次都没成功、池子永远是空的」——每次都
  * 403，条目随即被丢弃，下一轮再来一遍，等于我们自己把上游额度打满，然后真换台
  * 时吃到 403、被当成坏线跳走。失败就退避：4 s 起翻倍，封顶 30 s（覆盖上游
  * 正文里「30 秒内暂停」那个周期）。成功一次立刻清零。
  */
 fun failureBackoffMs(streak: Int): Long {
  if (streak <= 0) return 0L
  var ms = NEIGHBOR_GAP_MS * 2L
  repeat((streak - 1).coerceAtMost(4)) { ms *= 2 }
  return ms.coerceAtMost(30_000L)
 }

 /** 距离上一次邻居预热还差多久才够错开间隔；已经够久返回 0。 */
 fun staggerRemaining(lastAtMs:Long,nowMs:Long):Long=
  if(lastAtMs<=0L)0L else (NEIGHBOR_GAP_MS-(nowMs-lastAtMs)).coerceAtLeast(0L)

 /** 主方向真播层是否到期。 */
 fun deepPrimaryDue(dwellMs:Long)=dwellMs>=DEEP_PRIMARY_AT_MS

 /** 次方向真播层是否到期。 */
 fun deepSecondaryDue(dwellMs:Long)=dwellMs>=DEEP_SECONDARY_AT_MS

 /** 已经停稳，可以让第 3 层去占一次接触配额。 */
 fun deepQuiet(dwellMs:Long)=DEEP_PROBE_ENABLED&&dwellMs>=DEEP_QUIET_DWELL_MS

 /**
   * 第 3 层深度预热（真播到首帧）4K 不接入：超高清一路就吃掉大半带宽，
   * 再真播邻居等于跟自己抢。4K 保留第 1 层筛选 + 第 2 层轻度预热。
   */
 fun deepAllowed(isUhd:Boolean)=LAYER_DEEP in layersFor(isUhd)

 /** 第 2 层（清单+开头分片）对任何分辨率都允许；4K 也保留这一层。 */
 fun manifestAllowed(isUhd:Boolean)=lightAllowed(isUhd)

 /** 距离下一个边界还要等多久，用来避免忙等。 */
 fun untilNextBoundary(dwellMs:Long):Long {
  val next=when(layerFor(dwellMs)){
   Layer.NONE->TRIGGER_DWELL_MS
   Layer.MANIFEST->DEEP_PRIMARY_AT_MS
   Layer.DEEP_PRIMARY->DEEP_SECONDARY_AT_MS
   Layer.DEEP_SECONDARY->dwellMs+TICK_MS
  }
  return (next-dwellMs).coerceIn(50L,TICK_MS*4)
 }
}

/**
 * 预热接触预算：每台 6 次、每分钟 12 次、在途 2 路（换台时 3 路），
 * 真播层并发从 1 路起步，连续成功才放宽，遇到 429 立刻减半。
 */
internal class PreheatBudget(
 private val window:ContactWindow=ContactWindow(),
 private val clock:()->Long={android.os.SystemClock.elapsedRealtime()},
) {
 companion object {
  const val PER_CHANNEL_CAP=6
  const val PER_MINUTE_CAP=12
  const val IN_FLIGHT_MAX=2
  const val TUNE_IN_FLIGHT_MAX=3
  const val DEEP_MAX=2
  const val WINDOW_MS=60_000L
  /** 换台后的短窗口：这段时间内在途上限放宽到 3 路。 */
  const val TUNE_WINDOW_MS=3_000L
  /** 连续成功这么多次，才把真播并发放宽一路。 */
  const val RELAX_AFTER=3
 }

 private val perChannel=mutableMapOf<String,Int>()
 private var inFlight=0
 private var deep=1
 private var streak=0
 private var throttledUntil=0L
 private var tuneUntil=0L

 /** 换台：清掉上一台的计数，并让在途队列作废（调用方负责取消协程）。 */
 fun onTune(now:Long=clock()) {
  perChannel.clear()
  inFlight=0
  streak=0
  tuneUntil=now+TUNE_WINDOW_MS
 }

 /** 当前这一时刻的在途上限：换台窗口内 3 路，平时 2 路。 */
 fun inFlightLimit(now:Long=clock()):Int=if(now<tuneUntil)TUNE_IN_FLIGHT_MAX else IN_FLIGHT_MAX

 fun channelContacts(id:String)=perChannel[id]?:0

 fun contactsLastMinute(now:Long=clock()):Int=window.countLastMinute(now)

 fun inFlightCount()=inFlight

 val deepLimit get()=deep

 /** 是否还能为这台发起一次上游接触（不含在途判断，实际发起时用 [acquire]）。 */
 fun canContact(channelId:String,now:Long=clock()):Boolean {
  if(now<throttledUntil)return false
  if((perChannel[channelId]?:0)>=PER_CHANNEL_CAP)return false
  return window.hasRoom(now,PER_MINUTE_CAP)
 }

 /** 取一个在途名额并记一次接触；取不到返回 false。 */
 fun acquire(channelId:String,now:Long=clock()):Boolean {
  if(inFlight>=inFlightLimit(now))return false
  if(now<throttledUntil)return false
  if((perChannel[channelId]?:0)>=PER_CHANNEL_CAP)return false
  if(!window.tryAcquire(now,PER_MINUTE_CAP))return false
  inFlight++
  perChannel[channelId]=(perChannel[channelId]?:0)+1
  return true
 }

 fun release() {
  if(inFlight>0)inFlight--
 }

 /** 真播层是否还能再加一路。 */
 fun canStartDeep(now:Long=clock()):Boolean =
  now>=throttledUntil&&deep>0

 fun noteDeepSuccess() {
  streak++
  if(streak>=RELAX_AFTER&&deep<DEEP_MAX){deep++;streak=0}
 }

 /** 429/5xx：真播并发减半，并且这一分钟内不再加码。 */
 fun noteThrottle(now:Long=clock()) {
  deep=(deep/2).coerceAtLeast(1)
  streak=0
  throttledUntil=now+WINDOW_MS
 }

 fun cooling(now:Long=clock())=now<throttledUntil

 /** 测试与"离开播放器"时把状态清干净。 */
 fun reset() {
  window.reset()
  perChannel.clear()
  inFlight=0
  deep=1
  streak=0
  throttledUntil=0L
  tuneUntil=0L
 }
}

/** 全局每分钟接触窗口：竞速探测与预热共用同一份额度，避免两边各算 12 次。 */
internal class ContactWindow {
 private val stamps=ArrayDeque<Long>()

 @Synchronized fun countLastMinute(now:Long):Int { prune(now);return stamps.size }
 @Synchronized fun hasRoom(now:Long,cap:Int):Boolean { prune(now);return stamps.size<cap }
 @Synchronized fun tryAcquire(now:Long,cap:Int):Boolean {
  prune(now)
  if(stamps.size>=cap)return false
  stamps.addLast(now)
  return true
 }
 /** 一次性预占 [count] 个名额；余额不够则一个都不占。 */
 @Synchronized fun tryReserve(count:Int,now:Long,cap:Int):Boolean {
  if(count<=0)return true
  prune(now)
  if(stamps.size+count>cap)return false
  repeat(count){stamps.addLast(now)}
  return true
 }
 @Synchronized fun reset(){stamps.clear()}
 private fun prune(now:Long){while(stamps.isNotEmpty()&&now-stamps.first()>PreheatBudget.WINDOW_MS)stamps.removeFirst()}
}

/** 进程级全局接触额度入口：竞速探测从这里预占，预热通过共享 [window] 记账。 */
internal object GatewayContactBudget {
 internal val window=ContactWindow()
 fun countLastMinute(now:Long=android.os.SystemClock.elapsedRealtime())=window.countLastMinute(now)
 fun tryReserve(count:Int,now:Long=android.os.SystemClock.elapsedRealtime()):Boolean=
  window.tryReserve(count,now,PreheatBudget.PER_MINUTE_CAP)
 fun reset()=window.reset()
}

/**
 * 最近十次换台方向统计：第 3 层真播只做一个主方向，主方向由这份统计决定，
 * 不靠设置里固定写死。统计只在内存里，重启后自然回到默认方向。
 */
internal class ZapDirectionHistory(private val capacity:Int=10) {
 private val recent=ArrayDeque<Int>()

 fun record(direction:Int) {
  if(direction==0)return
  recent.addLast(if(direction<0)-1 else 1)
  while(recent.size>capacity)recent.removeFirst()
 }

 /** 多数方向；平局取最近一次；没有样本时用 [fallback]。 */
 fun dominantDirection(fallback:Int=1):Int {
  if(recent.isEmpty())return if(fallback<0)-1 else 1
  var up=0
  var down=0
  recent.forEach{if(it>0)up++ else down++}
  return when {
   up>down->1
   down>up->-1
   else->recent.last()
  }
 }

 fun size()=recent.size
 fun clear()=recent.clear()
}

/**
 * 线路耗时账本：每条线路记首包毫秒、首帧毫秒、成没成。
 * 只用于"换台先试哪条线"和"第一轮等多久"，明确不作为判死依据。
 */
internal class RouteTimingBook(private val maxSamples:Int=12) {
 data class Sample(val firstByteMs:Long,val firstFrameMs:Long,val ok:Boolean)
 private val book=mutableMapOf<String,ArrayDeque<Sample>>()

 fun record(key:String,firstByteMs:Long,firstFrameMs:Long,ok:Boolean) {
  val list=book.getOrPut(key){ArrayDeque()}
  list.addLast(Sample(firstByteMs.coerceAtLeast(0),firstFrameMs.coerceAtLeast(0),ok))
  while(list.size>maxSamples)list.removeFirst()
 }

 fun samples(key:String):List<Sample> = book[key]?.toList().orEmpty()

 /** 这条线的首帧中位数；没样本返回 -1，调用方按"未知"处理。 */
 fun medianFirstFrame(key:String):Long {
  val values=book[key].orEmpty().filter{it.ok&&it.firstFrameMs>0}.map{it.firstFrameMs}.sorted()
  if(values.isEmpty())return -1
  return values[values.size/2]
 }

 fun firstByteSamples():List<Long> = book.values.flatten().map{it.firstByteMs}.filter{it>0}

 /** 最近所有线路的首包毫秒中位数，喂给分轮窗口自适应。 */
 fun typicalFirstByte():Long {
  val values=firstByteSamples().sorted()
  if(values.size<3)return -1
  return values[values.size/2]
 }

 fun clear()=book.clear()
}
/** 线路耗时账本的全局入口：起播侧写、选路侧读。 */
internal object RouteTiming {
 private val book=RouteTimingBook()
 fun record(key:String,firstByteMs:Long,firstFrameMs:Long,ok:Boolean)=book.record(key,firstByteMs,firstFrameMs,ok)
 fun medianFirstFrame(key:String)=book.medianFirstFrame(key)
 fun typicalFirstByte()=book.typicalFirstByte()
 fun samples(key:String)=book.samples(key)
 fun clear()=book.clear()
}
