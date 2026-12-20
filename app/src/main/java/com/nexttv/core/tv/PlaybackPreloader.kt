// SPDX-License-Identifier: GPL-3.0-only
@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
package com.nexttv.core.tv

import com.nexttv.core.log.LogTags

import android.app.ActivityManager
import android.os.SystemClock
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.video.PlaceholderSurface
import com.nexttv.core.App
import com.nexttv.core.data.Channel
import kotlinx.coroutines.*
import kotlinx.coroutines.selects.select

/**
 * 事前竞速 + 预热一共三层；本类只负责第 2、3 层：
 *  - 第 1 层「筛选」由 RouteRacer/PlaybackSession 在换台时做（4K 也接入）。
 *  - 第 2 层「轻度预热」：对相邻台取清单 + 开头一小段分片，不建完整会话/解码器；
 *    进台 2 秒内双向各取一份，相邻两台至少错开 2 秒、不并发。4K 接入到这一层为止。
 *  - 第 3 层「深度预热」：只对主方向（最近十次换台统计）在停满 8 秒后真播到首帧，
 *    20 秒才补次方向；4K 频道永不进这里，非 4K 三层全接入。
 *  - 预热结果**不参与判死**：不写 RouteHealth，也不拦自动跳台/连按候选。
 */
internal class PlaybackPreloader(
 private val app: App,
 private val resources: ActivityManager,
 private val preloadPool: DataPreloadPool,
 private val sourceFactory: PlaybackSourceFactory,
 private val preferredRoute: (Channel) -> Int,
 /**
  * 实时扫台方向：null=没在扫台，±1=用户此刻连按的方向。
  * 不能复用 warm() 的 direction 参数——那是「最近十次换台统计」的主导方向，
  * 里面还留着上一段反过来按的旧票，扫台时会把预热打到反方向（实测 UP 扫台命中 1/7）。
  */
 private val sweepDirection: () -> Int? = { null },
 /**
  * 此刻是不是「已经出画、就在观众眼前播着」。播放中邻台只取清单：
  * 抓开头分片会和这一路直播抢带宽与 CPU（实测 1080p 在播时 NextTV-media 线程 18–36%）。
  * 用回调而不是入参快照，冷启那一刻还没出画，出画后要能立刻降级。
  */
 private val isPlaying: () -> Boolean = { false },
) {
 private val budget=PreheatBudget(window=GatewayContactBudget.window)
 /** 真播层用的小缓冲：只验证能出首帧，不抢当前频道的带宽。 */
 private val truePlayLoadControl=DefaultLoadControl.Builder()
  .setBufferDurationsMs(300,3_000,120,300)
  .setTargetBufferBytes(16*1024*1024)
  .build()

 /**
  * [shallowOnly] 用于当前频道是 4K：只做第 2 层清单+开头分片，不做第 3 层真播。
  * 预热结果不参与任何判死。
  */
 suspend fun warm(channelId:String,direction:Int,shallowOnly:Boolean=false,stillCurrent:()->Boolean){
  if(!RollbackFlags.PRELOAD)return
  val mode=app.prefs.preloadMode
  if(mode==0||!stillCurrent())return
  budget.onTune()
  val tunedAt=SystemClock.elapsedRealtime()
  var manifestPrimaryAt=0L
  var manifestOppositeAt=0L
  var deepPrimaryAt=0L
  var deepSecondaryAt=0L
  var lastNeighborActionAt=0L
  // 预热连续失败后静默到这里：失败还在每 2–4 秒重打一遍，等于自己把上游额度打满。
  var warmQuietUntil=0L
  var warmFailStreak=0
  // 扫台跳过反方向只记一次：每个 tick 都打会把 logcat 刷满。
  var sweepNoted=false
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
   val now=SystemClock.elapsedRealtime()
   if(now<warmQuietUntil){delay(minOf(warmQuietUntil-now,PreheatPolicy.TICK_MS*4));continue}
   val dwell=now-tunedAt
   // 停不满触发时长：什么都不做，只等下一个边界（不忙等）。
   if(!PreheatPolicy.manifestDue(dwell)){delay(PreheatPolicy.untilNextBoundary(dwell));continue}
   // 主方向：扫台时用实时按键方向，静止时用最近十次换台的统计方向。以前用户要
   // 自己选「下一台/上一台」，实测会猜错——UP 连扫 7 个台、预热全打在 +1 方向，
   // 命中 1/7、首帧 745–1684 ms（同源 DOWN 扫台 13/13、150–590 ms）。方向就在
   // 手指上，读按键比问用户准。
   val liveSweep=sweepDirection()
   val sweep=liveSweep!=null
   val plan=PreloadPolicy.plan(
    settledChannels.size,settledIndex,liveSweep?:direction,mode)
   if(plan.isEmpty())return
   val primary=plan.firstOrNull{it.slot==0}
   val opposite=plan.firstOrNull{it.slot==1}
   // 第 2 层永远双向：设置只固定"主方向"，反方向那一条也取一次清单+开头分片。
   val oppositeIndex=run{
    val size=settledChannels.size
    if(opposite!=null)opposite.index else {
     val forward=(settledIndex+1)%size
     if(primary?.index==forward)(settledIndex-1+size)%size else forward
    }
   }
   val manifestOpposite=oppositeIndex.takeIf{it!=primary?.index&&it!=settledIndex}
   // keepIds 必须覆盖「主方向 + 反方向」两个目标。早前只按 plan 保留：单向模式
   // （默认「下一台」）下 plan 里没有反方向槽，反方向刚预热好的条目会在下一轮
   // retain 里被删掉——实测按「上一台」永远 pool=absent，退回 1.2s 冷启。
   val keepIds=plan.mapTo(hashSetOf()){settledChannels[it.index].id}
   manifestOpposite?.let{keepIds.add(settledChannels[it].id)}
   preloadPool.retain(keepIds)
   preloadPool.pruneStale(
    now,
    PreloadPolicy.deepTtlMillis(resources.memoryClass,resources.isLowRamDevice),
    PreloadPolicy.shallowTtlMillis(resources.memoryClass,resources.isLowRamDevice),
   )
   val currentUhd=isUhd(settledChannels[settledIndex])
   // 在播时降级为清单层（含出画后才开始的这一轮，所以每 tick 现算）。
   val liveManifestOnly=shallowOnly||isPlaying()
   // 4K 已在观众眼前播着时，邻台清单巡检放慢到 6 s 一次：解码器和链路都满了，
   // 清单 30 s 才过期，没必要每 4 s 打一次上游（4K 在播时预热线程 35.8%）。
   // 判 4K 不能只看频道元数据：CCTV16 这类台的 resolution/routePixels 上游没给，
   // 只有播放器真拿到 3840x2160 才确定，所以会话传进来的 shallowOnly(=uhd) 也算。
   val uhdPlaying=shallowOnly||(currentUhd&&liveManifestOnly)
   val refreshMs=PreloadPolicy.playbackRefreshMillis(
    resources.memoryClass,resources.isLowRamDevice,uhdPlaying)
   // 第 2 层（主方向）：清单 + 开头分片，不建会话、不占解码器。
   if(manifestPrimaryAt==0L||SystemClock.elapsedRealtime()-manifestPrimaryAt>=refreshMs){
    if(!awaitNeighborGap(lastNeighborActionAt,stillCurrent))return
    val actionAt=SystemClock.elapsedRealtime()
    manifestPrimaryAt=actionAt
    lastNeighborActionAt=actionAt
    val channel=primary?.let{settledChannels[it.index]}
    if(channel!=null){
     val manifestOnly=liveManifestOnly||(currentUhd&&isUhd(channel))
     runCatching{android.util.Log.i(LogTags.PREHEAT,"layer=manifest-light dwell=${actionAt-tunedAt}ms ch=${channel.name} manifestOnly=$manifestOnly used=${budget.contactsLastMinute(actionAt)}")}
     if(warmOne(channel,deep=false,stillCurrent,manifestOnly))warmFailStreak=0 else warmFailStreak++
     if(warmFailStreak>0)warmQuietUntil=SystemClock.elapsedRealtime()+PreheatPolicy.failureBackoffMs(warmFailStreak)
    }
   }
   // 第 2 层（反方向）：与主方向至少错开 2 秒，串行不并发。
   // 连按扫台时不做反方向：用户正一路往前走、不会回头，那一次接触 100% 浪费，
   // 而每分钟 12 次配额恰好被它吃掉一半。实测：双向每台 2 次，扫到第 6 个台
   // used=12 撞顶，之后连主方向预热都被拒，第 7 台掉回 1.7 s 冷启（hit=0）；
   // 只留主方向同样的配额能覆盖 12 台，正好跟上扫台速度。停手 15 s 后自动恢复双向。
   val sweepSkipOpposite=sweep
   if(sweepSkipOpposite&&!sweepNoted&&manifestOpposite!=null){sweepNoted=true
    runCatching{android.util.Log.i(LogTags.PREHEAT,"layer=skip-opposite reason=sweep ch=${settledChannels[manifestOpposite].name} used=${budget.contactsLastMinute()}")}}
   if(!sweepSkipOpposite&&manifestOpposite!=null&&PreheatPolicy.manifestOppositeDue(SystemClock.elapsedRealtime()-tunedAt)&&
    (manifestOppositeAt==0L||SystemClock.elapsedRealtime()-manifestOppositeAt>=refreshMs)){
    if(!awaitNeighborGap(lastNeighborActionAt,stillCurrent))return
    val actionAt=SystemClock.elapsedRealtime()
    manifestOppositeAt=actionAt
    lastNeighborActionAt=actionAt
    val channel=settledChannels[manifestOpposite]
    val manifestOnly=liveManifestOnly||(currentUhd&&isUhd(channel))
    runCatching{android.util.Log.i(LogTags.PREHEAT,"layer=manifest-light-opposite dwell=${actionAt-tunedAt}ms ch=${channel.name} manifestOnly=$manifestOnly used=${budget.contactsLastMinute(actionAt)}")}
    if(warmOne(channel,deep=false,stillCurrent,manifestOnly))warmFailStreak=0 else warmFailStreak++
    if(warmFailStreak>0)warmQuietUntil=SystemClock.elapsedRealtime()+PreheatPolicy.failureBackoffMs(warmFailStreak)
   }
   // 第 3 层：真播到首帧。4K 当前台/4K 邻居都只留清单层，永不进这里。
   // deepQuiet：连按浏览期间不启动——探针只写耗时账本，对下一次换台没有加速，
   // 却要占掉一次接触配额；第 2 层此刻正需要配额，否则后续频道全变冷启。
   if(!liveManifestOnly&&!currentUhd&&PreheatPolicy.deepQuiet(dwell)&&budget.canStartDeep()){
    val primaryChannel=primary?.let{settledChannels[it.index]}
    if(primaryChannel!=null&&deepPrimaryAt==0L&&PreheatPolicy.deepPrimaryDue(SystemClock.elapsedRealtime()-tunedAt)&&
     PreheatPolicy.deepAllowed(isUhd(primaryChannel))){
     if(!awaitNeighborGap(lastNeighborActionAt,stillCurrent))return
     val actionAt=SystemClock.elapsedRealtime()
     deepPrimaryAt=actionAt
     lastNeighborActionAt=actionAt
     runCatching{android.util.Log.i(LogTags.PREHEAT,"layer=deep-primary dwell=${actionAt-tunedAt}ms ch=${primaryChannel.name} deep=${budget.deepLimit}")}
     if(warmOne(primaryChannel,deep=true,stillCurrent))budget.noteDeepSuccess()
    }
    // 次方向 = 清单层里那个反方向邻居，停满 20 秒才补真播。
    val secondaryChannel=manifestOpposite?.let{settledChannels[it]}
    if(secondaryChannel!=null&&deepSecondaryAt==0L&&PreheatPolicy.deepSecondaryDue(SystemClock.elapsedRealtime()-tunedAt)&&
     secondaryChannel.id!=primaryChannel?.id&&budget.canStartDeep()&&PreheatPolicy.deepAllowed(isUhd(secondaryChannel))){
     if(!awaitNeighborGap(lastNeighborActionAt,stillCurrent))return
     val actionAt=SystemClock.elapsedRealtime()
     deepSecondaryAt=actionAt
     lastNeighborActionAt=actionAt
     runCatching{android.util.Log.i(LogTags.PREHEAT,"layer=deep-secondary dwell=${actionAt-tunedAt}ms ch=${secondaryChannel.name} deep=${budget.deepLimit}")}
     if(warmOne(secondaryChannel,deep=true,stillCurrent))budget.noteDeepSuccess()
    }
   }
   delay(PreheatPolicy.untilNextBoundary(SystemClock.elapsedRealtime()-tunedAt))
  }
 }

 /** 相邻两台预热至少错开 2 秒；不够就等，期间换台则放弃。 */
 private suspend fun awaitNeighborGap(lastAt:Long,stillCurrent:()->Boolean):Boolean {
  val wait=PreheatPolicy.staggerRemaining(lastAt,SystemClock.elapsedRealtime())
  if(wait<=0L)return stillCurrent()
  delay(wait)
  return stillCurrent()
 }

 /** 一次预热动作：分层实现内部按每条线路接触逐个过预算闸门。 */
 private suspend fun warmOne(channel:Channel,deep:Boolean,stillCurrent:()->Boolean,manifestOnly:Boolean=false):Boolean =
  if(deep)truePlayWarm(channel,stillCurrent) else lightWarm(channel,stillCurrent,manifestOnly)

 /**
  * 实验工具：把邻台预热成 KIND_DEEP 缓存条目（拉满 [PreloadPolicy.DEEP_ATTEMPT_TIMEOUT_MS]
  * 窗口内的数据），用于回答「深度预热能不能加速换台」。默认不调用。
  *
  * 2026-12-18 在 OnePlus A3010 上跑过：目标 6000 ms 时深加载本身很快且全部成功
  * （ZapDeep ok，488/603/873/1112/1713 ms），但换台首帧 473/502/541 ms，
  * 与浅预热基线 315–627 ms 无差异。原因是直播流——预加载的是「过去 6 秒」，
  * 换台时播放器要的是 live edge，缓存已滑出窗口，pull 仍要 120–201 ms。
  * 结论：直播预热的收益上限是握手成本，拉更多数据拿不到额外时间。详见
  * [PreheatPolicy.DEEP_PROBE_ENABLED] 的说明。要重跑实验时把它接到第 3 层
  * 触发点，并同时放大 [PreloadPolicy.deepTtlMillis]，否则条目会在换台前过期。
  */
 @Suppress("unused")
 private suspend fun deepLoadProbe(channel:Channel,stillCurrent:()->Boolean):Boolean {
  val routes=channel.playbackRoutes
  if(routes.isEmpty())return false
  // 深度条目和浅预热占同一个槽位：浅条目还在时 add() 直接返回 null，先摘掉再升级。
  preloadPool.existing(channel.id)?.let{preloadPool.remove(channel.id)}
  val attempts=PreloadPolicy.routeAttempts(routes.size,preferredRoute(channel)).take(2)
  for(index in attempts){
   if(!stillCurrent())return false
   if(GatewayCooldown.cooling())return false
   if(!com.nexttv.net.supportsHttpPlayback(routes[index].url))continue
   if(com.nexttv.net.StreamFormatGuard.isSuspect(routes[index].url))continue
   if(!budget.acquire(channel.id,SystemClock.elapsedRealtime()))return false
   val startedAt=SystemClock.elapsedRealtime()
   var entry:DataPreloadPool.Entry?=null
   var ready=false
   try{
    val finished=withTimeoutOrNull(PreloadPolicy.DEEP_ATTEMPT_TIMEOUT_MS){
     ensureActive()
     val media=sourceFactory.create(channel,index)
     val owned=preloadPool.add(channel.id,media,index,true,false)
     entry=owned
     val pending=owned?:return@withTimeoutOrNull false
     val error=pending.result.await()
     ready=error==null
     ready
    }
    if(ready){
     runCatching{android.util.Log.i(LogTags.DEEP,"ok ch=${channel.name} route=${index+1} ms=${SystemClock.elapsedRealtime()-startedAt}")}
     return true
    }
    if(finished==null)runCatching{android.util.Log.i(LogTags.DEEP,"timeout ch=${channel.name} route=${index+1} elapsed=${SystemClock.elapsedRealtime()-startedAt}")}
   }catch(e:CancellationException){
    throw e
   }catch(e:Exception){
    if(isGatewayBusy(e)){GatewayCooldown.mute();budget.noteThrottle()}
   }finally{
    if(!ready)entry?.let(preloadPool::discard)
    budget.release()
   }
  }
  return false
 }

 /** 诊断与详情页用：当前预算与分层状态。 */
 fun budgetSnapshot():String=
  "contacts6=${PreheatBudget.PER_CHANNEL_CAP} used=${budget.contactsLastMinute()} deep=${budget.deepLimit} inflight=${budget.inFlightCount()}"

 /**
  * 4K 频道不做真播层。
  *
  * 网关的 cast 通道是单通道串行、4K 一片 17.7 MB / 4.48 s（约 31.7 Mbps）。
  * 真播会一边占住这条唯一通道，一边再拉十几兆字节，等于和观众正在看的
  * 这一路抢带宽。4K 只保留第 2 层（清单+开头分片）。
  */
 private fun isUhd(channel:Channel):Boolean =
  channel.playbackRoutes.any{it.routePixels>=3_840L*2_160L}||channel.resolution.contains("2160")||
   channel.resolution.contains("4320")||channel.resolution.contains("8K",true)

 /**
  * 第 2 层：清单 + 开头一小段分片，不建完整会话、不占解码器。
  *
  * [manifestOnly] 用于 4K 当前播放时的 4K/8K 邻居：只准备清单，不拉开头分片。
  * 4K 一片 4.48s/17.7MB，8K 更大；当前 4K 已经在吃满链路时，再替邻居拉整段
  * 分片会直接和观众正在看的流抢带宽。
  */
 private suspend fun lightWarm(channel:Channel,stillCurrent:()->Boolean,manifestOnly:Boolean=false):Boolean {
  val routes=channel.playbackRoutes
  if(routes.isEmpty())return false
  // 第 2 层成本 1–2 个请求：只试首选线 + 最多一条备线，给第 3 层留预算。
  val attempts=PreloadPolicy.routeAttempts(routes.size,preferredRoute(channel)).take(2)
  for(index in attempts){
   if(!stillCurrent())return false
   if(GatewayCooldown.cooling())return false
   if(!com.nexttv.net.supportsHttpPlayback(routes[index].url))continue
   // 上游刚说过「别再来」的线路不再花一次接触：403 冷却期内再打一次，只是把额度
   // 继续打满（现场日志里正是每 4 秒一次、一次都没成功、池子永远是空的）。
   if(FamilyCooldown.routeRemainingMs(routes[index].url)>0L)continue
   // 已知坏线路（换台时验到正文不是清单）不再为它花一次接触：预热出来的源
   // 到换台那一刻照样会失败，等于白花配额还多等一次兜底。
   if(com.nexttv.net.StreamFormatGuard.isSuspect(routes[index].url))continue
   // 缓存里已经就绪且没过期：直接命中，不再打上游、不再记一次接触。
   preloadPool.existing(channel.id)?.let{existing->
    // 已就绪就不再重建，哪怕线路号不同：重建要再打一次上游、再记一次接触，
    // 而实测 10 秒一换时每分钟 12 次配额正好被这种重建吃满，导致反向换台全冷启。
    // 线路号不一致由换台侧 adopt-alt 兜住——就绪的源总比冷启快。
    if(!existing.failed&&existing.ready)return true
    runCatching{android.util.Log.i(LogTags.PREHEAT,"layer=rebuild ch=${channel.name} route=${index+1} pool=route=${existing.routeIndex} failed=${existing.failed} ready=${existing.ready}")}
   }
   if(!budget.acquire(channel.id,SystemClock.elapsedRealtime()))return false
   var entry:DataPreloadPool.Entry?=null
   var ready=false
   try {
    withTimeoutOrNull(PreloadPolicy.ATTEMPT_TIMEOUT_MS) {
     if(!stillCurrent())return@withTimeoutOrNull
     preloadPool.existing(channel.id)?.let{existing->
      if(existing.failed)preloadPool.remove(channel.id)
     }
     val httpFailure=CompletableDeferred<Exception>()
     val media=sourceFactory.create(channel,index,onPreloadHttpFailure={httpFailure.complete(it)})
     ensureActive()
     val owned=preloadPool.add(channel.id,media,index,false,manifestOnly)
     val pending=owned?:preloadPool.existing(channel.id)?:return@withTimeoutOrNull
     entry=owned
     val error=select<Throwable?> {
      if(owned!=null)httpFailure.onAwait{it}
      pending.result.onAwait{it}
     }
     if(error==null)ready=true
     else if(pending.routeIndex==index&&isGatewayBusy(error)){GatewayCooldown.mute();budget.noteThrottle()}
    }
    if(ready)return true
   } catch(e:CancellationException){
    throw e
   } catch(e:Exception){
    if(isGatewayBusy(e)){GatewayCooldown.mute();budget.noteThrottle();return false}
   } finally {
    if(!ready)entry?.let(preloadPool::discard)
    budget.release()
   }
  }
  return false
 }

 /**
  * 第 3 层：真播到首帧。
  *
  * 只有这一层能回答「这条线真能出画面吗、首帧多久」：黑屏/解码失败会在真实
  * 解码器上暴露出来。首帧后立刻释放播放器（不做双槽），结果只写耗时账本，
  * **不写 RouteHealth、不参与判死**。
  */
 private suspend fun truePlayWarm(channel:Channel,stillCurrent:()->Boolean):Boolean {
  val routes=channel.playbackRoutes
  if(routes.isEmpty())return false
  val attempts=PreloadPolicy.routeAttempts(routes.size,preferredRoute(channel))
  for(index in attempts){
   if(!stillCurrent())return false
   if(GatewayCooldown.cooling())return false
   if(!com.nexttv.net.supportsHttpPlayback(routes[index].url))continue
   // 已判死的线路不测首帧：账本记一个必然失败的耗时没有意义，还占一次接触。
   if(com.nexttv.net.StreamFormatGuard.isSuspect(routes[index].url))continue
   if(!budget.acquire(channel.id,SystemClock.elapsedRealtime()))return false
   val started=SystemClock.elapsedRealtime()
   var player:ExoPlayer?=null
   var surface:PlaceholderSurface?=null
   var throttled=false
   try {
    val firstFrameMs=withTimeoutOrNull(PreloadPolicy.DEEP_PLAY_TIMEOUT_MS){
     val media=sourceFactory.create(channel,index,onPreloadHttpFailure={error->
      // 预热源在加载线程收到 429/5xx：先全局止血，错误随后由 onPlayerError 收口。
      if(isGatewayBusy(error))GatewayCooldown.mute()
     })
     ensureActive()
     if(!stillCurrent())return@withTimeoutOrNull -1L
     withContext(Dispatchers.Main.immediate){
      val p=ExoPlayer.Builder(app,DecoderCompatibility.renderers(app,videoPrewarm=true))
       .setLoadControl(truePlayLoadControl)
       .build()
      player=p
      val s=PlaceholderSurface.newInstance(app,false)
      surface=s
      p.setVideoSurface(s)
      val result=CompletableDeferred<Long>()
      p.addListener(object:Player.Listener {
       override fun onRenderedFirstFrame(){
        if(!result.isCompleted)result.complete(SystemClock.elapsedRealtime()-started)
       }
       override fun onPlayerError(error:PlaybackException){
        if(isGatewayBusy(error)){
         throttled=true
         GatewayCooldown.mute()
         budget.noteThrottle()
        }
        if(!result.isCompleted)result.complete(if(throttled)-3L else -2L)
       }
       override fun onPlaybackStateChanged(playbackState:Int){
        if(playbackState==Player.STATE_ENDED&&!result.isCompleted)result.complete(-2L)
       }
      })
      p.setMediaSource(media)
      p.prepare()
      p.playWhenReady=true
      result.await()
     }
    }?:-1L
    if(firstFrameMs>0L){
     RouteTiming.record(routes[index].healthKey,0L,firstFrameMs,true)
     runCatching{android.util.Log.i(LogTags.PREHEAT,"layer=deep-true-play ch=${channel.name} route=${index+1}/${routes.size} ff=${firstFrameMs}ms")}
     return true
    }
    if(firstFrameMs==-3L){
     runCatching{android.util.Log.w(LogTags.PREHEAT,"layer=deep-true-play ch=${channel.name} route=${index+1}/${routes.size} gateway-busy -> stop")}
     return false
    }
    if(firstFrameMs==-2L)runCatching{android.util.Log.w(LogTags.PREHEAT,"layer=deep-true-play ch=${channel.name} route=${index+1}/${routes.size} failed")}
   } catch(e:CancellationException){
    throw e
   } catch(e:Exception){
    if(isGatewayBusy(e)){GatewayCooldown.mute();budget.noteThrottle();return false}
    runCatching{android.util.Log.w(LogTags.PREHEAT,"layer=deep-true-play ch=${channel.name} route=${index+1}/${routes.size} threw ${e.javaClass.simpleName}")}
   } finally {
    withContext(NonCancellable+Dispatchers.Main.immediate){
     runCatching{player?.release()}
     runCatching{surface?.release()}
    }
    budget.release()
   }
  }
  return false
 }

 private fun isGatewayBusy(error:Throwable):Boolean{
  val status=generateSequence(error){it.cause}.take(12).mapNotNull{it->
   when(it){
    is androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException->it.responseCode
    is com.nexttv.net.StreamHttpStatusException->it.status
    else->null
   }
  }.firstOrNull()
  return GatewayCooldown.isGatewayBusyCode(status)
 }
}
