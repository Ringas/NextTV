// SPDX-License-Identifier: GPL-3.0-only
package com.nexttv.core.tv

import android.os.SystemClock

/**
 * 预热的时间表与额度（纯逻辑，方便单测）。
 *
 * 方案口径：进台后先双向取清单（第 1 层，各 1 个请求）；停满 8 秒才给主方向真播到首帧；
 * 停满 20 秒才给次方向真播。每台累计不超过 6 次接触，全局每分钟不超过 12 次，
 * 任何时刻在途不超过 2 路（换台时最多 3 路）。4K 只做清单层。
 */
internal object PreheatPolicy {
 /** 停满这么久才算"停在这台"，低于它不做任何预热。 */
 const val TRIGGER_DWELL_MS=2_000L
 /** 第 1 层：双向清单层。 */
 const val MANIFEST_AT_MS=2_000L
 /** 第 2 层主方向：真播到首帧。 */
 const val DEEP_PRIMARY_AT_MS=8_000L
 /** 第 2 层次方向：真播到首帧。 */
 const val DEEP_SECONDARY_AT_MS=20_000L
 /** 调度粒度，用于跨边界时对齐。 */
 const val TICK_MS=500L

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

 /** 主方向真播层是否到期。 */
 fun deepPrimaryDue(dwellMs:Long)=dwellMs>=DEEP_PRIMARY_AT_MS

 /** 次方向真播层是否到期。 */
 fun deepSecondaryDue(dwellMs:Long)=dwellMs>=DEEP_SECONDARY_AT_MS

 /**
   * 4K 只做清单层：超高清一路就吃掉大半带宽，再真播邻居等于跟自己抢。
   * 这条规则独立于设置里的预热档位，任何档位都不放开。
   */
 fun deepAllowed(isUhd:Boolean)=!isUhd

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
internal class PreheatBudget(private val clock:()->Long={android.os.SystemClock.elapsedRealtime()}) {
 companion object {
  const val PER_CHANNEL_CAP=6
  const val PER_MINUTE_CAP=12
  const val IN_FLIGHT_MAX=2
  const val TUNE_IN_FLIGHT_MAX=3
  const val DEEP_MAX=2
  const val WINDOW_MS=60_000L
  /** 连续成功这么多次，才把真播并发放宽一路。 */
  const val RELAX_AFTER=3
 }

 private val stamps=ArrayDeque<Long>()
 private val perChannel=mutableMapOf<String,Int>()
 private var inFlight=0
 private var deep=1
 private var streak=0
 private var throttledUntil=0L

 /** 换台：清掉上一台的计数，并让在途队列作废（调用方负责取消协程）。 */
 fun onTune() {
  perChannel.clear()
  inFlight=0
  streak=0
 }

 fun channelContacts(id:String)=perChannel[id]?:0

 fun contactsLastMinute(now:Long=clock()):Int {
  prune(now)
  return stamps.size
 }

 fun inFlightCount()=inFlight

 val deepLimit get()=deep

 /** 是否还能为这台发起一次上游接触（不含在途判断，实际发起时用 [acquire]）。 */
 fun canContact(channelId:String,now:Long=clock()):Boolean {
  if(now<throttledUntil)return false
  if((perChannel[channelId]?:0)>=PER_CHANNEL_CAP)return false
  prune(now)
  return stamps.size<PER_MINUTE_CAP
 }

 /** 取一个在途名额并记一次接触；取不到返回 false。 */
 fun acquire(channelId:String,now:Long=clock()):Boolean {
  if(inFlight>=IN_FLIGHT_MAX)return false
  if(!canContact(channelId,now))return false
  inFlight++
  perChannel[channelId]=(perChannel[channelId]?:0)+1
  stamps.addLast(now)
  prune(now)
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
  stamps.clear()
  perChannel.clear()
  inFlight=0
  deep=1
  streak=0
  throttledUntil=0L
 }

 private fun prune(now:Long) {
  while(stamps.isNotEmpty()&&now-stamps.first()>WINDOW_MS)stamps.removeFirst()
 }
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
