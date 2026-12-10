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
 private val unavailableWarmChannels=mutableMapOf<String,WarmFailure>()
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
  val mode=app.prefs.preloadMode
  if(mode==0||!stillCurrent())return
  while(currentCoroutineContext().isActive&&stillCurrent()&&app.prefs.preloadMode==mode){
   val channels=app.channels.displayChannels
   val index=channels.indexOfFirst{it.id==channelId}
   if(channels.size<2||index<0)return
   // A route recovers asynchronously. Recompute the plan after a short settle so
   // the old next-channel preload (e.g. C) is not started in the same instant the
   // recovered route (e.g. B) becomes the new primary/backup target.
   delay(PreloadPolicy.PLAN_SETTLE_MS)
   if(!stillCurrent()||app.prefs.preloadMode!=mode)return
   val settledChannels=app.channels.displayChannels
   val settledIndex=settledChannels.indexOfFirst{it.id==channelId}
   if(settledChannels.size<2||settledIndex<0)return
   val now=android.os.SystemClock.elapsedRealtime()
   unavailableWarmChannels.entries.removeAll{it.value.expiresAt<=now}
   // r48：当前台是 4K 时不等于「邻居也不能深预热」。邻居若是 HD（720P/1080P），
   // 它的首分片只有 1~3 MB，预取这点数据对 4K 的 70 Mbps 主流量几乎无感，却能把
   // 换台从「从零建链」变成「池里已有清单+首分片」。只有「邻居也是 UHD」时才真的
   // 只做浅预热——那一步要占 18~21 MB 分片和唯一的 UHD 解码资源。
   val plan=effectiveTargets(settledChannels,PreloadPolicy.plan(settledChannels.size,settledIndex,direction,mode))
    .let{list->if(shallowOnly)list.map{t->
     val name=settledChannels[t.index].name
     val uhdTarget=com.nexttv.core.data.ResolutionClass.hint(name).let{
      it==com.nexttv.core.data.ResolutionClass.UHD4K||it==com.nexttv.core.data.ResolutionClass.UHD8K}
     if(uhdTarget)t.copy(deep=false) else t.copy(deep=true)
    }else list}
    .filter{!app.prefs.hideUnavailableRoutes||RouteHealth.isChannelAvailable(settledChannels[it.index])}
   if(plan.isEmpty())return
   val keepIds=plan.mapTo(hashSetOf()){settledChannels[it.index].id}
   preloadPool.retain(keepIds)
   preloadPool.pruneStale(
    now,
    PreloadPolicy.deepTtlMillis(resources.memoryClass,resources.isLowRamDevice),
    PreloadPolicy.shallowTtlMillis(resources.memoryClass,resources.isLowRamDevice),
   )
   val primary=plan.firstOrNull{it.deep}
   val backups=plan.filter{it!==primary}
   var primaryReady=false
   var quotaBlocked=false
   coroutineScope {
    val primaryJob=primary?.let{target->async{warmTarget(settledChannels[target.index],target.slot,true,stillCurrent)}}
    val backupJobs=backups.map{target->async{warmTarget(settledChannels[target.index],target.slot,false,stillCurrent)}}
    val primaryOutcome=primaryJob?.await()
    primaryReady=primaryOutcome==WarmOutcome.READY
    val backupOutcomes=backupJobs.awaitAll()
    quotaBlocked=primaryOutcome==WarmOutcome.NO_QUOTA||backupOutcomes.any{it==WarmOutcome.NO_QUOTA}
    if(primary!=null&&!primaryReady&&confirmedUnavailable(settledChannels[primary.index])){
     val promote=backups.firstOrNull{it.slot==0}
     if(promote!=null){
      preloadPool.remove(settledChannels[promote.index].id)
      withTimeoutOrNull(PreloadPolicy.DIRECTION_TIMEOUT_MS){
       warmChannel(settledChannels[promote.index],promote.slot,true,stillCurrent)
      }
     }
    }
   }
   // 预热被窗口占用水位拒掉时不能等一个完整刷新周期（8 s）：跳台链刚把窗口占满，
   // 落台后 1.5 s 就再试，窗口一滑动就能立刻补位；真的预热失败才退回长周期。
   if(!primaryReady&&quotaBlocked)delay(GatewayQuota.WARM_RETRY_DELAY_MILLIS)
   else delay(PreloadPolicy.refreshIntervalMillis(resources.memoryClass,resources.isLowRamDevice))
  }
 }
 /**
  * 已确认不可用的台不再反复深预热；它的下一个候选会自动接替深预热位。
  * 另一方向仍只保留一个浅候选，避免「上下台」模式把线路放大成 6 路。
  */
 private fun effectiveTargets(channels:List<Channel>,plan:List<PreloadPolicy.Target>):List<PreloadPolicy.Target> {
  val primary=plan.filter{it.slot==0}
  val available=primary.filterNot{confirmedUnavailable(channels[it.index])}
  val chosen=(available.firstOrNull()?:primary.firstOrNull())?.copy(deep=true)?:return emptyList()
  val rest=primary.filter{
   it.index!=chosen.index&&!confirmedUnavailable(channels[it.index])
  }.map{it.copy(deep=false)}
  val opposite=plan.filter{it.slot!=0}.map{it.copy(deep=false)}
  return listOf(chosen)+rest+opposite
 }
 private suspend fun warmTarget(channel:Channel,slot:Int,deep:Boolean,stillCurrent:()->Boolean):WarmOutcome {
  if(!stillCurrent())return WarmOutcome.FAILED
  return withTimeoutOrNull(if(deep)PreloadPolicy.DIRECTION_TIMEOUT_MS else PreloadPolicy.SHALLOW_TIMEOUT_MS){
   warmChannel(channel,slot,deep,stillCurrent)
  }?:WarmOutcome.FAILED
 }
 /** 预热结果：命中 / 因为窗口占用水位被拒 / 真的失败。只有前两种需要不同的重试节奏。 */
 private enum class WarmOutcome { READY, NO_QUOTA, FAILED }
 private suspend fun warmChannel(channel:Channel,slot:Int,deep:Boolean,stillCurrent:()->Boolean):WarmOutcome {
  val routes=channel.playbackRoutes
  val attempts=PreloadPolicy.routeAttempts(routes.size,preferredRoute(channel))
  var definitiveFailures=0
  var quotaDenied=false
  for(index in attempts){
   if(!stillCurrent())return WarmOutcome.FAILED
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
     // 预热是「借用」额度：按 WARM 档申请，领不到就安静跳过这一轮，绝不排队等窗口。
     // 申请通过后 create 传 chargeQuota=false —— 不能再以「前台」身份重复记账，
     // 否则一次预热就把用户的真实落台挤进等待（10 s 窗口只能过 5 个不同频道）。
     if(!GatewayQuota.acquireWarm(channel.id)){
      android.util.Log.w("NextTVWarm","warm-skip ch=${channel.name}#${channel.number} slot=$slot deep=$deep route=$index reason=noquota")
      quotaDenied=true
      return@withTimeoutOrNull
     }
     android.util.Log.w("NextTVWarm","warm-start ch=${channel.name}#${channel.number} slot=$slot deep=$deep route=$index")
     val httpFailure=CompletableDeferred<Exception>()
     val media=sourceFactory.create(channel,index,onPreloadHttpFailure={httpFailure.complete(it)},chargeQuota=false)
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
     android.util.Log.w("NextTVWarm","warm-ok ch=${channel.name}#${channel.number} slot=$slot deep=$deep route=$index")
     return WarmOutcome.READY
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
  return if(quotaDenied)WarmOutcome.NO_QUOTA else WarmOutcome.FAILED
 }
}
