// SPDX-License-Identifier: GPL-3.0-only
@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
package com.nexttv.core.tv

import android.content.Context
import androidx.compose.runtime.*
import androidx.media3.common.*
import androidx.media3.exoplayer.*
import com.nexttv.core.App
import com.nexttv.core.data.*
import kotlinx.coroutines.*

/** Each attempt owns its player/listener/job. Late callbacks cannot fail or retune a newer attempt. */
class PlaybackSession(private val context:Context,initial:Channel,private val scope:CoroutineScope,initialAspect:Int=0){
 companion object {
  private var activeRef:java.lang.ref.WeakReference<PlaybackSession>?=null
  /** 只保留弱引用：Activity 非正常销毁时不会把 Context 长期钉在静态字段上。 */
  internal var active:PlaybackSession?
   get()=activeRef?.get()
   private set(value){activeRef=value?.let{java.lang.ref.WeakReference(it)}}
  internal var stallTimeoutMillis=12000L
  private const val UHD_SETTLE_MS=3_000L
  /** A retained hand-off may legitimately need to download a 30-40 Mbps 4K slice. */
 }
 val app=App.get()
 var current by mutableStateOf(initial);private set
 /**
  * Channel the viewer has stepped onto but that is not on screen yet: a held
  * key marches through channels faster than any decoder can prepare them, so
  * the OSD shows the pending destination while the tune catches up.
  */
 var zapTarget by mutableStateOf<Channel?>(null);private set
 private val preloadPool=DataPreloadPool(context)
 var beforeRetune:(suspend ()->Unit)?=null
 private var retuneJob:Job?=null
 internal var surfaceHasFrame=false;private set
 private var requestedAutoplay=true
 private val decoderHistory=DecoderHistory(context)
 private val playbackRecovery=PlaybackRecovery()
 private val recoveryBudget get()=playbackRecovery.budget
 private val videoFailedRoutes get()=playbackRecovery.videoFailedRoutes
 private var manualDecoderMode by mutableStateOf("auto")
 private var manualDecoderMime:String?=null
 /** Resolved once: the emulator fingerprint never changes while the app runs. */
 private val onEmulator:Boolean=LaunchPolicy.isEmulator()
 private var lastVideoFormat:Format?=null
 private var decoderPreferences=DecoderPreferences()
 private var decoderContext=""
 private val audioRecoveryAttempts get()=playbackRecovery.audioRecoveryAttempts
 private var activePlayer by mutableStateOf<ExoPlayer?>(null)
 /** Whether [activePlayer] has painted at least one frame (fast-zap disposal guard). */
 private var activePainted=false
 val player:ExoPlayer get()=checkNotNull(activePlayer)
 var routeIndex by mutableIntStateOf(0);private set
 val routeCount get()=current.playbackRoutes.size
 val currentRoute: ChannelRoute? get()=current.playbackRoutes.getOrNull(routeIndex)
 /** True while the player has not produced a stable first frame; background probes yield briefly. */
 val starting: Boolean get()=loading||!ready||!rendered
 val visibleRouteCount get()=visibleRouteIndices().size
 val visibleRouteIndex get()=visibleRouteIndices().indexOf(routeIndex).takeIf{it>=0}?:routeIndex.coerceIn(0,(routeCount-1).coerceAtLeast(0))
 val routeLabel get()=if(visibleRouteCount==0)"暂无可用线路" else "线路 ${visibleRouteIndex+1}"
 private fun visibleRouteIndices()=if(!app.prefs.hideUnavailableRoutes)current.playbackRoutes.indices.toList()else RouteHealth.availableRoutes(current.playbackRoutes).mapNotNull{r->current.playbackRoutes.indexOf(r)}
 var loading by mutableStateOf(false);private set
 var quietRecovery by mutableStateOf(false);private set
 var error by mutableStateOf("");private set
 var ready by mutableStateOf(false);private set
 var rendered by mutableStateOf(false);private set
 var tuneSerial by mutableIntStateOf(0);private set
 var aspect by mutableIntStateOf(initialAspect.coerceIn(0,ASPECT_MAX));private set
 /** Source display aspect from Media3; 0 until the first video size is known. */
 var videoAspect by mutableFloatStateOf(0f);private set
 /** Real decoded video size. Surface buffers must match it or 4K is cropped/scaled twice. */
 var videoWidth by mutableIntStateOf(0);private set
 var videoHeight by mutableIntStateOf(0);private set
 /** True once the selected video track is 4K/UHD; drives preload/probe/surface policy. */
 var uhd by mutableStateOf(false);private set
 /** 4K is still in its settle window; preload/probe stay quiet until it is stable. */
 var uhdSettled by mutableStateOf(false);private set
 /** True only during the short 4K startup window, not for the whole playback. */
 internal val uhdSettling get()=uhd&&!uhdSettled
 private var uhdSettleJob:Job?=null
 /** Remembers the chosen policy per line so other channels/routes keep their own. */
 fun chooseAspect(mode:Int){
  val value=mode.coerceIn(0,ASPECT_MAX)
  aspect=value
  app.prefs.setRouteAspect(aspectKey(current,routeIndex),value)
 }
 private fun recordVideoAspect(width:Int,height:Int,ratio:Float){
  if(width>0&&height>0){
   videoWidth=width;videoHeight=height
   videoAspect=width*ratio.coerceAtLeast(0f)/height
   uhd=isUhdVideo(width,height)
   // Real decoded size decides whether this route belongs to a 4K/8K card.
   current.playbackRoutes.getOrNull(routeIndex)?.let{app.channels.recordResolution(it,width,height)}
  }
 }
 var replay by mutableStateOf<Program?>(null);private set
 private val transferWindow=TransferRateWindow()
 private var rateSampleAt=android.os.SystemClock.elapsedRealtime()
 var bytesPerSecond by mutableLongStateOf(0);private set
 private var byteCount=0L;private var rateJob:Job?=null
 private val transfer=object:androidx.media3.datasource.TransferListener{
  override fun onTransferInitializing(s:androidx.media3.datasource.DataSource,d:androidx.media3.datasource.DataSpec,n:Boolean){}
  override fun onTransferStart(s:androidx.media3.datasource.DataSource,d:androidx.media3.datasource.DataSpec,n:Boolean){}
  override fun onBytesTransferred(s:androidx.media3.datasource.DataSource,d:androidx.media3.datasource.DataSpec,n:Boolean,b:Int){
   if(n){synchronized(this@PlaybackSession){byteCount+=b};if(firstByteAt==0L)firstByteAt=android.os.SystemClock.elapsedRealtime()}
  }
  override fun onTransferEnd(s:androidx.media3.datasource.DataSource,d:androidx.media3.datasource.DataSpec,n:Boolean){}
 }
 private val resources=context.getSystemService(Context.ACTIVITY_SERVICE) as android.app.ActivityManager
 private val sourceFactory=PlaybackSourceFactory(app,transfer){id,index,replayStart->
  current.id==id&&routeIndex==index&&replay?.start==replayStart
 }
 private val preloader=PlaybackPreloader(app,resources,preloadPool,sourceFactory,::preferredRoute)
 private val warmSlots get()=when{
  app.prefs.preloadMode==0->0
  // 4K 起播阶段先把槽位让给当前频道；稳定后仍只预热 1 个邻居，避免多路 4K
  // 同时拉流把当前频道的码率预算抢走（用户要求：能预加载，但不能影响换台）。
  uhd&&!uhdSettled->0
  uhd->1
  app.prefs.preloadMode==3->2
  else->1
 }
 private val lastGoodRoutes=mutableMapOf<String,String>()
 private fun routeKey(channel:Channel,index:Int)=channel.playbackRoutes.getOrNull(index)?.healthKey.orEmpty()
 private fun aspectKey(channel:Channel,index:Int)=channel.playbackRoutes.getOrNull(index)?.healthKey?.takeIf{it.isNotBlank()}?:"${channel.id}#$index"
 private val softwareAttempts=mutableSetOf<String>()
 private var tuneStarted=0L
 private var firstFrameMs=0L
 private var firstFrameBudgetMs=stallTimeoutMillis
 private var firstByteAt=0L
 private var readyAt=0L
 private var firstFrameAt=0L
 // Boundary between pulling and decoding: the first video sample handed to the
 // renderer, plus the decoder's own init cost reported by ExoPlayer.
 private var videoSampleAt=0L
 private var decoderInitAt=0L
 private var decoderInitMs=0L
 private var lastRebufferAt=0L
 private var peakVideoBitrate=0
 private var lastLoadMs=0L
 private var statsListener:androidx.media3.exoplayer.analytics.PlaybackStatsListener?=null
 internal val firstFrameMillis get()=firstFrameMs
 // Phases are derived in one place so they never overlap and always sum to the total.
 private val startupPhases get()=startupPhases(tuneStarted,firstByteAt,readyAt,firstFrameAt)
 internal val startupTotalMillis get()=startupPhases.totalMs
 internal val startupPrepareMillis get()=startupPhases.prepareMs
 internal val startupPacketMillis get()=startupPhases.packetMs
 internal val startupFrameMillis get()=startupPhases.frameMs
 internal val readyAtMillis get()=readyAt
 internal val firstFrameAtMillis get()=firstFrameAt
 /** Buffer ceiling the load control is actually running with. */
 internal val bufferTargetMillis get()=DataPreloadPool.PLAYBACK_MAX_BUFFER_MS
 /**
  * Share of the time since the first frame spent rebuffering. Absolute stall
  * seconds say nothing without session length: 13 s is a dead stream after
  * 20 s of playback and a blip after 20 minutes.
  */
 internal val stallRatioPct get():Double{
  val sinceFirstFrame=if(firstFrameAt<=0L)0L else (android.os.SystemClock.elapsedRealtime()-firstFrameAt).coerceAtLeast(0L)
  return stallRatioPct(playbackStats?.totalRebufferTimeMs?:0L,sinceFirstFrame)
 }
 // Same byte-to-frame window as the dialog's frame phase, split at the first
 // sample the renderer accepted. That event is unreliable on 4K (it can land at
 // or after the first frame), so fall back to the decoder-ready instant.
 private val startupBoundaryAt get()=when{
  videoSampleAt>firstByteAt&&videoSampleAt<firstFrameAt->videoSampleAt
  decoderInitAt>firstByteAt&&decoderInitAt<firstFrameAt->decoderInitAt
  else->0L
 }
 internal val startupPullMillis get()=startupTransferSplit(firstByteAt,startupBoundaryAt,firstFrameAt).first
 internal val startupDecodeMillis get()=startupTransferSplit(firstByteAt,startupBoundaryAt,firstFrameAt).second
 internal val startupDecoderInitMillis get()=decoderInitMs
 internal val peakVideoBitrateBps get()=peakVideoBitrate
 internal val lastLoadMillis get()=lastLoadMs
 internal val lastRebufferAtMillis get()=lastRebufferAt
 internal val softwareAttemptCount get()=softwareAttempts.size
 internal val softwareVideoDecoder get()=softwareDecoder
 internal val audioRetryCount get()=audioRecoveryAttempts.size
 internal val warmHitCount get()=warmHits
 /** Hits that came from a fully prepared slot; a hit without ready means no speed-up. */
 internal val warmReadyHitCount get()=warmReadyHits
 /** Live slot budget. Zero during the 4K settle window, so a hit cannot be prepared. */
 internal val warmSlotCount get()=warmSlots
 internal val playbackStats get()=statsListener?.playbackStats
 private var decoderName=""
 private var softwareDecoder=false
 private val recentFailures=java.util.ArrayDeque<String>()
 /**
  * Why the current attempt died, kept apart from the persisted route journal.
  * `player.videoFormat` is null after a decode error, so the panel would show
  * "—" everywhere; remember the renderer format so the failed spec stays visible.
  */
 internal data class FailureInfo(val code:String,val message:String,val format:Format?)
 private var failureInfo:FailureInfo?=null
 internal val lastFailure get()=failureInfo
 private fun recordFailure(code:String,message:String){
  if(recentFailures.size>=16)recentFailures.removeFirst()
  recentFailures.addLast("${current.name}[${visibleRouteIndex+1}] "+code.take(160))
  currentRoute?.let{
   RouteFailureJournal.record(routeKey(current,routeIndex),com.nexttv.core.ui.Ui.displayName(current.name),routeLabel,code,message)
  }
 }
 private fun failWithReason(code:String,message:String,serial:Int,definitive:Boolean=false){
  if(closed||serial!=tuneSerial||recovering||!foreground)return
  recordFailure(code,message)
  failed(message,serial,definitive)
 }
 private var audioDecoderName=""
 internal val videoDecoderLabel get()=decoderName
 internal val audioDecoderLabel get()=audioDecoderName
 private var audioSoftwareDecoder=false
 private var warmHits=0
 private var warmReadyHits=0
 private var warmMisses=0
 /** 4K 最近一次重缓冲后的深预热冻结时刻：链路已经吃紧，先只做浅预热。 */
 private var deepWarmBlockedUntil=0L
 fun diagnostics():String{
  val ratio=stallRatioPct
  val stall=if(ratio<0)"-" else java.lang.String.format(java.util.Locale.ROOT,"%.1f",ratio)
  return "channel=${current.name}#${current.number} route=$routeIndex video=${videoWidth}x${videoHeight} uhd=$uhd settled=$uhdSettled warmSlots=$warmSlots prepared=${preloadPool.size()} deep=${preloadPool.deepCount()} shallow=${preloadPool.shallowCount()} deepWarm=$deepWarmLabel readyIds=${preloadPool.readyIds()} confirmedWarmFailures=${preloader.confirmedFailureCount} hits=$warmHits readyHits=$warmReadyHits misses=$warmMisses burst=${burstAnchor?.number}:${burstSteps} reuse=$retargetReuses burstGapMs=$lastBurstGapMs firstFrameMs=$firstFrameMs pullMs=${startupPullMillis} decodeMs=${startupDecodeMillis} decInitMs=${startupDecoderInitMillis} bufMs=${player.totalBufferedDuration.coerceAtLeast(0)} bufTargetMs=$bufferTargetMillis stallPct=$stall softwareAttempts=${softwareAttempts.size} decoder=$decoderName software=$softwareDecoder audioDecoder=$audioDecoderName audioSoftware=$audioSoftwareDecoder pcm=${decoderPreferences.forcePcm} audioRetries=${audioRecoveryAttempts.size} failures=${recentFailures.joinToString(" | ")}"
 }
 internal fun currentFailureRecord(): RouteFailureRecord? = currentRoute?.let{RouteFailureJournal.get(routeKey(current,routeIndex))}
 internal fun recentFailureRecords(limit:Int=1): List<RouteFailureRecord> = RouteFailureJournal.recent(limit)
 fun trimMemory(){warmJob?.cancel();clearWarm();preloader.clearFailures()}
 private fun clearWarm(){preloadPool.clear()}
 private var prepareJob:Job?=null;private var warmJob:Job?=null;private var retryJob:Job?=null;private var loadingJob:Job?=null;private var timeoutJob:Job?=null;private var watchSerial=0
 // Merged zap burst: the destination the viewer asked for, plus the timer that
 // executes it once the presses stop.
 private var burstAnchor:Channel?=null;private var burstSteps=0;private var lastBurstPressAt=0L;private var lastBurstGapMs=-1L
 // A press that only retargets an in-flight tune reuses the player that is still
 // preparing, instead of releasing it and paying a fresh ExoPlayer/decoder init
 // on every press of a 4-key burst.
 private var retargetInFlight=false;private var retargetReuses=0
 private var stableJob:Job?=null
 /** True while playback is parked because no usable network is available. */
 var waitingForNetwork by mutableStateOf(false);private set
 private var networkLost=false
 private val network=PlaybackNetwork(context)
 private fun offline()=network.offline
 private val networkCallback=network.callback(
  onLost={scope.launch{networkLost=true}},
  onAvailable={scope.launch{networkAvailable()}},
 )
 private fun networkAvailable(){
  if(closed||offline())return
  val wasLost=networkLost
  networkLost=false
  if(waitingForNetwork)resumeAfterNetworkWait()
  else if(wasLost&&foreground&&error.isNotBlank()){
   pendingPosition=if(replay!=null)resumePosition else null
   restartCurrentRoute()
  }
 }
 private fun resumeAfterNetworkWait(){
  if(closed||!foreground||!waitingForNetwork||offline())return
  waitingForNetwork=false
  restartCurrentRoute()
 }
 private fun restartCurrentRoute(autoplay:Boolean=requestedAutoplay){
  exhausted.clear();recoveryBudget.reset();videoFailedRoutes.clear()
  resetAutoHopWindow()
  recovery.reset(routeIndex);replayRecovery.reset(replayRoutes().indexOf(routeIndex))
  attempt(current,routeIndex,autoplay)
 }
 private fun resetAutoHopWindow(){autoChannelHops=0;softChannelHops=0;quietRecovery=false}
 private fun waitForNetwork(){
  if(waitingForNetwork)return
  waitingForNetwork=true
  tuneSerial++
  prepareJob?.cancel();timeoutJob?.cancel();loadingJob?.cancel();stableJob?.cancel();warmJob?.cancel()
  recoveryBudget.pause()
  loading=false;ready=false;rendered=false;surfaceHasFrame=false
  recordFailure("NETWORK_DISCONNECTED","网络已断开")
  error="网络已断开，正在等待网络恢复…"
  activePlayer?.stop()
  clearWarm();preloadPool.releaseBorrowed();preloader.clearFailures()
 }
 private var direction=1;private var closed=false;private var recovering=false
 private var autoChannelHops=0;private var softChannelHops=0
 /** Last time the viewer asked for another channel themselves. */
 private var lastManualZapAt=0L
 private var foreground=true;private var resumeMain=false;private var resumePosition=0L;private var pendingPosition:Long?=null
 private val recovery get()=playbackRecovery.liveRoutes
 private val replayRecovery get()=playbackRecovery.replayRoutes
 private fun replayRoutes()=current.playbackRoutes.indices.filter{replay?.let{p->replayAddress(current.playbackRoutes[it],p,System.currentTimeMillis())!=null}==true}
 private val exhausted get()=playbackRecovery.exhausted
 private fun decoderKey(channel:Channel=current,index:Int=routeIndex)=channel.id+":"+routeKey(channel,index)+":"+(replay?.start?:0)
 private fun makePlayer():ExoPlayer {
  val historyRoute=if(decoderContext.isBlank())null else routeKey(current,routeIndex)
  val selector=androidx.media3.exoplayer.trackselection.DefaultTrackSelector(context)
  val displayLimit=videoDisplayLimit(context)
  // Adapt to what the TV and its decoders can actually show. Do not hard-code
  // 1080p: a 4K panel must be allowed to select its 4K variant, and a 1080p
  // panel naturally selects 1080p because that is its highest display mode.
  val parameters=selector.buildUponParameters()
   .setMaxVideoSize(displayLimit.width,displayLimit.height)
   .setMaxVideoFrameRate(displayLimit.maxFrameRate)
   .setMaxVideoBitrate(Int.MAX_VALUE)
   .setExceedVideoConstraintsIfNecessary(true)
  selector.setParameters(parameters)
  return ExoPlayer.Builder(context,DecoderCompatibility.renderers(context,decoderPreferences.copy(discouragedVideoNames=historyRoute?.let{decoderHistory.discouraged(it)}?:emptySet()),onEmulator=onEmulator){mime->historyRoute?.let{decoderHistory.preferred(it,mime)}}).setTrackSelector(selector)
   .setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(),true)
   .setHandleAudioBecomingNoisy(true).setPlaybackLooper(preloadPool.looper).setLoadControl(preloadPool.playbackLoadControl).build()
 }
 private fun retryDecoder(preferences:DecoderPreferences){
  val autoplay=player.playWhenReady
  decoderPreferences=preferences;pendingPosition=if(replay!=null)player.currentPosition.coerceAtLeast(0)else null
  attempt(current,routeIndex,autoplay);if(!autoplay){timeoutJob?.cancel();recoveryBudget.pause()}
 }
 private fun trySoftwareVideo(format:Format):Boolean {
  val key=decoderKey()
  if(recoveryBudget.remaining(stallTimeoutMillis)<=0||manualDecoderMode!="auto"||softwareDecoder||decoderPreferences.videoSoftwareMime!=null||key in softwareAttempts)return false
  // Same gate the renderer uses. On an emulator the only decoder is software,
  // so a 4K tune that failed its first frame would otherwise have no recovery
  // path at all. Real devices still require the 1080p budget.
  val budget=onEmulator||softwareVideoBudget(format.sampleMimeType,format.width,format.height,format.frameRate,resources.memoryClass,Runtime.getRuntime().availableProcessors(),format.drmInitData!=null||format.cryptoType!=C.CRYPTO_TYPE_NONE)
  if(!budget||!DecoderCompatibility.softwareSupports(context,format,allowEmulatorRelaxation=onEmulator))return false
  softwareAttempts.add(key);retryDecoder(decoderPreferences.copy(videoSoftwareMime=format.sampleMimeType));return true
 }
 private fun tryDecoderRecovery(error:PlaybackException):Boolean {
  if(closed||!foreground||recovering||offline())return false
  recoveryBudget.enter(current.id)
  val format=(error as? ExoPlaybackException)?.rendererFormat?:return false
  val mime=format.sampleMimeType?:return false
  val decode=error.errorCode in setOf(PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,PlaybackException.ERROR_CODE_DECODER_QUERY_FAILED,PlaybackException.ERROR_CODE_DECODING_FAILED,PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES,PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED)
  if(mime.startsWith("video/")&&decode){
   decoderHistory.failure(routeKey(current,routeIndex),decoderName);videoFailedRoutes+=routeIndex
   val eligible=if(replay!=null)replayRoutes()else current.playbackRoutes.indices.toList()
   if(eligible.any{it !in videoFailedRoutes})return false
   return trySoftwareVideo(format)
  }
  if(!mime.startsWith("audio/"))return false
  val output=error.errorCode==PlaybackException.ERROR_CODE_AUDIO_TRACK_INIT_FAILED||error.errorCode==PlaybackException.ERROR_CODE_AUDIO_TRACK_WRITE_FAILED
  if(!decode&&!output)return false
  return tryAudioDecoder(format,output)
 }
 private fun tryAudioDecoder(format:Format,output:Boolean):Boolean {
  if(recoveryBudget.remaining(stallTimeoutMillis)<=0||format.drmInitData!=null||format.cryptoType!=C.CRYPTO_TYPE_NONE)return false
  val mime=format.sampleMimeType?:return false
  val key=decoderKey()
  if(output&&!decoderPreferences.forcePcm&&audioRecoveryAttempts.add(key+":pcm")){retryDecoder(decoderPreferences.copy(forcePcm=true));return true}
  if(mime in setOf("audio/mpeg-L1","audio/mpeg-L2")&&!decoderPreferences.preferMp2Software&&audioRecoveryAttempts.add(key+":mp2")){retryDecoder(decoderPreferences.copy(preferMp2Software=true));return true}
  if(!audioSoftwareDecoder&&decoderPreferences.audioSoftwareMime==null&&DecoderCompatibility.softwareSupports(context,format)&&audioRecoveryAttempts.add(key+":software")){retryDecoder(decoderPreferences.copy(audioSoftwareMime=mime));return true}
  return false
 }

 private fun listen(target:ExoPlayer,serial:Int)=object:Player.Listener {
  private fun valid()=target===player&&!closed&&serial==tuneSerial
  override fun onPlaybackStateChanged(state:Int){if(!valid())return;ready=state==Player.STATE_READY
   if(ready&&readyAt==0L)readyAt=android.os.SystemClock.elapsedRealtime()
   if(ready){if(rendered){timeoutJob?.cancel();recoveryBudget.pause()};loadingJob?.cancel();loading=false
   // 自愈（切换解码器/换线路/静默重试）成功时 recovery 标记还挂着，旧逻辑因此
   // 不清理 error，红字横幅会一直叠在已经恢复的画面上面。只要本播放器真正
   // 出过画，就没有可报错的状态了。
   if(rendered&&!waitingForNetwork){error="";recovering=false
   } else if(!recovering&&target.playWhenReady)error=""}
   if(state==Player.STATE_BUFFERING){if(rendered&&target.playWhenReady)lastRebufferAt=android.os.SystemClock.elapsedRealtime();stableJob?.cancel();if(uhd){uhdSettled=false;uhdSettleJob?.cancel();warmJob?.cancel();clearWarm();if(rendered)deepWarmBlockedUntil=PreloadDeepPolicy.backoffUntil(android.os.SystemClock.elapsedRealtime())};if(warmJob?.isActive==true){warmJob?.cancel();clearWarm()};if(foreground&&target.playWhenReady)watch(serial)}
   if(ready&&rendered){stableJob?.cancel();stableJob=scope.launch{delay(30000);if(valid()&&target.isPlaying){exhausted.clear();recoveryBudget.reset();videoFailedRoutes.clear();resetAutoHopWindow();recovery.reset(routeIndex);replayRecovery.reset(replayRoutes().indexOf(routeIndex))}};if(foreground&&replay==null&&warmJob?.isActive!=true)warmJob=scope.launch{delay(150);warm()}}
   if(state==Player.STATE_ENDED){
    // A normal end of a live feed is not a route failure. Recording it here
    // repeatedly poisoned recentFailures/RouteFailureJournal even after the
    // first frame had cleared them. Keep the last frame and state the fact.
    if(replay!=null)returnLive()else{
     ready=false;rendered=false;loading=false
     error="直播流已结束"
     timeoutJob?.cancel();loadingJob?.cancel();recoveryBudget.pause()
     // Auto-hop as before, but without recording a route failure. A normal
     // end of a live edge is not evidence that the route is unhealthy.
     failed("直播流已结束",serial,false)
    }
   }
  }
  override fun onRenderedFirstFrame(){if(!valid())return;rendered=true;activePainted=true;error="";recovering=false;if(zapTarget?.id==current.id)zapTarget=null;failureInfo=null;surfaceHasFrame=true;recordVideoAspect(target.videoSize.width,target.videoSize.height,target.videoSize.pixelWidthHeightRatio);quietRecovery=false;currentRoute?.let(RouteHealth::markPlaybackSuccess);RouteFailureJournal.clear(routeKey(current,routeIndex));recentFailures.clear();recoveryBudget.pause();lastVideoFormat=target.videoFormat;target.videoFormat?.let{decoderHistory.success(routeKey(current,routeIndex),it.sampleMimeType.orEmpty(),decoderName)};lastGoodRoutes[current.id]=routeKey(current,routeIndex);preloadPool.releaseBorrowed();val frameNow=android.os.SystemClock.elapsedRealtime();firstFrameAt=frameNow;firstFrameMs=frameNow-tuneStarted;timeoutJob?.cancel();loadingJob?.cancel();loading=false;stableJob?.cancel();stableJob=scope.launch{delay(30000);if(valid()&&target.isPlaying){exhausted.clear();recoveryBudget.reset();videoFailedRoutes.clear();resetAutoHopWindow();recovery.reset(routeIndex);replayRecovery.reset(replayRoutes().indexOf(routeIndex))}};warmJob?.cancel()
   if(uhd){
    uhdSettled=false;uhdSettleJob?.cancel();clearWarm()
    uhdSettleJob=scope.launch{
     delay(UHD_SETTLE_MS)
     if(valid()&&uhd&&rendered&&foreground&&target.isPlaying){
      uhdSettled=true
      if(replay==null)warmJob=scope.launch{warm()}
     }
    }
   }else{
    uhdSettleJob?.cancel();uhdSettled=false
    warmJob=scope.launch{delay(150);warm()}
   }
  }
  override fun onVideoSizeChanged(videoSize:VideoSize){if(valid())recordVideoAspect(videoSize.width,videoSize.height,videoSize.pixelWidthHeightRatio)}
  override fun onPlayWhenReadyChanged(playWhenReady:Boolean,reason:Int){if(!valid())return
   if(!playWhenReady){timeoutJob?.cancel();recoveryBudget.pause()}
   else if(foreground&&(!ready||!rendered)){recoveryBudget.enter(current.id);watch(serial)}
  }
  override fun onTracksChanged(tracks:Tracks){if(valid()){
   if(foreground&&!recovering&&!offline()){
    val video=unsupportedTrackFormat(tracks,C.TRACK_TYPE_VIDEO)
    if(video!=null){videoFailedRoutes+=routeIndex;if(!((if(replay!=null)replayRoutes()else current.playbackRoutes.indices.toList()).all{it in videoFailedRoutes}&&trySoftwareVideo(video))){failWithReason("UNSUPPORTED_VIDEO "+video.sampleMimeType,"当前设备暂无可用视频解码器",serial,true)};return}
    unsupportedAudioFormat(tracks)?.let{format->if(!tryAudioDecoder(format,false)){failWithReason("UNSUPPORTED_AUDIO "+format.sampleMimeType,"当前设备暂无可用音轨解码器",serial,true)}}
   }
   if(foreground&&!recovering&&!rendered)watch(serial)
  }}
  override fun onPlayerError(e:PlaybackException){if(valid()){
   val http=generateSequence<Throwable>(e){it.cause}.take(8).filterIsInstance<androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException>().firstOrNull()?.responseCode
   val message=playbackFailureMessage(e,e.errorCode)
   recordFailure(e.errorCodeName+(http?.let{" HTTP $it"}?:""),message)
   val format=(e as? ExoPlaybackException)?.rendererFormat?:lastVideoFormat
   failureInfo=FailureInfo(e.errorCodeName,message,format)
   val definitive=isDefinitiveRouteFailure(e)
   if(!tryDecoderRecovery(e))failed(message,serial,definitive)
  }}
 }
 init{
  network.register(networkCallback)
  active=this
  app.channels.onChannelsChanged={scope.launch{updateChannelRoutes()}}
  tune(initial)
  rateJob=scope.launch{while(isActive){delay(1000);bytesPerSecond=synchronized(this@PlaybackSession){val now=android.os.SystemClock.elapsedRealtime();val b=byteCount;byteCount=0;val rate=transferWindow.add(b,now-rateSampleAt);rateSampleAt=now;rate}}}
 }
 private fun updateChannelRoutes(){
  if(closed)return
  val route=current.playbackRoutes.getOrNull(routeIndex)
  val channels=app.channels.channels
  fun routeIndexIn(channel:Channel)=channel.playbackRoutes.indexOfFirst { it.url==route?.url && it.sourceId==route?.sourceId }
  val sameChannel=channels.firstOrNull{it.id==current.id}
  val withCurrentRoute=sameChannel?.takeIf{routeIndexIn(it)>=0}
   ?:channels.firstOrNull{channel->channel.playbackRoutes.any{it.originalId==route?.originalId}&&routeIndexIn(channel)>=0}
  val previousIds=current.playbackRoutes.mapTo(hashSetOf()){it.originalId}
  val updated=sameChannel ?: channels.firstOrNull { channel ->
   channel.id in previousIds || channel.playbackRoutes.any { it.originalId in previousIds }
  }
  if(withCurrentRoute!=null){
   val index=routeIndexIn(withCurrentRoute)
   val routesChanged=current.playbackRoutes!=withCurrentRoute.playbackRoutes
   val activeRouteChanged=current.id!=withCurrentRoute.id||index!=routeIndex||
    withCurrentRoute.playbackRoutes[index]!=route
   current=withCurrentRoute;routeIndex=index
   if(routesChanged){
    warmJob?.cancel();clearWarm()
    if(activeRouteChanged||(recovering&&retryJob?.isActive==true)){
     val autoplay=if(waitingForNetwork)requestedAutoplay else if(foreground)player.playWhenReady else resumeMain
     if(replay!=null&&!waitingForNetwork)pendingPosition=player.currentPosition
     restartCurrentRoute(autoplay)
     return
    }
    videoFailedRoutes.clear()
    recovery.reset(index)
    replayRecovery.reset(replayRoutes().indexOf(index))
    if(rendered&&foreground)warmJob=scope.launch{warm()}
   }
  }else if(updated!=null)tune(updated)
  else if(route!=null&&app.channels.sources.none{it.id==route.sourceId&&it.enabled}){
   clearWarm()
   val next=channels.firstOrNull()
   if(next!=null)tune(next)
   else{retryJob?.cancel();prepareJob?.cancel();timeoutJob?.cancel();player.stop();error="没有已启用的频道"}
  }
 }
 private fun watch(serial:Int){
  if(closed||serial!=tuneSerial||!foreground)return
  if(rendered){recoveryBudget.reset();return}
  if(timeoutJob?.isActive==true&&watchSerial==serial)return
  timeoutJob?.cancel()
  watchSerial=serial
  recoveryBudget.enter(current.id)
  timeoutJob=scope.launch{
   val started=android.os.SystemClock.elapsedRealtime()
   var lastDataAt=started
   var lastBytes=synchronized(this@PlaybackSession){byteCount}
   while(isActive&&!closed&&serial==tuneSerial&&foreground){
    val target=activePlayer?:return@launch
    if((ready&&rendered)||!target.playWhenReady)return@launch
    if(ready&&runCatching{target.currentTracks.groups.none{it.type==C.TRACK_TYPE_VIDEO}}.getOrDefault(false))return@launch
    delay(500)
    if(!isActive||closed||serial!=tuneSerial||!foreground)return@launch
    val now=android.os.SystemClock.elapsedRealtime()
    val bytes=synchronized(this@PlaybackSession){byteCount}
    if(bytes>lastBytes){lastBytes=bytes;lastDataAt=now}
    if(runCatching{target.bufferedPosition>0}.getOrDefault(false))lastDataAt=now
    val failure=FirstFrameWatchdogPolicy.failure(now-started,now-lastDataAt,firstFrameBudgetMs)
    if(failure!=null){failWithReason(failure.code,failure.message,serial);return@launch}
   }
  }
 }
 fun applyPreloadSetting(){warmJob?.cancel();clearWarm();preloader.clearFailures();warmJob=scope.launch{warm()}}
 fun playReplay(channel:Channel,program:Program):Boolean{recoveryBudget.reset();videoFailedRoutes.clear();resetAutoHopWindow();val i=preferredReplayRoute(channel,program,System.currentTimeMillis());if(i<0)return false;resumePosition=0;pendingPosition=null;replay=program;current=channel;replayRecovery.reset(replayRoutes().indexOf(i));exhausted.clear();recovery.reset(i);attempt(channel,i);return true}
 fun returnLive(){replay=null;tune(current)}
 fun tune(channel:Channel){cancelZapBurst();retargetInFlight=false;direction=1;lastManualZapAt=android.os.SystemClock.elapsedRealtime();tuneChannel(channel)}
 private fun tuneChannel(channel:Channel){if(closed)return;recoveryBudget.reset();videoFailedRoutes.clear();resetAutoHopWindow();recovering=false;quietRecovery=false
  // A tune started while the network is gone must not erase the "waiting for
  // network" card: that cleared the only explanation and left a black screen.
  if(!(offline()||networkLost))error="";if(channel.id!=current.id){manualDecoderMode="auto";manualDecoderMime=null;lastVideoFormat=null;deepWarmBlockedUntil=0L};recentFailures.clear();if(channel.id!=current.id){softwareAttempts.clear();audioRecoveryAttempts.clear()};replay=null;pendingPosition=null;resumePosition=0;exhausted.clear()
  val index=preferredRoute(channel)
  recovery.reset(index);attempt(channel,index)
 }
 private fun preferredRoute(channel:Channel):Int {
  val available=if(app.prefs.hideUnavailableRoutes)channel.playbackRoutes.indices.filter{RouteHealth.isAvailable(channel.playbackRoutes[it])}else channel.playbackRoutes.indices.toList()
  if(available.isEmpty())return 0
  return preloadPool.routeIndex(channel.id)?.takeIf{it in available}
   ?:available.firstOrNull{routeKey(channel,it)==lastGoodRoutes[channel.id]}
   ?:available.firstOrNull{decoderHistory.hasSuccess(routeKey(channel,it))}
   ?:available.first()
 }
 fun chooseRoute(index:Int):Boolean{
  if(index !in current.playbackRoutes.indices||index==routeIndex)return false
  recoveryBudget.reset();videoFailedRoutes.clear();resetAutoHopWindow()
  if(replay!=null&&replayAddress(current.playbackRoutes[index],replay!!,System.currentTimeMillis())==null)return false
  if(replay!=null){pendingPosition=player.currentPosition.coerceAtLeast(0);replayRecovery.reset(replayRoutes().indexOf(index))};exhausted.clear();recovery.reset(index);attempt(current,index);return true
 }
 fun switchRoute(delta:Int):Boolean{
  val visible=visibleRouteIndices()
  if(visible.size<2)return false
  val start=visible.indexOf(routeIndex).takeIf{it>=0}?:if(delta<0)visible.lastIndex else 0
  for(step in 1 until visible.size){
   val next=visible[(start+delta*step+visible.size*step)%visible.size]
   if(replay==null||replayAddress(current.playbackRoutes[next],replay!!,System.currentTimeMillis())!=null)return chooseRoute(next)
  }
  return false
 }
 private fun attempt(channel:Channel,index:Int,autoplay:Boolean=true){
  if(closed)return
  retuneJob?.cancel();requestedAutoplay=autoplay
  timeoutJob?.cancel();retryJob?.cancel();prepareJob?.cancel();stableJob?.cancel()
  val routeChanged=current.id!=channel.id||routeIndex!=index
  // Must be read before anything below clears `rendered`: only a tune that has
  // not painted yet may be retargeted in place.
  //
  // A held key needs the same ExoPlayer handed the next stream: rebuilding a
  // player per step costs a decoder + surface + audio track every time and the
  // picture never catches up with the OSD. Reuse is limited to tunes that have
  // not painted yet, so the media-source swap can never land on a decoder that
  // is already presenting (that was the MediaCodec 0xe / 「不支持该媒体或清单格式」
  // path), and a run only commits once the keys have been quiet for
  // [ZapBurstPolicy.SETTLE_MILLIS].
  val reuseEligible=retargetInFlight&&activePlayer!=null&&!rendered
  // 保留画面的双层交接必须让旧播放器活着：PixelCopy 位图只是非 4K 路径的
  // 兜底，4K 上 PixelCopy 读不到 HLG 层（返回纯黑）所以 beforeRetune 为 null。
  // 以前 retained 只看位图，4K 换台时 keepOld=false，旧播放器被立即 release，
  // 旧 SurfaceView 解绑后刷成黑底——这就是「4K 切出必现黑」的直接原因。
  // 现在只要「换台保留画面」开着且旧层真的出过画，就只 pause 不 release。
  val retained=surfaceHasFrame&&(beforeRetune!=null||app.prefs.keepLastFrame)
  // Software HEVC/AV1 needs far longer than a hardware decoder to paint 4K. The
  // short budget killed the exact attempt the viewer asked for and then hopped.
  // The emulator has no hardware decoder, so every tune there is slow by nature;
  // `uhd` cannot be used here because it is reset below per route change.
  val slowDecoder=softwareDecoder||manualDecoderMode=="software"||onEmulator
  firstFrameBudgetMs=FirstFrameWatchdogPolicy.budgetMillis(retained,slowDecoder,stallTimeoutMillis)
  current=channel;routeIndex=index;aspect=app.prefs.routeAspect(aspectKey(channel,index));uhdSettleJob?.cancel();uhdSettled=false
  if(routeChanged){ready=false;rendered=false;videoWidth=0;videoHeight=0;videoAspect=0f;uhd=false}
  tuneSerial++
  if(beforeRetune!=null&&foreground){
   rendered=false
   retuneJob=scope.launch(start=CoroutineStart.UNDISPATCHED){beforeRetune?.invoke();ensureActive();if(!closed&&foreground)attemptPrepared(channel,index,autoplay,retained,reuseEligible)}
  }else attemptPrepared(channel,index,autoplay,false,reuseEligible)
 }
 private fun attemptPrepared(channel:Channel,index:Int,autoplay:Boolean=true,keepOld:Boolean=false,reuseEligible:Boolean=false){
  if(closed)return
  if(!foreground){current=channel;routeIndex=index;return}
  if(offline()||networkLost){
   if(activePlayer==null)activePlayer=makePlayer()
   if(replay!=null&&pendingPosition==null)pendingPosition=resumePosition
   waitForNetwork()
   return
  }
  waitingForNetwork=false
  recoveryBudget.enter(channel.id)
  val nextDecoderContext=decoderKey(channel,index)
  if(nextDecoderContext!=decoderContext){decoderContext=nextDecoderContext;decoderPreferences=modePreferences()}
  stableJob?.cancel();retryJob?.cancel();prepareJob?.cancel();warmJob?.cancel();loadingJob?.cancel();timeoutJob?.cancel();recovering=false
  synchronized(this){byteCount=0;transferWindow.clear();rateSampleAt=android.os.SystemClock.elapsedRealtime()};bytesPerSecond=0
  current=channel;routeIndex=index;app.prefs.lastChannelId=channel.playbackRoutes.getOrNull(index)?.originalId?:channel.id;error="";ready=false;rendered=false;loading=false
  val serial=tuneSerial
  tuneStarted=android.os.SystemClock.elapsedRealtime();firstFrameMs=0;failureInfo=null;firstByteAt=0;readyAt=0;firstFrameAt=0;videoSampleAt=0;decoderInitAt=0;decoderInitMs=0;lastRebufferAt=0;peakVideoBitrate=0;lastLoadMs=0;statsListener=null
  val old=activePlayer
  val activePaintedBefore=activePainted
  // Burst retarget: the outgoing tune has not produced a frame yet, so nothing
  // is on screen from it. Keep that player and hand it the new media source;
  // rebuilding it for every press cost a player + audio-track + surface re-init
  // and was most of the extra landing latency of a burst.
  val reuse=reuseEligible&&retargetInFlight&&old!=null
  retargetInFlight=false
  val cached=if(replay==null&&decoderPreferences.defaultSelection)preloadPool.take(channel.id,index)else null
  val target=if(reuse){retargetReuses++;checkNotNull(old)} else makePlayer()
  activePlayer=target;surfaceHasFrame=false;activePainted=false
  if(cached!=null){warmHits++;if(cached.ready)warmReadyHits++}else warmMisses++
  clearWarm()
  preloadPool.releaseBorrowed();decoderName="";softwareDecoder=false;audioDecoderName="";audioSoftwareDecoder=false
  // 保留画面的双层交接：旧播放器一旦 release 就会从旧 SurfaceView 上解绑，
  // 部分电视（TCL/海信）解绑后那一层直接刷成黑底——这就是换台仍会闪黑的根因。
  // 保留路径下只把旧播放器静音停住，等新层真正出画、旧层被释放时再由画面层释放。
  // Only a player that has painted is worth keeping alive: it owns the frame the
  // viewer is still looking at. A player from an earlier burst step that never
  // painted is dead weight - under a held key these stacked up faster than the
  // decoders could be recycled (MediaCodec 0xe / "codec in use"), so release it
  // immediately instead of pausing it.
  if(reuse){/* 同一个实例继续用：既不 pause 也不 release */}
  else if(keepOld&&old!=null&&activePaintedBefore){runCatching{old.pause()}}else old?.release()
  val playbackStats=androidx.media3.exoplayer.analytics.PlaybackStatsListener(false){_,_->};statsListener=playbackStats;target.addAnalyticsListener(playbackStats)
  target.addAnalyticsListener(object:androidx.media3.exoplayer.analytics.AnalyticsListener {
   override fun onAudioDecoderInitialized(eventTime:androidx.media3.exoplayer.analytics.AnalyticsListener.EventTime,name:String,initializedTimestampMs:Long,initializationDurationMs:Long){
    if(target!==player||serial!=tuneSerial)return
    audioDecoderName=name
    audioSoftwareDecoder=name=="Mp2Decoder"||knownSoftwareDecoder(name,false)||target.audioFormat?.sampleMimeType?.let{mime->runCatching{androidx.media3.exoplayer.mediacodec.MediaCodecUtil.getDecoderInfos(mime,false,false).firstOrNull{it.name==name}?.softwareOnly}.getOrNull()}==true
   }
   override fun onVideoDecoderInitialized(eventTime:androidx.media3.exoplayer.analytics.AnalyticsListener.EventTime,name:String,initializedTimestampMs:Long,initializationDurationMs:Long){
    if(target!==player||serial!=tuneSerial)return
    if(decoderInitAt==0L){decoderInitAt=android.os.SystemClock.elapsedRealtime();decoderInitMs=initializationDurationMs.coerceAtLeast(0L)}
    decoderName=name
    softwareDecoder=knownSoftwareDecoder(name,false)||target.videoFormat?.sampleMimeType?.let{mime->runCatching{androidx.media3.exoplayer.mediacodec.MediaCodecUtil.getDecoderInfos(mime,false,false).firstOrNull{it.name==name}?.softwareOnly}.getOrNull()}?:name.startsWith("c2.android.")||name.startsWith("OMX.google.")
   }
   override fun onLoadCompleted(eventTime:androidx.media3.exoplayer.analytics.AnalyticsListener.EventTime,loadEventInfo:androidx.media3.exoplayer.source.LoadEventInfo,mediaLoadData:androidx.media3.exoplayer.source.MediaLoadData){
    if(target!==player||serial!=tuneSerial)return
    lastLoadMs=loadEventInfo.loadDurationMs
   }
   override fun onDownstreamFormatChanged(eventTime:androidx.media3.exoplayer.analytics.AnalyticsListener.EventTime,mediaLoadData:androidx.media3.exoplayer.source.MediaLoadData){
    if(target!==player||serial!=tuneSerial)return
    if(mediaLoadData.trackType==androidx.media3.common.C.TRACK_TYPE_VIDEO){
     if(videoSampleAt==0L&&!rendered)videoSampleAt=android.os.SystemClock.elapsedRealtime()
     mediaLoadData.trackFormat?.bitrate?.let{rate->if(rate>0)peakVideoBitrate=maxOf(peakVideoBitrate,rate)}
    }
   }
  })
  target.addListener(listen(target,serial));target.volume=1f;target.playWhenReady=foreground&&autoplay
  loadingJob=scope.launch{delay(500);if(serial==tuneSerial&&!ready)loading=true}
  watch(serial)
  if(cached!=null){preloadPool.adopt(cached);target.setMediaSource(cached.source);target.prepare();target.playWhenReady=foreground&&autoplay;return}
  prepareJob=scope.launch{
   try{val media=sourceFactory.create(channel,index,replay);ensureActive();if(serial==tuneSerial&&!closed){val position=pendingPosition;pendingPosition=null;if(position!=null)target.setMediaSource(media,position)else target.setMediaSource(media);target.prepare();target.playWhenReady=foreground&&autoplay}}
   catch(e:CancellationException){throw e}catch(e:Exception){failWithReason(e.javaClass.simpleName,playbackFailureMessage(e),serial,isDefinitiveRouteFailure(e))}
  }
 }
 private fun failed(message:String,serial:Int,definitive:Boolean=false){
  if(closed||serial!=tuneSerial||recovering||!foreground)return
  // While the viewer is still holding a direction key, a failed intermediate
  // tune is not an error to report: the burst will retarget in a few hundred
  // milliseconds. Surfacing 「不支持该媒体或清单格式」 here was the red card
  // that appeared during fast zapping. Re-check once the burst window closes so
  // a real failure is still shown if no further press arrives.
  val sincePress=android.os.SystemClock.elapsedRealtime()-lastBurstPressAt
  if(burstAnchor!=null&&lastBurstPressAt>0L&&sincePress<ZapBurstPolicy.BURST_HOLD_MILLIS){
   retryJob?.cancel()
   retryJob=scope.launch{
    delay(ZapBurstPolicy.BURST_HOLD_MILLIS-sincePress+80L)
    if(closed||serial!=tuneSerial||!foreground)return@launch
    failed(message,serial,definitive)
   }
   return
  }
  // Both the player callback and the prepare/resolve exception path converge
  // here. Mark the route that actually failed before the retry job advances
  // current/routeIndex; otherwise the 404 card stays visible until the next
  // five-minute idle sweep.
  if(definitive)currentRoute?.let(RouteHealth::markPlaybackDefinitiveFailure)
  if(offline()||networkLost){
   if(replay!=null)pendingPosition=pendingPosition?:player.currentPosition.coerceAtLeast(resumePosition)
   waitForNetwork()
   return
  }
  stableJob?.cancel();recoveryBudget.enter(current.id)
  if(replay!=null){
   recovering=true;quietRecovery=true;loadingJob?.cancel();timeoutJob?.cancel();loading=false
   resumePosition=player.currentPosition.coerceAtLeast(resumePosition);pendingPosition=resumePosition
   val eligible=replayRoutes();val next=if(recoveryBudget.remaining(stallTimeoutMillis)<=0)null else replayRecovery.next(eligible.size,eligible.indexOf(routeIndex))?.let{eligible[it]}
   if(next==null){quietRecovery=false;error="回放暂不可用，可在快捷菜单中返回直播\n$message";return}
   val retry=next;retryJob=scope.launch{delay(1000);if(!closed&&serial==tuneSerial&&foreground){if(offline()||networkLost)waitForNetwork()else attempt(current,retry)}};return
  }
  recovering=true;quietRecovery=true;ready=false;loadingJob?.cancel();timeoutJob?.cancel();loading=false
  var nextRoute=if(recoveryBudget.remaining(stallTimeoutMillis)<=0)null else recovery.next(routeCount,routeIndex)
  while(nextRoute!=null&&!RouteHealth.isAvailable(current.playbackRoutes[nextRoute]))nextRoute=recovery.next(routeCount,nextRoute)
  val channel=current
  var searchPaused=false
  // Auto-hop is for an idle viewer stuck on a dead channel. While the viewer is
  // pressing next/prev, hopping as well is what made a quick zap run through
  // several channels on its own.
  val browsing=!AutoRecoveryPolicy.settledAfterManualZap(android.os.SystemClock.elapsedRealtime(),lastManualZapAt)
  val nextChannel=if(nextRoute==null&&!browsing){
   exhausted+=channel.id
   val hide=app.prefs.hideUnavailableRoutes
   // Keep the failing channel at its original position. Appending it to the
   // visible list put it last, so a forward search had no candidate after it.
   val ordered=app.channels.displayChannels
   if(!AutoRecoveryPolicy.canHop(autoChannelHops,softChannelHops,definitive,ordered.size)){
    // A large lineup is capped for safety. Only claim "no channels" when the
    // whole visible list was actually exhausted; otherwise say we paused.
    searchPaused=AutoRecoveryPolicy.searchPaused(autoChannelHops,ordered.size)
    null
   } else {
    val nearby=fallbackCandidates(channel,ordered)
    val healthy=nearby.filter{it.id!=channel.id && it.id !in exhausted &&
      (!hide || RouteHealth.isChannelAvailable(it))}
    // A warm-up failure is only a hint. It must never suppress the last
    // visibly healthy neighbour, otherwise a stale preload result turns a
    // recoverable 404 into "no channels available" without any HTTP attempt.
    val next=healthy.firstOrNull{!preloader.confirmedUnavailable(it)}?:healthy.firstOrNull()
    android.util.Log.w("NextTVSwitch","dir=$direction size=${ordered.size} cur=${channel.name}#${channel.number} all=${app.channels.channels.size} hidden=${app.channels.hiddenGroupChannels.size} exhausted=${exhausted.size} soft=$softChannelHops auto=$autoChannelHops definitive=$definitive candidates=${nearby.size} healthy=${healthy.size} warmBlocked=${healthy.count(preloader::confirmedUnavailable)} chosen=${next?.name}")
    next
   }
  }else null
  if(nextChannel!=null){if(definitive)autoChannelHops++ else softChannelHops++}
  if(nextRoute==null&&nextChannel==null){
   quietRecovery=false;player.pause()
   val reason=message.ifBlank{"频道暂不可用"}
   error=when{
    browsing->"$reason\n刚刚手动换台，未自动跳台"
    searchPaused->"自动切换已暂停，可稍后重试\n$reason"
    else->"$reason\n暂无可用频道"
   }
   return
  }
  retryJob=scope.launch{
   delay(if(nextRoute!=null&&routeCount==1)1000 else 300)
   if(closed||serial!=tuneSerial||!foreground)return@launch
   if(offline()||networkLost){waitForNetwork();return@launch}
   if(nextRoute!=null)attempt(channel,nextRoute)
   else {recoveryBudget.reset();videoFailedRoutes.clear();manualDecoderMode="auto";manualDecoderMime=null;lastVideoFormat=null;val target=nextChannel!!;val index=preferredRoute(target);recovery.reset(index);attempt(target,index)}
  }
 }
 fun seekReplay(position:Long){if(replay==null)return;val duration=player.duration.takeIf{it>0}?:((replay!!.stop-replay!!.start).coerceAtLeast(1));player.seekTo(position.coerceIn(0,(duration-1000).coerceAtLeast(0)));resumePosition=player.currentPosition}
 private fun fallbackCandidates(channel:Channel,ordered:List<Channel>):List<Channel>{
  if(ordered.isEmpty())return emptyList()
  val all=app.channels.channels
  if(all.any{it.id==channel.id}){
   val ids=ChannelSwitchPolicy.directionalIds(all.map{it.id},ordered.map{it.id},channel.id,direction)
   return ids.mapNotNull{id->ordered.firstOrNull{it.id==id}}
  }
  // Last-resort for a channel removed by a source refresh: walk the visible list
  // by its original channel number, still honouring the current direction.
  return if(direction>0){
   ordered.filter{it.id!=channel.id && it.number>channel.number}
  }else{
   ordered.filter{it.id!=channel.id && it.number<channel.number}.asReversed()
  }
 }
 fun zap(delta:Int) {
  if(closed||delta==0)return
  val channels=app.channels.displayChannels
  if(channels.isEmpty())return
  direction=if(delta<0)-1 else 1
  val now=android.os.SystemClock.elapsedRealtime()
  lastManualZapAt=now
  // 连按只保留“最终目的地”：锚点钉在这次连按的起点，步数在锚点上累加。
  // 上一跳还没出画时直接改跳最终目标，而不是把每次按键都排成一次换台
  // （4K 一跳 4~6 s，排队会让整串按键滞后十几秒）。
  // 锚点只在“真的停了 600ms”之后才落定：中途某一跳碰巧出画不再重置锚点，
  // 否则 DOWN/UP 交替连按会从“出画那一台”重新计步，净 0 步却漂到隔壁台。
  val sinceLast=if(lastBurstPressAt==0L)Long.MAX_VALUE else now-lastBurstPressAt
  lastBurstGapMs=if(sinceLast==Long.MAX_VALUE)-1L else sinceLast
  val newRun=ZapBurstPolicy.startsNewBurst(burstAnchor!=null,rendered,sinceLast)
  if(newRun)beginBurst()
  lastBurstPressAt=now
  burstSteps=(burstSteps+delta).coerceIn(-ZapBurstPolicy.MAX_STEPS,ZapBurstPolicy.MAX_STEPS)
  // OSD 先走：一次按键就等于一格，画面留给真正落地的那一次换台。
  val preview=burstAnchor?.let{anchor->flowTarget(anchor,burstSteps)}
  zapTarget=preview?.takeIf{it.id!=current.id}
  applyBurst(newRun)
  zapPreviewJob?.cancel()
  zapPreviewJob=scope.launch{
   delay(ZapBurstPolicy.BURST_HOLD_MILLIS)
   if(android.os.SystemClock.elapsedRealtime()-lastBurstPressAt>=ZapBurstPolicy.BURST_HOLD_MILLIS-20L)zapTarget=null
  }
 }
 /** 频道列表里点中某个频道：同样只保留最新目标，快速划过列表不会为每一行换台。 */
 fun zapTo(channel:Channel){
  if(closed)return
  direction=1
  lastManualZapAt=android.os.SystemClock.elapsedRealtime()
  burstAnchor=null;burstSteps=0;zapTarget=null;zapPreviewJob?.cancel()
  // A drawer row change that lands while the previous row is still preparing is
  // the same situation as a burst retarget: nothing of it is on screen yet, so
  // the in-flight player can just be handed the new source.
  retargetInFlight=!rendered
  if(channel.id!=current.id)tuneChannel(channel)
 }
 private fun beginBurst(){burstAnchor=current;burstSteps=0}
 /** Destination of [steps] presses from [anchor]; shared by the OSD preview and the tune. */
 private fun flowTarget(anchor:Channel,steps:Int):Channel?{
  if(steps==0)return anchor
  return ZapBurstPolicy.target(
   from=anchor,
   direction=if(steps>0)1 else -1,
   steps=kotlin.math.abs(steps),
   all=app.channels.channels,
   ordered=app.channels.displayChannels,
   blocked=preloader::confirmedUnavailable,
  )
 }
 private var zapPreviewJob:Job?=null
 private var burstCommitJob:Job?=null
 /**
  * One tune per run, not one per press.
  *
  * A decoder cannot paint ten channels per second, so tuning on every repeat
  * only churned players and codecs (MediaCodec 0xe) while the picture kept the
  * anchor. The first press of a run still tunes immediately, so a single press
  * stays instant; presses that continue a run only move the OSD counter, and
  * the tune lands on the final destination [ZapBurstPolicy.SETTLE_MILLIS]
  * after the last press. That is the classic zapper feel: the number marches
  * at key speed, the picture switches once, to the channel you stopped on.
  */
 private fun applyBurst(firstPress:Boolean){
  val anchor=burstAnchor?:return
  burstCommitJob?.cancel()
  if(firstPress){commitBurst(anchor);return}
  burstCommitJob=scope.launch{
   delay(ZapBurstPolicy.SETTLE_MILLIS)
   if(!closed&&burstAnchor?.id==anchor.id)commitBurst(anchor)
  }
 }
 /**
  * Tune to the newest destination of the merged run, once per run rather than
  * once per press. Every press used to replace the
  * media source of the in-flight player, which could arrive while the previous
  * prepare was still flushing/releasing its MediaCodec (Error 0xe, then
  * 「当前设备不支持该媒体或清单格式」). Coalescing keeps the picture chasing
  * the keys while giving each committed tune a clean player.
  */
 private fun commitBurst(anchor:Channel){
  val target=flowTarget(anchor,burstSteps)?:return
  if(target.id==current.id)return
  // Nothing of the outgoing tune is on screen yet, so its player can be handed
  // the new source instead of paying for a new one (see attempt()).
  retargetInFlight=!rendered
  tuneChannel(target)
 }
 private fun cancelZapBurst(){
  burstAnchor=null
  burstSteps=0
  zapTarget=null
  zapPreviewJob?.cancel()
  burstCommitJob?.cancel()
 }
 /** Retry the current channel/route without leaving the player. */
 fun retryCurrent(){
  if(closed)return
  error="";quietRecovery=false;recovering=false
  if(offline()||networkLost){waitForNetwork();return}
  recoveryBudget.reset();videoFailedRoutes.clear();exhausted.clear();resetAutoHopWindow()
  recovery.reset(routeIndex);replayRecovery.reset(replayRoutes().indexOf(routeIndex))
  attempt(current,routeIndex,true)
 }
 private suspend fun warm(){
  // 4K 只在起播未稳定前让路；稳定后仍只预热 1 个邻居，且默认浅预热。
  // 深预热要链路明显有余量（≥3× 当前 4K 码率且已缓冲 ≥8 s）才开启，
  // 这样"能预加载"与"不影响当前换台/播放"才不冲突。
  if(uhd&&!uhdSettled)return
  val serial=tuneSerial
  val direction=direction
  preloader.warm(current.id,direction,shallowOnly=uhd&&!deepWarmAllowed()){
   serial==tuneSerial&&!closed&&foreground&&replay==null&&!offline()&&!loading&&!recovering
  }
 }
 /** 4K 深预热闸门：重缓冲后 10 分钟内一律只做浅预热，避免继续抢带宽。 */
 private fun deepWarmAllowed():Boolean{
  if(!uhd)return true
  val bitrate=peakVideoBitrate.takeIf{it>0}?:lastVideoFormat?.bitrate?.takeIf{it>0}?:0
  val buffered=runCatching{player.totalBufferedDuration}.getOrDefault(0L)
  return PreloadDeepPolicy.allowsDeep(
   uhd=true,
   throughputBps=bytesPerSecond*8,
   videoBitrateBps=bitrate,
   bufferedMs=buffered,
   blockedUntil=deepWarmBlockedUntil,
   now=android.os.SystemClock.elapsedRealtime(),
  )
 }
 /** Why 4K is shallow right now, shown in the playback details panel. */
 internal val deepWarmLabel get():String=when{
  !uhd->"deep"
  deepWarmBlockedUntil>android.os.SystemClock.elapsedRealtime()->"backoff"
  !deepWarmAllowed()->"shallow"
  else->"deep"
 }
 data class DecoderChoice(val id:String,val label:String,val detail:String,val enabled:Boolean=true)
 val selectedDecoderId get()=manualDecoderMode
 private fun modePreferences()=DecoderPreferences(videoHardwareOnly=manualDecoderMode=="hardware",videoSoftwareMime=manualDecoderMime.takeIf{manualDecoderMode=="software"})
 fun decoderChoices()=videoDecoderChoices(context,player.videoFormat?:lastVideoFormat,resources.memoryClass,onEmulator)
 val decoderAutomaticDescription get()="优先硬解，按视频自动匹配"
 fun selectDecoder(id:String):Boolean{
  if(id!="auto"&&decoderChoices().none{it.id==id&&it.enabled})return false
  if(id==selectedDecoderId)return false
  val format=player.videoFormat?:lastVideoFormat
  manualDecoderMode=id;manualDecoderMime=if(id=="software")format?.sampleMimeType else null
  recoveryBudget.reset();videoFailedRoutes.clear();softwareAttempts.clear();audioRecoveryAttempts.clear();recovery.reset(routeIndex);replayRecovery.reset(replayRoutes().indexOf(routeIndex))
  retryDecoder(modePreferences());return true
 }
 data class AudioChoice(val id:String,val label:String,val detail:String,val selected:Boolean,val supported:Boolean,val group:Tracks.Group,val index:Int)
 fun audioChoices()=playerAudioChoices(player.currentTracks)
 val automaticAudio:Boolean get()=player.trackSelectionParameters.overrides.values.none{it.type==C.TRACK_TYPE_AUDIO}
 fun selectAutomaticAudio(){player.trackSelectionParameters=player.trackSelectionParameters.buildUpon().clearOverridesOfType(C.TRACK_TYPE_AUDIO).build()}
 fun selectAudio(group:Tracks.Group,index:Int){player.trackSelectionParameters=player.trackSelectionParameters.buildUpon().setOverrideForType(TrackSelectionOverride(group.mediaTrackGroup,listOf(index))).build()}
 fun setForeground(value:Boolean){if(foreground==value||closed)return;foreground=value
  if(!value){val pendingRetune=retuneJob?.isActive==true;retuneJob?.cancel();stableJob?.cancel();resumeMain=if(pendingRetune||waitingForNetwork)requestedAutoplay else player.playWhenReady;if(!pendingRetune&&replay!=null&&player.currentPosition>0)resumePosition=player.currentPosition;if(LaunchPolicy.resetOnReturn(context))player.stop()else player.pause();prepareJob?.cancel();retryJob?.cancel();recovering=false;clearWarm();preloader.clearFailures();warmJob?.cancel();timeoutJob?.cancel()}
  else if(waitingForNetwork)resumeAfterNetworkWait()
  else{recoveryBudget.reset();if(player.playbackState==Player.STATE_IDLE||player.playerError!=null||(!ready&&!rendered)){pendingPosition=if(replay!=null)resumePosition else null;attempt(current,routeIndex,resumeMain)}else if(resumeMain){player.play();if(!ready)watch(tuneSerial);warmJob=scope.launch{delay(150);warm()}}}
 }
 fun release(){retuneJob?.cancel();network.unregister(networkCallback);stableJob?.cancel();uhdSettleJob?.cancel();if(active===this){active=null;app.channels.onChannelsChanged=null};closed=true;rateJob?.cancel();loadingJob?.cancel();timeoutJob?.cancel();prepareJob?.cancel();warmJob?.cancel();retryJob?.cancel();player.release();clearWarm();preloadPool.release()}
}
