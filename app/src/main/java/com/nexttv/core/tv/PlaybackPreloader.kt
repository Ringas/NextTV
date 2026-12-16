// SPDX-License-Identifier: GPL-3.0-only
@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
package com.nexttv.core.tv

import android.app.ActivityManager
import com.nexttv.core.App
import com.nexttv.core.data.Channel
import com.nexttv.core.data.ChannelRoute
import com.nexttv.core.data.RouteHealth
import kotlinx.coroutines.*
import kotlinx.coroutines.selects.select

internal class PlaybackPreloader(
 private val app: App,
 private val resources: ActivityManager,
 private val preloadPool: DataPreloadPool,
 private val sourceFactory: PlaybackSourceFactory,
 private val preferredRoute: (Channel) -> Int,
) {
 private val budget=PreheatBudget()
 private val unavailableWarmChannels=mutableMapOf<String,WarmFailure>()
 /** 串行通道（cast/proxy）排队超过 2 s 时置位，本轮不再加码。 */
 @Volatile private var serialBacklog=false
 private data class WarmFailure(val routes:List<ChannelRoute>,val expiresAt:Long)
 fun confirmedUnavailable(channel:Channel):Boolean {
  if(app.prefs.preloadMode==0)return false
  val failure=unavailableWarmChannels[channel.id]?:return false
  return failure.expiresAt>android.os.SystemClock.elapsedRealtime()&&failure.routes==channel.playbackRoutes
 }
 val confirmedFailureCount get()=unavailableWarmChannels.size
 fun clearFailures(){unavailableWarmChannels.clear()}
 /**
  * [shallowOnly] 用于 4K 当前频道：40 Mbps 的 HLS 已经把 Wi-Fi 预算吃掉大半，
  * 此时再对邻居做深预热（预取分片）会直接和当前流抢带宽，实测 4K 每 2~3 分钟
  * 就会重缓冲一次。浅预热只解析地址与线路，按钮按下时仍然能省掉路由探测。
  */
 suspend fun warm(channelId:String,direction:Int,shallowOnly:Boolean=false,stillCurrent:()->Boolean){
  if(!RollbackFlags.PRELOAD)return
  val mode=app.prefs.preloadMode
  if(mode==0||!stillCurrent())return
  budget.onTune()
  val tunedAt=android.os.SystemClock.elapsedRealtime()
  var manifestAt=0L
  var deepPrimaryAt=0L
  var deepSecondaryAt=0L
  while(currentCoroutineContext().isActive&&stillCurrent()&&app.prefs.preloadMode==mode){
   // 网关刚 429/503 过：先安静等冷却结束，并在预算里记账（真播并发减半）。
   if(GatewayCooldown.cooling()){
    budget.noteThrottle()
    delay(GatewayCooldown.remainingMs().coerceAtLeast(300L));continue
   }
   // A route recovers asynchronously. Recompute the plan after a short settle so
   // the old next-channel preload (e.g. C) is not started in the same instant the
   // recovered route (e.g. B) becomes the new primary/backup target.
   delay(PreloadPolicy.PLAN_SETTLE_MS)
   if(!stillCurrent()||app.prefs.preloadMode!=mode)return
   val settledChannels=app.channels.displayChannels
   val settledIndex=settledChannels.indexOfFirst{it.id==channelId}
   if(settledChannels.size<2||settledIndex<0)return
   val now=android.os.SystemClock.elapsedRealtime()
   val dwell=now-tunedAt
   // 停不满触发时长：什么都不做，只等下一个边界（不忙等）。
   if(!PreheatPolicy.manifestDue(dwell)){delay(PreheatPolicy.untilNextBoundary(dwell));continue}
   unavailableWarmChannels.entries.removeAll{it.value.expiresAt<=now}
   val plan=PreloadPolicy.plan(settledChannels.size,settledIndex,direction,mode)
   if(plan.isEmpty())return
   val keepIds=plan.mapTo(hashSetOf()){settledChannels[it.index].id}
   preloadPool.retain(keepIds)
   preloadPool.pruneStale(
    now,
    PreloadPolicy.deepTtlMillis(resources.memoryClass,resources.isLowRamDevice),
    PreloadPolicy.shallowTtlMillis(resources.memoryClass,resources.isLowRamDevice),
   )
   val primary=plan.firstOrNull{it.slot==0}
   val opposite=plan.firstOrNull{it.slot==1}
   // 第 1 层永远双向：设置只固定"主方向"，反方向那一条也取一次清单（只清单、不深播）。
   val oppositeIndex=run{
    val size=settledChannels.size
    if(opposite!=null)opposite.index else {
     val forward=(settledIndex+1)%size
     if(primary?.index==forward)(settledIndex-1+size)%size else forward
    }
   }
   val manifestOpposite=oppositeIndex.takeIf{it!=primary?.index&&it!=settledIndex}
   val refreshMs=PreloadPolicy.refreshIntervalMillis(resources.memoryClass,resources.isLowRamDevice)
   // 第 1 层：上、下各取一次清单，不建会话、不占解码器。
   if(manifestAt==0L||now-manifestAt>=refreshMs){
    manifestAt=now
    runCatching{android.util.Log.i("ZapPreheat","layer=manifest dwell=${dwell}ms primary=${primary?.let{settledChannels[it.index].name}} opposite=${manifestOpposite?.let{settledChannels[it].name}} used=${budget.contactsLastMinute(now)}")}
    coroutineScope {
     val jobs=buildList{
      primary?.let{t->add(async{warmOne(settledChannels[t.index],t.slot,false,stillCurrent)})}
      if(manifestOpposite!=null)add(async{warmOne(settledChannels[manifestOpposite],1,false,stillCurrent)})
     }
     jobs.forEach{it.await()}
    }
   }
   // 第 2 层：错峰真播。4K 当前台只做清单层，永不进这里；主方向跑完后，20 秒再给次方向。
   if(!shallowOnly&&budget.canStartDeep()){
    val primaryChannel=primary?.let{settledChannels[it.index]}
    if(primaryChannel!=null&&deepPrimaryAt==0L&&PreheatPolicy.deepPrimaryDue(dwell)){
     deepPrimaryAt=now
     runCatching{android.util.Log.i("ZapPreheat","layer=deep-primary dwell=${dwell}ms ch=${primaryChannel.name} deep=${budget.deepLimit}")}
     if(!confirmedUnavailable(primaryChannel)&&warmOne(primaryChannel,primary.slot,true,stillCurrent))budget.noteDeepSuccess()
    }
    // 次方向 = 清单层里那个反方向邻居（设置只固定主方向时也要给它 20 秒真播）。
    val secondaryChannel=manifestOpposite?.let{settledChannels[it]}
    if(secondaryChannel!=null&&deepSecondaryAt==0L&&PreheatPolicy.deepSecondaryDue(dwell)&&
      secondaryChannel.id!=primaryChannel?.id&&budget.canStartDeep()){
     deepSecondaryAt=now
     preloadPool.remove(secondaryChannel.id)
     runCatching{android.util.Log.i("ZapPreheat","layer=deep-secondary dwell=${dwell}ms ch=${secondaryChannel.name} deep=${budget.deepLimit}")}
     if(!confirmedUnavailable(secondaryChannel)&&warmOne(secondaryChannel,1,true,stillCurrent))budget.noteDeepSuccess()
    }
   }
   if(serialBacklog){serialBacklog=false}
   delay(PreheatPolicy.untilNextBoundary(android.os.SystemClock.elapsedRealtime()-tunedAt))
  }
 }

 /** 一次预热接触：先过预算闸门，再走原有的线路尝试链。 */
 private suspend fun warmOne(channel:Channel,slot:Int,deep:Boolean,stillCurrent:()->Boolean):Boolean {
  val now=android.os.SystemClock.elapsedRealtime()
  if(!budget.acquire(channel.id,now))return false
  try {
   return warmTarget(channel,slot,deep,stillCurrent)
  } finally {
   budget.release()
  }
 }

 /** 诊断与详情页用：当前预算与分层状态。 */
 fun budgetSnapshot():String=
  "contacts6=${PreheatBudget.PER_CHANNEL_CAP} used=${budget.contactsLastMinute()} deep=${budget.deepLimit} inflight=${budget.inFlightCount()}"

 /**
  * 4K 频道不做深预热。
  *
  * 网关的 cast 通道是单通道串行、4K 一片 17.7 MB / 4.48 s（约 31.7 Mbps）。
  * 深预热会一边占住这条唯一通道约 2.9 s，一边再拉十几兆字节，等于和观众正在
  * 看的这一路抢带宽——4K 上「预热越积极、起播越慢」就是这么来的。这里只留
  * 浅预热（拿到清单就断），深预热上限压到 1080p。
  */
 private fun isUhd(channel:Channel):Boolean =
  channel.playbackRoutes.any{it.routePixels>=3_840L*2_160L}||channel.resolution.contains("2160")

 private suspend fun warmTarget(channel:Channel,slot:Int,deep:Boolean,stillCurrent:()->Boolean):Boolean {
  if(!stillCurrent())return false
  val shallow=deep&&!isUhd(channel)
  val ok=withTimeoutOrNull(if(shallow)PreloadPolicy.DIRECTION_TIMEOUT_MS else PreloadPolicy.SHALLOW_TIMEOUT_MS){
   warmChannel(channel,slot,shallow,stillCurrent)
  }?:false
  return ok
 }
 private suspend fun warmChannel(channel:Channel,slot:Int,deep:Boolean,stillCurrent:()->Boolean):Boolean {
  val routes=channel.playbackRoutes
  // 串行通道排队时（>2 s 才有响应）继续铺下一个候选只会把队列排得更长，
  // 本轮的预热直接放弃，等下个周期再试——这不是全局限流，只是这一次不打。
  val started=android.os.SystemClock.elapsedRealtime()
  fun settled(ok:Boolean):Boolean{
   if(android.os.SystemClock.elapsedRealtime()-started>2_000L&&routes.any{RouteRacer.isSerial(it.url)})serialBacklog=true
   return ok
  }
  val attempts=PreloadPolicy.routeAttempts(routes.size,preferredRoute(channel))
  var definitiveFailures=0
  for(index in attempts){
   if(!stillCurrent())return false
   if(GatewayCooldown.cooling())return false
   var entry:DataPreloadPool.Entry?=null
   var ready=false
   try {
    withTimeoutOrNull(PreloadPolicy.ATTEMPT_TIMEOUT_MS) {
     if(!stillCurrent())return@withTimeoutOrNull
     if(!com.nexttv.supportsHttpPlayback(routes[index].url)){
      definitiveFailures++
      return@withTimeoutOrNull
     }
     preloadPool.existing(channel.id)?.let{existing->
      if(existing.failed||(deep&&!existing.deep))preloadPool.remove(channel.id)
     }
     val httpFailure=CompletableDeferred<Exception>()
     val media=sourceFactory.create(channel,index,onPreloadHttpFailure={httpFailure.complete(it)})
     ensureActive()
     val owned=preloadPool.add(channel.id,slot,media,index,deep)
     val pending=owned?:preloadPool.existing(channel.id)?:return@withTimeoutOrNull
     entry=owned
     val error=select<Throwable?> {
      if(owned!=null)httpFailure.onAwait{it}
      pending.result.onAwait{it}
     }
     if(error==null)ready=true
     else if(pending.routeIndex==index&&isDefinitiveRouteFailure(error)){definitiveFailures++;RouteHealth.markProbeFailure(routes[index], definitive = true)}
    }
    if(ready){
     RouteHealth.markProbeSuccess(routes[index])
     unavailableWarmChannels.remove(channel.id)
     return settled(true)
    }
   } catch(e:CancellationException){
    throw e
   } catch(e:Exception){
    if(isDefinitiveRouteFailure(e)){definitiveFailures++;RouteHealth.markProbeFailure(routes[index], definitive = true)}
   } finally {
    if(!ready)entry?.let(preloadPool::discard)
   }
  }
  if(attempts.isNotEmpty()&&attempts.distinct().size==routes.size&&definitiveFailures==attempts.size){
   unavailableWarmChannels[channel.id]=WarmFailure(routes,android.os.SystemClock.elapsedRealtime()+PreloadPolicy.FAILURE_TTL_MS)
  }
  return settled(false)
 }
}
