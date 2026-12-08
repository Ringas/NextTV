// SPDX-License-Identifier: GPL-3.0-only
@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
package com.nexttv.core.tv

import android.content.Context
import androidx.compose.runtime.*
import androidx.media3.common.*
import androidx.media3.exoplayer.*
import com.nexttv.abortPendingStreamProbes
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
  // 4K 落台后要等画面稳定再预热，避免抢带宽把首帧拖慢。实测 4K 清单起播本身
  // 就要 4 s 左右（单码率 40 Mbps），3 s 的稳定期会让「落台后立刻再换台」完全
  // 没有预热可用，因此收到 1.5 s：仍避开解码器初始化的抖动，又能覆盖大多数人
  // 在 4K 台上停留的时间。
  private const val UHD_SETTLE_MS=1_500L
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
 /**
  * Play/pause intent as a Compose state. The paused picture used to be
  * signalled only by a 1.8 s notice; once it expired the screen was a still
  * frame with nothing on it, and a replay in that state reads as "卡住了".
  * The player screen keeps a small常驻 capsule on this flag instead.
  */
 var paused by mutableStateOf(false);private set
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
 /**
  * The single outgoing player kept alive only so its last frame stays composed
  * while the next one tunes (换台保留画面). Exactly one slot: the previous one
  * is released when a new one takes the slot, and the slot is flushed as soon as
  * the incoming player paints.
  *
  * Without this cap every zap left one paused ExoPlayer behind forever. Each of
  * them still owned a MediaCodec, so after a dozen tunes the device ran out of
  * decoders: the next channel failed with ERROR_CODE_DECODING_FAILED, the same
  * broken codec was then handed to every following channel, and the player was
  * wedged (0x0 video) until the process restarted. It also put two decoders on
  * one surface at the same time, which is what produced the torn/garbled frames.
  */
 private var retainedPlayer:ExoPlayer?=null
 /** UHD class of the paused decoder in [retainedPlayer]; `uhd` is already reset by its tune. */
 private var retainedUhd=false
 // ---- 本轮故障的自动跳台状态 ----
 //
 // 「判死一台」是内部动作，「跳邻台」才是对用户的承诺。状态挂在一个"故障轮次"
 // 上：成功出画、用户自己换台、或手动重试，都代表这一轮结束，计数归零。
 //
 // 分两段（见 AutoRecoveryPolicy）：先 3 次快跳，永远给用户的下一次按键留一条
 // 网关额度；之后 2 次改成等用户停手的巡航跳，进度画在过渡卡上。
 private var failoverHops=0
 private val failoverTried=java.util.HashSet<String>()
 private var failoverJob:Job?=null
 private var failoverQuotaWaits=0
 /** 过渡卡副标题：区分限流、重试、跳台三态，避免限流时显示假的跳台进度。 */
 var failoverHint by mutableStateOf("");private set
 /** 等待态：限流静默 / 原位重试 / 跳台巡航。卡副标题据此生成，互斥且不会串台。 */
 private enum class WaitReason { NONE, THROTTLED, RETRYING, HOPPING }
 private var waitReason by mutableStateOf(WaitReason.NONE)
 internal fun cardSubtitle():String = when(waitReason){
  WaitReason.THROTTLED -> "线路繁忙，稍后自动恢复"
  WaitReason.RETRYING -> "正在重试，请稍候"
  WaitReason.HOPPING -> failoverHint
  WaitReason.NONE -> "正在切换"
 }
 /** 本次起播走的是软件解码/模拟器：看门狗必须沿用宽判死，不能按 1.2 s 判。 */
 private var slowTune=false
 // A gateway refuses sessions that arrive in a burst (it answers a text error
 // instead of media) and serves the very same channel again a moment later.
 // Counts in-place retries of the same channel/route before anything is shown.
 private var sourceRetries=0
 /** 5xx/429 原位重试计数：这类回执是并发太高的临时状态，绝不能变成跳台。 */
 private var serverBusyRetries=0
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
 /**
  * [tuneSerial] of the player currently in [activePlayer]. The UI must not bind
  * a player whose serial is older than the generation being composed: during
  * the retain hand-off the previous (paused) player is still `player` for a few
  * moments and attaching it to the incoming layer steals the retained picture.
  */
 var playerSerial by mutableIntStateOf(0);private set
 var aspect by mutableIntStateOf(initialAspect.coerceIn(0,ASPECT_MAX));private set
 /** Source display aspect from Media3; 0 until the first video size is known. */
 var videoAspect by mutableFloatStateOf(0f);private set
 /** Real decoded video size. Surface buffers must match it or 4K is cropped/scaled twice. */
 var videoWidth by mutableIntStateOf(0);private set
 var videoHeight by mutableIntStateOf(0);private set
 /**
  * Format size the extractor reported before the first frame (trackFormat /
  * onDownstreamFormatChanged). Used to pin the SurfaceView buffer before decode
  * starts: pinning only after the first frame made the first 1-3 frames use a
  * layout-sized buffer and then glitch when the holder was resized.
  */
 var targetVideoWidth by mutableIntStateOf(0);private set
 var targetVideoHeight by mutableIntStateOf(0);private set
 /** True once the selected video track is 4K/UHD; drives preload/probe/surface policy. */
 var uhd by mutableStateOf(false);private set
 // 上一次落台前的那一路是不是 4K。4K 切出时旧的硬件视频层在 GPU 合成下会变黑，
 // 位图也拷不出来（PixelCopy 读 TCL HLG 层返回纯黑），界面需要据此改画频道卡而不是黑幕。
 var previousUhd by mutableStateOf(false);private set
 /**
  * UHD class of the decoder/picture that is outgoing for the current tune: the
  * paused [retainedPlayer] wins, otherwise the last decoded size. `uhd` alone
  * is wrong after a failed tune (it was reset although a 4K retained decoder is
  * still alive), and [previousUhd] alone is wrong on the tune right after a 4K
  * zap (it describes the channel before the current outgoing one).
  */
 var outgoingUhd by mutableStateOf(false);private set
 /** `uhd` snapshot of [activePlayer] taken before the route reset overwrites it. */
 private var activeUhdAtTune=false
 /**
  * 上一次落台那一路的 color transfer（0 = 非 HDR）。HDR 换台时显示管线要切
  * dataspace（BT.709 → BT.2020/HLG），SurfaceView 上那一帧会被合成器清掉，
  * 所以界面必须提前抓一张 HDR 位图顶住这一段。（[activeHdrTransfer] 是当前这路。）
  */
 var previousHdrTransfer by mutableIntStateOf(0);private set
 /** True when the outgoing player was paused for dual-slot keep-frame (not released). */
 var keepSurfaceHandoff by mutableStateOf(false);private set
 /**
  * 本次换台是否已经把出画解码器放掉了（只有 4K↔4K 会）。
  *
  * 放掉之后旧图层上那一帧只值 0.2–0.3 s：SurfaceFlinger 丢掉最后一个 buffer，
  * 而新 4K 首帧要 1–2 s。界面据此在 [tuneCardTrustMs] 之后改用台标卡兜底，
  * 而不是让用户盯着纯黑。没有放掉的换台（旧播放器只 pause）帧会一直留在保留层上。
  */
 var retainedDecoderReleased by mutableStateOf(false);private set
 /** True when the route we are tuning into is expected to be 4K/8K (route class or name hint).
  *  Distinct from [uhd], which only reflects the *decoded* size and stays stale until the new
  *  channel reports its format. */
 var targetUhd by mutableStateOf(false);private set
 /**
  * HDR 换出时界面会把 attach 推迟到新台首帧之后（旧 4K 帧因此留在可见层上）。
  * 离屏预解码一旦起不来，就立刻放弃推迟、回到可见 surface 重新 prepare，
  * 而不是把它当成线路失败去跳台。
  */
 var deferCancelled by mutableStateOf(false);private set
 internal fun cancelDefer(reason:String){if(!deferCancelled){deferCancelled=true;android.util.Log.w("NextTVSwitch","defer cancelled: $reason ch=${current.name}#${current.number}")}}
 /**
  * True while a real picture is still composed on a video layer, even when the
  * *current* tune has not painted (and `surfaceHasFrame` was reset). After a
  * failed tune the outgoing player is still paused under the retained slot, or
  * (→UHD) only its frozen buffer is left; `keepSurfaceHandoff` marks both. Judging
  * retention only by `surfaceHasFrame` released the slot on the next route retry
  * and the screen went black until the replacement painted.
  */
 internal val onScreenPicture:Boolean get()=surfaceHasFrame||keepSurfaceHandoff
 /**
  * 画面层看门狗在保留帧仍占屏时到点：不再强制揭示空层（那只会变成黑屏），
  * 交给会话层按正常失败流程换线路/跳台，旧画面留到下一台真正出画。
  */
 internal fun handoffTimedOut(serial:Int){
  if(closed||serial!=tuneSerial)return
  failWithReason("HANDOFF_TIMEOUT","等待首帧超时，正在换线路",serial)
 }
 private var activeHdrTransfer=0
 /**
  * 当前这路的 color transfer（0 = 非 HDR）。界面在撤掉保留帧之前要读它：
  * HDR 落台后面板切模式要 200~350 ms，遮罩必须盖到面板稳定，否则中间那一帧
  * 就是黑的（MT5879 实测 `trans_to_hlg_mode` 比首帧晚约 0.3 s）。
  */
 internal val targetHdrTransfer:Int get()=activeHdrTransfer
 /**
  * 目标这路的 color transfer，首帧之前就能拿到（`onDownstreamFormatChanged` 里的
  * trackFormat）。界面靠它做两件事：落台前把窗口切到 HDR 显示模式、按目标色域
  * 决定遮罩撤得多晚。`targetHdrTransfer` 要等出画才有值，来不及。
  */
 var pendingHdrTransfer by mutableIntStateOf(0);private set
 internal val targetHdrHint:Int get()=if(activeHdrTransfer>0)activeHdrTransfer else pendingHdrTransfer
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
   // MT5879 (and many TV SoCs) only sustain one 4K HEVC session. Dual-slot
   // keep-frame pauses the outgoing player, so a 4K→4K tune would open a second
   // UHD codec while the first still holds the hardware block — the incoming
   // channel then stays black. Free the outgoing decoder as soon as we know the
   // new route is UHD; the dual SurfaceView can still hold the last buffer.
   // Only an outgoing decoder that is itself UHD can occupy the single UHD
   // codec block. Flushing on any UHD detection killed the retained 720/1080
   // picture in the middle of an SDR→4K tune even though no UHD conflict existed.
   if(uhd&&retainedPlayer!=null&&retainedUhd){
    android.util.Log.w("NextTVSwitch","flush retained for concurrent UHD ${width}x${height}")
    flushRetained()
   }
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
 // 上一次真正出过画的视频格式（mime + 尺寸）。同一个 ExoPlayer 实例被复用换台时，
 // 被换下去的那个硬解在 release/flush 期间会抛 OMX 错误（MT5879 实测 0x80001013），
 // MediaCodecVideoRenderer 把它当成本次播放致命错误，整条链重调 20 s 黑屏。
 // 出错格式 == 上一个已出画格式时，判定为「旧渲染器拆解噪声」，不换台、不计失败。
 private var paintedFormatKey:String?=null
 private var staleRendererRearms=0
 private fun formatKey(f:Format?)=f?.let{"${it.sampleMimeType}/${it.width}x${it.height}"}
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
 /** Per-attempt listeners; removed before the player instance is reused (4K retarget). */
 private var attemptAnalyticsListener:androidx.media3.exoplayer.analytics.AnalyticsListener?=null
 private var attemptPlayerListener:Player.Listener?=null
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
 private fun failWithReason(code:String,message:String,serial:Int,definitive:Boolean=false,sourceSide:Boolean=false,skipRetry:Boolean=false){
  if(closed||serial!=tuneSerial||recovering||!foreground)return
  recordFailure(code,message)
  failed(message,serial,definitive,sourceSide,skipRetry)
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
  return "channel=${current.name}#${current.number} route=$routeIndex video=${videoWidth}x${videoHeight} uhd=$uhd settled=$uhdSettled warmSlots=$warmSlots prepared=${preloadPool.size()} deep=${preloadPool.deepCount()} shallow=${preloadPool.shallowCount()} deepWarm=$deepWarmLabel readyIds=${preloadPool.readyIds()} confirmedWarmFailures=${preloader.confirmedFailureCount} hits=$warmHits readyHits=$warmReadyHits misses=$warmMisses burst=${burstAnchor?.number}:${burstSteps} reuse=$retargetReuses burstGapMs=$lastBurstGapMs firstFrameMs=$firstFrameMs pullMs=${startupPullMillis} decodeMs=${startupDecodeMillis} decInitMs=${startupDecoderInitMillis} bufMs=${player.totalBufferedDuration.coerceAtLeast(0)} bufTargetMs=$bufferTargetMillis gate=${GatewayQuota.diagnostics()} stallPct=$stall softwareAttempts=${softwareAttempts.size} decoder=$decoderName software=$softwareDecoder audioDecoder=$audioDecoderName audioSoftware=$audioSoftwareDecoder pcm=${decoderPreferences.forcePcm} audioRetries=${audioRecoveryAttempts.size} failures=${recentFailures.joinToString(" | ")} fbMs=${if(firstByteAt>0L)firstByteAt-tuneStarted else -1L} readyMs=${if(readyAt>0L)readyAt-tuneStarted else -1L} zp=$zapFrozen ct=${colorTransferLabel()} bit=${lastVideoFormat?.colorInfo?.lumaBitdepth?.takeIf{it>0}?:0} st=${SurfaceTrace.value} gop=${com.nexttv.OpenGopState.outcome}"
 }
 private fun colorTransferLabel():String=when(activeHdrTransfer){
  C.COLOR_TRANSFER_HLG->"hlg";C.COLOR_TRANSFER_ST2084->"pq";else->"sdr"
 }
 internal fun currentFailureRecord(): RouteFailureRecord? = currentRoute?.let{RouteFailureJournal.get(routeKey(current,routeIndex))}
 internal fun recentFailureRecords(limit:Int=1): List<RouteFailureRecord> = RouteFailureJournal.recent(limit)
 fun trimMemory(){warmJob?.cancel();clearWarm();preloader.clearFailures()}
 private fun clearWarm(){preloadPool.clear()}
 private var prepareJob:Job?=null;private var warmJob:Job?=null;private var retryJob:Job?=null;private var loadingJob:Job?=null;private var timeoutJob:Job?=null;private var watchSerial=0
 /**
  * 首帧回调丢失的兜底收口：只做「让这一台被认定为已出画」必需的状态收尾，
  * 不重复 listener 里那套记账（线路成功、健康度、格式历史），避免兜底路径
  * 与真实回调重复记账。真正的揭幕由 PlaybackVideoSurface 观察 rendered 完成。
  */
 private fun forceRevealOnLostCallback(serial:Int){
  if(closed||serial!=tuneSerial||rendered)return
  rendered=true;activePainted=true;surfaceHasFrame=true;firstFrameAt=android.os.SystemClock.elapsedRealtime();firstFrameMs=firstFrameAt-tuneStarted
  error="";recovering=false;failureInfo=null;loading=false;quietRecovery=false
  GatewayQuota.setTuneInFlight(false);GatewayQuota.setFailoverActive(false)
  recoveryBudget.pause();preloadPool.releaseBorrowed();timeoutJob?.cancel();loadingJob?.cancel();warmJob?.cancel()
  scope.launch{delay(96);if(!closed)flushRetained()}
  android.util.Log.w("NextTVSwitch","forced-reveal ch=${current.name}#${current.number} frameMs=$firstFrameMs reason=callback-lost")
 }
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
 /** 一轮故障结束：成功出画、用户自己换台、手动重试，都从这里归零。 */
 private fun resetAutoHopWindow(){
  failoverJob?.cancel();failoverJob=null;waitReason=WaitReason.NONE
  failoverHops=0;failoverQuotaWaits=0;failoverTried.clear()
  failoverHint="";waitReason=WaitReason.NONE
  quietRecovery=false
 }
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
 /** Last time the viewer asked for another channel themselves. */
 private var lastManualZapAt=0L
 private var foreground=true;private var resumeMain=false;private var resumePosition=0L;private var pendingPosition:Long?=null
 private val recovery get()=playbackRecovery.liveRoutes
 private val replayRecovery get()=playbackRecovery.replayRoutes
 private fun replayRoutes()=current.playbackRoutes.indices.filter{replay?.let{p->replayAddress(current.playbackRoutes[it],p,System.currentTimeMillis())!=null}==true}
 private val exhausted get()=playbackRecovery.exhausted
 private fun decoderKey(channel:Channel=current,index:Int=routeIndex)=channel.id+":"+routeKey(channel,index)+":"+(replay?.start?:0)
 /** Releases the paused outgoing player. Called when the incoming player paints,
  *  when a newer outgoing player takes the single slot, and on close. */
 private fun flushRetained(){
  val outgoing=retainedPlayer?:return
  retainedPlayer=null;retainedUhd=false
  runCatching{outgoing.release()}
 }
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
   .setHandleAudioBecomingNoisy(true).setPlaybackLooper(preloadPool.looper)
   .setLoadControl(if(targetUhd)preloadPool.playbackUhdLoadControl else preloadPool.playbackLoadControl).build()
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
 /**
  * 旧渲染器拆解噪声后的自愈：同一条媒体源原地重新 prepare。
  * 不换台、不重发新频道请求（网关额度按频道计），只是把渲染器重开一次。
  */
 private fun rearmSameSource(serial:Int){
  if(closed||serial!=tuneSerial||!foreground)return
  loading=true
  loadingJob?.cancel()
  loadingJob=scope.launch{delay(500);if(serial==tuneSerial&&!ready)loading=true}
  scope.launch{runCatching{player.prepare();player.playWhenReady=foreground}}
  watch(serial)
 }
 private fun tryDecoderRecovery(error:PlaybackException):Boolean {  if(closed||!foreground||recovering||offline())return false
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
  override fun onRenderedFirstFrame(){if(!valid())return;rendered=true;activePainted=true;/* dual-slot HDR: let UI reveal incoming before releasing the paused outgoing player */scope.launch{delay(96);if(!closed)flushRetained()};failoverJob?.cancel();failoverJob=null;failoverHops=0;failoverTried.clear();failoverHint="";waitReason=WaitReason.NONE;failoverQuotaWaits=0;GatewayQuota.setFailoverActive(false);GatewayQuota.setTuneInFlight(false);sourceRetries=0;serverBusyRetries=0;error="";recovering=false;if(zapTarget?.id==current.id)zapTarget=null;failureInfo=null;surfaceHasFrame=true;recordVideoAspect(target.videoSize.width,target.videoSize.height,target.videoSize.pixelWidthHeightRatio);quietRecovery=false;currentRoute?.let(RouteHealth::markPlaybackSuccess);RouteFailureJournal.clear(routeKey(current,routeIndex));recentFailures.clear();recoveryBudget.pause();lastVideoFormat=target.videoFormat;paintedFormatKey=formatKey(target.videoFormat);staleRendererRearms=0;pendingHdrTransfer=0;activeHdrTransfer=target.videoFormat?.colorInfo?.colorTransfer?.takeIf{it==C.COLOR_TRANSFER_HLG||it==C.COLOR_TRANSFER_ST2084}?:0;target.videoFormat?.let{decoderHistory.success(routeKey(current,routeIndex),it.sampleMimeType.orEmpty(),decoderName)};lastGoodRoutes[current.id]=routeKey(current,routeIndex);preloadPool.releaseBorrowed();val frameNow=android.os.SystemClock.elapsedRealtime();firstFrameAt=frameNow;firstFrameMs=frameNow-tuneStarted;android.util.Log.w("NextTVSwitch","tune-phase ch=${current.name}#${current.number} fbMs=${if(firstByteAt>0L)firstByteAt-tuneStarted else -1L} readyMs=${if(readyAt>0L)readyAt-tuneStarted else -1L} frameMs=${frameNow-tuneStarted} pullMs=${startupPullMillis} decodeMs=${startupDecodeMillis} route=$routeIndex");timeoutJob?.cancel();loadingJob?.cancel();loading=false;stableJob?.cancel();stableJob=scope.launch{delay(30000);if(valid()&&target.isPlaying){exhausted.clear();recoveryBudget.reset();videoFailedRoutes.clear();resetAutoHopWindow();recovery.reset(routeIndex);replayRecovery.reset(replayRoutes().indexOf(routeIndex))}};warmJob?.cancel()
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
   paused=!playWhenReady&&!zapFrozen
   if(!playWhenReady){timeoutJob?.cancel();recoveryBudget.pause()}
   else if(foreground&&(!ready||!rendered)){recoveryBudget.enter(current.id);watch(serial)}
  }
  override fun onTracksChanged(tracks:Tracks){if(valid()){
   // 4K 10bit 的提前切模式必须赶在首帧之前。实测这条 HLS 流在首帧之前
   // 根本不会回调 onDownstreamFormatChanged 的 HLG 判定（hdr hint 一条都没有），
   // 所以改从「轨道解析」这一步取视频轨的 colorTransfer —— 它在解码之前就有值。
   runCatching{
    val vg=tracks.groups.firstOrNull{it.type==C.TRACK_TYPE_VIDEO}
    val vf=vg?.mediaTrackGroup?.let{f->if(f.length>0)f.getFormat(0) else null}
    vf?.let{f->if(f.width>0&&f.height>0){targetVideoWidth=f.width;targetVideoHeight=f.height}}
    val t=vf?.colorInfo?.colorTransfer
    if(t!=null)android.util.Log.w("NextTVSwitch","tracks video ${vf.width}x${vf.height} transfer="+t+" ch=${current.name}#${current.number}")
    if(t==C.COLOR_TRANSFER_HLG||t==C.COLOR_TRANSFER_ST2084)pendingHdrTransfer=t
   }
   if(foreground&&!recovering&&!offline()){
    val video=unsupportedTrackFormat(tracks,C.TRACK_TYPE_VIDEO)
    if(video!=null){videoFailedRoutes+=routeIndex;if(!((if(replay!=null)replayRoutes()else current.playbackRoutes.indices.toList()).all{it in videoFailedRoutes}&&trySoftwareVideo(video))){failWithReason("UNSUPPORTED_VIDEO "+video.sampleMimeType,"当前设备暂无可用视频解码器",serial,true)};return}
    unsupportedAudioFormat(tracks)?.let{format->if(!tryAudioDecoder(format,false)){failWithReason("UNSUPPORTED_AUDIO "+format.sampleMimeType,"当前设备暂无可用音轨解码器",serial,true)}}
   }
   if(foreground&&!recovering&&!rendered)watch(serial)
  }}
  override fun onPlayerError(e:PlaybackException){if(valid()){
   // HDR 换出的离屏预解码起不来（MT5879 的 4K HEVC 不认 ImageReader 输出面）：
   // 放弃推迟、立刻回到可见 surface 重新 prepare，不记失败、不跳台。
   if(!deferCancelled&&previousHdrTransfer>0&&!rendered&&
     (e.errorCode==PlaybackException.ERROR_CODE_DECODER_INIT_FAILED||e.errorCode==PlaybackException.ERROR_CODE_DECODER_QUERY_FAILED)){
    cancelDefer(e.errorCodeName);rearmSameSource(serial);return
   }
   // 旧渲染器拆解噪声：错误格式 == 上一次已出画格式，而这一路还没出画。
   // 不记录失败、不跳台、不占额度，同一条媒体源原地重新 prepare（一次换台最多 2 次）。
   val staleKey=formatKey((e as? ExoPlaybackException)?.rendererFormat)
   if(staleKey!=null&&staleKey==paintedFormatKey&&(!ready||!rendered)&&staleRendererRearms<2){
    staleRendererRearms++
    android.util.Log.w("NextTVSwitch","stale renderer error ignored (${e.errorCodeName}) fmt=$staleKey rearm=$staleRendererRearms ch=${current.name}#${current.number}")
    error="";recovering=false;rearmSameSource(serial);return
   }
   val http=generateSequence<Throwable>(e){it.cause}.take(8).filterIsInstance<androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException>().firstOrNull()?.responseCode
   val message=playbackFailureMessage(e,e.errorCode)
   recordFailure(e.errorCodeName+(http?.let{" HTTP $it"}?:""),message)
   val format=(e as? ExoPlaybackException)?.rendererFormat?:lastVideoFormat
   failureInfo=FailureInfo(e.errorCodeName,message,format)
   val definitive=isDefinitiveRouteFailure(e)
   // MALFORMED 归为源侧必败，但不做原位重试：一次原位重试要多发 2 个请求，
   // 对着 9 s / 5 条的额度不值。
   if(!tryDecoderRecovery(e))failed(message,serial,definitive,isSourcePayloadFailure(e),isMalformedPayloadFailure(e))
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
   // 2 s 无首字节先不判死：这条链路上旧画面、上下台预热和新请求是同时在抢带宽的，
   // 「慢」和「死」在 2 s 这个尺度上分不开。先原地放宽到常规预算（4 s 零字节 /
   // 12 s 无帧）再决定要不要跳台，否则用户按到第 N 台会被静默换到第 N+1 台。
   // 只有「用户亲手落的第一台」值得多等一轮（4 s 零字节 → 12 s 无帧），因为
   // 连按时旧画面、上下台预热和新请求在抢同一条带宽，2 s 分不清「慢」和「死」。
   // 一旦已经在自动跳台链里（failoverHops>0），上一台已经确定性失败，再逐台放宽
   // 会把每一跳都拖成 ~9.5 s（实测 5 跳 47 s）。跳台链里直接按 2 s 严格判。
   var escalated=failoverHops>0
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
    // 回调丢失兜底：解码器已 ready、videoSize 已知、且确实收到字节，说明这一帧
    // 已经解出来，只是 onRenderedFirstFrame 没回调（r8 实测冻屏 60s+）。继续等
    // 首帧判死会把正常台当坏台跳掉。只兜非 4K：4K 冷启 2.6–6.2 s，3.2 s 阈值
    // 会误揭一个还没画帧的空层（反而制造黑屏）；4K 交给宽预算与 UHD stall。
    if(!rendered&&!targetUhd&&ready&&videoWidth>0&&lastBytes>0L&&
     FrameRevealPolicy.revealWithoutCallback(now-tuneStarted,true,videoWidth)){
     forceRevealOnLostCallback(serial)
     return@launch
    }
    val failure=FirstFrameWatchdogPolicy.failure(
     now-started,now-lastDataAt,firstFrameBudgetMs,
     firstByteSeen=lastBytes>0,
     // 4K 与软件解码沿用宽预算；其余按「有没有字节 / 字节还在不在涨」快速判死。
     // 这里必须看 targetUhd：uhd 要等首帧才知道，4K 起播阶段它一直是 false，
     // 旧写法会让 4K 在 ~8.5 s 被当成 SDR 杀掉。
     // 跳台链里的台不再给宽预算：它不是用户的落点，慢就是这条源整体不可用。
     tight=!targetUhd&&!slowTune&&(failoverHops>0||!escalated),
    )
    // 4K 解码器已经初始化却 12 s 不出帧：不是「上游慢」，是唯一的 UHD 硬解
    // 被别的会话占着/卡死。等满 30 s 宽预算毫无意义，直接换线路。
    if(failure==null&&targetUhd&&decoderInitAt>0L&&now-decoderInitAt>=FirstFrameWatchdogPolicy.UHD_DECODER_STALL_MILLIS){
     if(!escalated){escalated=true;continue}
     failWithReason(
      "UHD_DECODER_STALL",
      "4K 解码器无输出（已等待 ${FirstFrameWatchdogPolicy.UHD_DECODER_STALL_MILLIS / 1000} 秒）",
      serial,
     )
     return@launch
    }
    if(failure!=null){
     if(!escalated){escalated=true;android.util.Log.i("NextTVSwitch","tune-grace ch=${current.name}#${current.number} code=${failure.code} — 先等常规预算，不跳台");continue}
     // 超时只说明「慢」，不能当成线路确定性失效（那会把好线路标死）。
     failWithReason(failure.code,failure.message,serial,definitive=failure.code=="FIRST_FRAME_SLOW")
     return@launch
    }
   }
  }
 }
 fun applyPreloadSetting(){
  // 档位变化必须同步给全局闸门：mode 3 的双预热、mode 0 的全关都靠这里放行，
  // 否则 configure 永不生效、设置项形同虚设。
  // 注意：这里不调 reset() —— 那会清掉限流静默期和前台记账，让 App 误以为窗口
  // 空了而放行请求、撞上服务端限流。旧档位已占的预热额度会随窗口自然过期，
  // clearWarm() 停掉预热循环即可，无需也不该清空整个窗口。
  GatewayQuota.configure(app.prefs.preloadMode)
  warmJob?.cancel();clearWarm();preloader.clearFailures();warmJob=scope.launch{warm()}
 }
 fun playReplay(channel:Channel,program:Program):Boolean{recoveryBudget.reset();videoFailedRoutes.clear();resetAutoHopWindow();val i=preferredReplayRoute(channel,program,System.currentTimeMillis());if(i<0)return false;resumePosition=0;pendingPosition=null;replay=program;current=channel;replayRecovery.reset(replayRoutes().indexOf(i));exhausted.clear();recovery.reset(i);attempt(channel,i);return true}
 fun returnLive(){replay=null;tune(current)}
 fun tune(channel:Channel){cancelZapBurst();retargetInFlight=false;direction=1;lastManualZapAt=android.os.SystemClock.elapsedRealtime();tuneChannel(channel)}
 private fun tuneChannel(channel:Channel){if(closed)return;zapFrozen=false;recoveryBudget.reset();videoFailedRoutes.clear();resetAutoHopWindow();recovering=false;quietRecovery=false
  // 换台在飞：预热一律停手，直到这一台真的出画。
  // 手机实测（r35，21:03–21:04）CCTV11/13/14 在「上一次预热刚开过两条」之后立刻
  // 换台，连续回 503：转发层对同一客户端的并发会话是硬上限，预热抢的就是观众
  // 这条。停掉预热，503 就从根上消失，也就不再需要靠跳台兜底。
  GatewayQuota.setTuneInFlight(true)
  // A tune started while the network is gone must not erase the "waiting for
  // network" card: that cleared the only explanation and left a black screen.
  if(!(offline()||networkLost))error="";if(channel.id!=current.id){manualDecoderMode="auto";manualDecoderMime=null;lastVideoFormat=null;deepWarmBlockedUntil=0L;sourceRetries=0;serverBusyRetries=0};recentFailures.clear();if(channel.id!=current.id){softwareAttempts.clear();audioRecoveryAttempts.clear()};replay=null;pendingPosition=null;resumePosition=0;exhausted.clear()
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
  // The superseded tune may still hold an open discovery request; close it so a
  // long press never leaves overlapping sessions on the gateway.
  abortPendingStreamProbes()
  retuneJob?.cancel();requestedAutoplay=autoplay
  timeoutJob?.cancel();retryJob?.cancel();prepareJob?.cancel();stableJob?.cancel()
  val routeChanged=current.id!=channel.id||routeIndex!=index
  // 目标分辨率必须在选择「复用/新建播放器」和看门狗预算之前定下来：
  // targetUhd 来自线路实际记录或频道名提示，首帧之前就能用；engine.uhd 要等
  // 解码尺寸出来，拿它判 4K 必然把起播阶段当成 SDR。
  run{val r=channel.playbackRoutes.getOrNull(index);val k=r?.let{app.channels.resolutionClassOf(it)};val h=com.nexttv.core.data.ResolutionClass.hint(channel.name);targetUhd=(k?:h).let{it==com.nexttv.core.data.ResolutionClass.UHD4K||it==com.nexttv.core.data.ResolutionClass.UHD8K}}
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
  //
  // 4K→4K additionally allows reusing a *painted* player behind a debug gate:
  // rebuilding the only UHD decoder is where 2.2-2.6 s of every 4K zap goes.
  // The transition card already covers this path, so a decoder flush behind the
  // card is invisible. Off by default until the TV validates the reuse path.
  activeUhdAtTune=uhd
  // 未出画时沿用上一跳的出画分辨率类：失败那一跳不会产生新 uhd，但它留在
  // 屏上的保留层（或过渡卡）还是原来的 4K/SDR，看门狗与卡片都要按它判。
  outgoingUhd=retainedPlayer?.let{retainedUhd}?:if(rendered)uhd else outgoingUhd
  val reuseRendered4k=targetUhd&&outgoingUhd&&rendered&&activePlayer!=null&&
   sysPropInt("debug.nexttv.reuse4k",0)==1
  val reuseEligible=(retargetInFlight&&activePlayer!=null&&!rendered)||reuseRendered4k
  // 保留画面的双层交接必须让旧播放器活着：PixelCopy 位图只是非 4K 路径的
  // 兜底，4K 上 PixelCopy 读不到 HLG 层（返回纯黑）所以 beforeRetune 为 null。
  // 以前 retained 只看位图，4K 换台时 keepOld=false，旧播放器被立即 release，
  // 旧 SurfaceView 解绑后刷成黑底——这就是「4K 切出必现黑」的直接原因。
  // 现在只要「换台保留画面」开着且屏上真的还有画面（含上一次失败跳台前的
  // 保留层），就只 pause 不 release。
  val retained=onScreenPicture&&(beforeRetune!=null||app.prefs.keepLastFrame)
  // Software HEVC/AV1 needs far longer than a hardware decoder to paint 4K. The
  // short budget killed the exact attempt the viewer asked for and then hopped.
  // The emulator has no hardware decoder, so every tune there is slow by nature;
  // `uhd` cannot be used here because it is reset below per route change.
  val slowDecoder=softwareDecoder||manualDecoderMode=="software"||onEmulator
  // 4K targets get the wide budget from the very beginning of the tune. The old
  // call read `uhd` (still false before the first frame) and with the retained
  // flag it also inflated the zero-data wait to 10 s on SD tunes.
  firstFrameBudgetMs=FirstFrameWatchdogPolicy.budgetMillis(false,slowDecoder||targetUhd,stallTimeoutMillis)
  // 软件解码 / 模拟器天然慢，必须沿用宽判死；硬件解码才允许按 1.2 s / 8 s 快速判。
  slowTune=slowDecoder
  current=channel;routeIndex=index;aspect=app.prefs.routeAspect(aspectKey(channel,index));uhdSettleJob?.cancel();uhdSettled=false
  staleRendererRearms=0
  // 双槽意图必须在 tuneSerial++ 之前定下来：画面层在 tuneSerial 变化的第一帧
  // 就绑新播放器，晚一步就只能走单槽 bind（prepareLayer/resetVideoSize 把还
  // 在屏上的旧帧清掉 → 「先闪黑、再出保留帧」）。出画解码器是不是 4K 已由
  // outgoingUhd 按保留层/最后解码尺寸算好，可以直接判。
  run{
   // 与下面 retained 的判据保持一致：屏上真的有画面 + 保留开关打开。
   val retainIntent=onScreenPicture&&(beforeRetune!=null||app.prefs.keepLastFrame)
   // 只有「出画解码器真的是 4K」才禁止双槽：单 UHD 硬解块不能新旧同时占。
   // 拿上一次路由切换时的 previousUhd 判会在 1080→4K 时误封双槽，拿 uhd 判
   // 又会在「失败一跳把 4K 保留层留住」时误放行两个 4K 解码器。
   // 只有 4K HDR↔4K HDR（needsTuneCard）才禁止双槽：那是唯一单 UHD/HLG
   // 硬解块无法同时跑两路的组合。4K SDR 机型实测可双槽、4K SDR↔4K HDR
   // 用户希望保帧，都要放行 keepSurfaceHandoff，否则画面层会锁死在单槽
   // （attach 新 player 时 clearVideoSurfaceView 清掉旧帧 → 闪黑）。
   // 现在 needsTuneCard 已恒为 false（4K HLG↔HLG 实测也能保帧），所以这里
   // 直接跟随 retainIntent —— 只要用户要保帧且屏上有画面，就放开双槽交接。
   // 不要在这里再叠一层 needsTuneCard 判断：那会让 HLG↔HLG 重新退回单槽。
   keepSurfaceHandoff=retainIntent
   // 每一跳重新记账：只有下面 attemptPrepared 里真的放掉了旧解码器才置 true。
   // 界面用它决定台标卡是「立刻盖」还是「等 320 ms 再盖」。
   retainedDecoderReleased=false
  }
  if(routeChanged){pendingHdrTransfer=0;previousUhd=outgoingUhd;previousHdrTransfer=activeHdrTransfer;activeHdrTransfer=0;deferCancelled=false;ready=false;rendered=false;videoWidth=0;videoHeight=0;targetVideoWidth=0;targetVideoHeight=0;videoAspect=0f;uhd=false}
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
  // reuseRendered4k (debug) also lands here: same instance, new source, decoder
  // flushed behind the 4K transition card.
  val reuse=reuseEligible&&old!=null
  retargetInFlight=false
  var cached=if(replay==null&&decoderPreferences.defaultSelection)preloadPool.take(channel.id,index)else null
  // 预热的线路未必等于 preferredRoute（健康度会变）：只要同一频道有就绪的预热，
  // 用它那条线路起播比重新探测快 0.5 s，且 key 相同不占新额度。
  if(cached==null&&replay==null&&decoderPreferences.defaultSelection){
   val warmRoute=preloadPool.routeIndex(channel.id)
   if(warmRoute!=null&&warmRoute!=index&&warmRoute in channel.playbackRoutes.indices)cached=preloadPool.take(channel.id,warmRoute)
  }
  if(cached!=null&&cached.routeIndex!=index)routeIndex=cached.routeIndex
  val target=if(reuse){retargetReuses++;checkNotNull(old)} else makePlayer()
  activePlayer=target;playerSerial=tuneSerial;surfaceHasFrame=false;activePainted=false
  if(cached!=null){warmHits++;if(cached.ready)warmReadyHits++}else warmMisses++
  runCatching{android.util.Log.w("NextTVWarm","tune ch=${channel.name}#${channel.number} idx=$index replay=${replay!=null} cached=${cached!=null} pool=${preloadPool.existing(channel.id)?.let{"r${it.routeIndex}/ready=${it.ready}/failed=${it.failed}"}?:"none"} ready=${preloadPool.readyIds().size} entries=${preloadPool.size()} refRoute=${preloadPool.routeIndex(channel.id)}")}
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
  if(reuse){/* 同一个实例继续用：既不 pause 也不 release */;keepSurfaceHandoff=false}
  // Exactly one outgoing player may stay alive: the one whose frame is still on
  // screen. Anything older is released first, and the slot is flushed the moment
  // the incoming player paints, so at most two decoders ever exist at once.
  else if(keepOld&&old!=null&&activePaintedBefore){
   flushRetained()
   // Only free the outgoing UHD decoder when the *incoming* route is also expected
   // to be UHD. A blind early release on every previousUhd tune made 4K→1080/720
   // flash black (retained surface cleared before the lighter channel painted).
   val handoffMode=uhdHandoffMode()
   // Mode 2 keeps the outgoing decoder alive on purpose (lab comparison): GRM must
   // preempt it, which costs ~5 s and often kills both codecs.
   // 判据必须是「双方都是 4K」：1080→4K 的旧解码器不占 UHD 块，放掉它只会让
   // 旧图层立刻丢帧（SurfaceFlinger 0.2–0.3 s 内丢最后一帧），而新 4K 首帧
   // 要 1–2 s —— 用户实测「所有层级换台都黑 1 秒」就是从这里来的。
   if(needsEarlyDecoderRelease(targetUhd,outgoingUhd)&&handoffMode!=2){
    // MT5879 只有一个 UHD HEVC 硬解块：旧解码器活着时，新 4K 必须等 GRM 抢占，
    // 实测要 5 s 左右，而且经常把新旧两路一起打死（old AVC 0x80001013 + new
    // HEVC 0x80001000）。所以这里必须立刻放掉旧解码器。
    // 关键：放掉的是 player，不是 surface。双槽里 outgoing 层只 showRetained()、
    // 从不重绑 player，SurfaceView 的最后一个 buffer 仍留在合成里，画面不会被清。
    // （c405e14 把 keepSurfaceHandoff 一起置 false，等于把双槽关了、让新 player
    // 回到同一块 surface 上，旧画面才被顶掉变成石墨卡。）
    android.util.Log.w("NextTVSwitch","release retained for →UHD tune (single codec, dual kept) outUhd=$outgoingUhd ch=${channel.name}")
    runCatching{old.pause()}
    runCatching{old.release()}
    retainedPlayer=null;retainedUhd=false
    keepSurfaceHandoff=true
    retainedDecoderReleased=true
   }else{
    runCatching{old.pause()};retainedPlayer=old;retainedUhd=activeUhdAtTune
    keepSurfaceHandoff=true
   }
  }
  // 失败重试：old 是没出过画的那一跳（空壳），屏上的画面属于更早一台的保留层。
  // 只放掉失败播放器，保留层和双槽交接不动；否则这次重试会先把唯一在屏的
  // 画面冲掉，用户看到「失败一次之后，下一次换台先黑一下」。
  else if(keepOld&&retainedPlayer!=null){
   android.util.Log.w("NextTVSwitch","keep retained layer over failed tune ch=${channel.name}#${channel.number} route=$index")
   runCatching{old?.release()}
   // 4K 目标 + 保留层也是 4K：那块保留解码器必须现在放掉，否则单 UHD 硬解块
   // 被它占着，新 4K 永远初始化不出画（保留层最后 buffer 仍在，画面不受影响）。
   if(needsEarlyDecoderRelease(targetUhd,retainedUhd)&&uhdHandoffMode()!=2){
    android.util.Log.w("NextTVSwitch","release retained 4K decoder over failed →UHD tune ch=${channel.name}")
    runCatching{retainedPlayer?.pause()}
    runCatching{retainedPlayer?.release()}
    retainedPlayer=null;retainedUhd=false
    retainedDecoderReleased=true
   }
   keepSurfaceHandoff=true
  }
  else{flushRetained();old?.release();keepSurfaceHandoff=false}
  if(reuse){
   // The same instance is about to be handed a new source: drop the listeners of
   // the previous attempt, or every 4K retarget stacks another set on it.
   statsListener?.let{runCatching{target.removeAnalyticsListener(it)}}
   attemptAnalyticsListener?.let{runCatching{target.removeAnalyticsListener(it)}}
   attemptPlayerListener?.let{runCatching{target.removeListener(it)}}
  }
  val playbackStats=androidx.media3.exoplayer.analytics.PlaybackStatsListener(false){_,_->};statsListener=playbackStats;target.addAnalyticsListener(playbackStats)
  val attemptAnalytics=object:androidx.media3.exoplayer.analytics.AnalyticsListener {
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
     mediaLoadData.trackFormat?.let{f->if(f.width>0&&f.height>0){targetVideoWidth=f.width;targetVideoHeight=f.height}}
     mediaLoadData.trackFormat?.bitrate?.let{rate->if(rate>0)peakVideoBitrate=maxOf(peakVideoBitrate,rate)}
     // 首帧之前就告诉界面目标是不是 HDR：界面要靠它提前把窗口切到 HDR 显示模式，
     // 让面板的模式切换发生在遮罩下面，而不是等首帧之后才切（那时遮罩可能已撤）。
     mediaLoadData.trackFormat?.colorInfo?.colorTransfer?.takeIf{it==androidx.media3.common.C.COLOR_TRANSFER_HLG||it==androidx.media3.common.C.COLOR_TRANSFER_ST2084}?.let{pendingHdrTransfer=it;android.util.Log.w("NextTVSwitch","hdr hint transfer="+it+" ch=${current.name}#${current.number}")}
    }
   }
  }
  attemptAnalyticsListener=attemptAnalytics;target.addAnalyticsListener(attemptAnalytics)
  val playerListener=listen(target,serial);attemptPlayerListener=playerListener;target.addListener(playerListener);target.volume=1f;target.playWhenReady=foreground&&autoplay
  loadingJob=scope.launch{delay(500);if(serial==tuneSerial&&!ready)loading=true}
  watch(serial)
  if(cached!=null){preloadPool.adopt(cached);target.setMediaSource(cached.source);target.prepare();target.playWhenReady=foreground&&autoplay;return}
  prepareJob=scope.launch{
   try{val media=sourceFactory.create(channel,index,replay);ensureActive();if(serial==tuneSerial&&!closed){val position=pendingPosition;pendingPosition=null;if(position!=null)target.setMediaSource(media,position)else target.setMediaSource(media);target.prepare();target.playWhenReady=foreground&&autoplay}}
   catch(e:CancellationException){throw e}catch(e:Exception){failWithReason(e.javaClass.simpleName,playbackFailureMessage(e),serial,isDefinitiveRouteFailure(e),isSourcePayloadFailure(e),isMalformedPayloadFailure(e))}
  }
 }
 private fun failed(message:String,serial:Int,definitive:Boolean=false,sourceSide:Boolean=false,skipRetry:Boolean=false){
  if(closed||serial!=tuneSerial||recovering||!foreground)return
  // 这一跳已经判失败：预热可以重新申请额度（新一跳会再次置位）。
  GatewayQuota.setTuneInFlight(false)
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
    failed(message,serial,definitive,sourceSide,skipRetry)
   }
   return
  }
  // 5xx / 429 / 「播放源服务器异常」：并发太高时网关的临时回执，不是坏台。
  // 手机实测 20:51:58 起 CCTV11→CCTV10→CCTV9 连续 503，跳台阶梯把它们当坏台
  // 一路跳到 CCTV8：22 秒、跳过 4 个台、用户按一次上键却换了 4 次。
  // 同一个 URL 用 curl 单独请求立刻 200 —— 所以这里必须**原位安静重试**，
  // 期间把预热/快检硬关（跳台窗口本来就关，这里是再多保一条额度），绝不跳台。
  if(AutoRecoveryPolicy.isServerBusyText(message)&&serverBusyRetries<AutoRecoveryPolicy.SERVER_BUSY_MAX_RETRIES){
   val attemptNo=serverBusyRetries+1
   val delayMs=AutoRecoveryPolicy.SERVER_BUSY_RETRY_DELAY_MILLIS*attemptNo
   serverBusyRetries++
   quietRecovery=true;loading=true;error=""
   waitReason=WaitReason.RETRYING
   GatewayQuota.setFailoverActive(true)
   android.util.Log.w("NextTVSwitch","busy-retry#$attemptNo in ${delayMs}ms ${current.name}#${current.number} reason=$message")
   retryJob?.cancel()
   retryJob=scope.launch{
    delay(delayMs)
    if(closed||serial!=tuneSerial||!foreground)return@launch
    GatewayQuota.setFailoverActive(false)
    if(offline()||networkLost){waitForNetwork();return@launch}
    quietRecovery=false;waitReason=WaitReason.NONE
    attempt(current,routeIndex,requestedAutoplay)
   }
   return
  }
  // 网关限流文案不是频道故障，也绝不能变成红卡。真机响应日志里它出现的时机是
  // 高密度换台把窗口顶穿，网关自己说 5 秒恢复；所以这里原位安静重试，界面退回
  // 「正在连接」，既不打断观众，也不再显示「咪咕视频：短时间内连续请求了…」。
  if(AutoRecoveryPolicy.isGatewayThrottleText(message)){
   // 网关已经暂停解析：从这一刻起全局静默 5.5 s（前台也压住）。时间窗里每多发
   // 一次请求都在给它续命，实测 0.9/1.8 s 的重试把暂停拖到 9.1/18.1 s。
   GatewayQuota.markThrottled()
   quietRecovery=true;loading=true;error=""
   // 限流是原位等待，不是跳台：必须清掉上一轮残留的假进度「正在寻找可用频道 N/5」，
   // 并让卡副标题显示「线路繁忙，稍后自动恢复」，而不是误导用户以为在跳台。
   failoverHint=""
   waitReason=WaitReason.THROTTLED
   retryJob?.cancel()
   retryJob=scope.launch{
    delay(AutoRecoveryPolicy.THROTTLE_RETRY_DELAY_MILLIS)
    if(closed||serial!=tuneSerial||!foreground)return@launch
    quietRecovery=false;waitReason=WaitReason.NONE
    if(offline()||networkLost){waitForNetwork();return@launch}
    attempt(current,routeIndex,requestedAutoplay)
   }
   return
  }
  // The gateway in front of this source refuses a burst of sessions with a
  // text body ("暂不支持...") and answers the same channel normally a few seconds
  // later - that is why a manual re-zap of the very same channel plays again.
  // So retry in place first: hopping away or blaming the device would both be
  // wrong, and the viewer would lose the channel they actually asked for.
  val throttled=AutoRecoveryPolicy.isGatewayThrottleText(message)
  if(sourceSide&&definitive&&!zapping()&&AutoRecoveryPolicy.canRetryUnplayableSource(sourceRetries,throttled)){
   val attemptNo=sourceRetries+1
   val delayMs=AutoRecoveryPolicy.sourceRetryDelayMillis(sourceRetries,throttled)
   sourceRetries++
   android.util.Log.w("NextTVSwitch","source-retry#$attemptNo in ${delayMs}ms ${current.name}#${current.number} reason=$message")
   retryJob?.cancel()
   retryJob=scope.launch{
    delay(delayMs)
    if(closed||serial!=tuneSerial||!foreground)return@launch
    if(offline()||networkLost){waitForNetwork();return@launch}
    attempt(current,routeIndex,requestedAutoplay)
   }
   return
  }
  // 源侧 payload 坏（网关回了一段文本、清单被截断）不再单开一条「5 秒窗口内最多
  // 2 跳」的旁路：那条旁路和下面的 browsing 判断互相抵消，正是「按一下换到坏台
  // 直接退回首页」的来源。现在统一交给跳台阶梯处理。
  // Both the player callback and the prepare/resolve exception path converge
  // here. Mark the route that actually failed before the retry job advances
  // current/routeIndex; otherwise the 404 card stays visible until the next
  // five-minute idle sweep.
  // 只有「确证线路坏」才写健康库（404/403/410、格式不支持）。源侧 payload 问题
  // 天然是暂时的（网关限流文案、被截断的清单），标死它会让一次故障把好几个频道
  // 打成「不可用」从列表里隐藏掉。断网时也不写，避免整批台被误标。
  if(definitive&&!sourceSide&&!offline()&&!networkLost)currentRoute?.let(RouteHealth::markPlaybackDefinitiveFailure)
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
  // 线路优先：本台还有别的线路就先换线路。换线路几乎无感，也不占「跳台」的次数。
  if(nextRoute!=null){
   retryJob=scope.launch{
    delay(if(routeCount==1)1000 else 300)
    if(closed||serial!=tuneSerial||!foreground)return@launch
    if(offline()||networkLost){waitForNetwork();return@launch}
    attempt(channel,nextRoute)
   }
   return
  }
  // 本台一条能走的线路都没有了：跳邻居（3 次快跳 + 2 次巡航）。
  exhausted+=channel.id
  beginFailover(channel,message,serial)
 }

 /**
  * 跳台决策：本轮故障里已经跳了几台，现在这一段能不能发。
  *
  * 三件事不能混： [AutoRecoveryPolicy.HopPhase.FAST] 立刻跳、额度上给用户留一条；
  * [AutoRecoveryPolicy.HopPhase.WAIT] 快跳额度用完了但用户可能还在按，一句话都不说，
  * 等他停手再继续；[AutoRecoveryPolicy.HopPhase.CRUISE] 用户已经停手，继续跳，
  * 但要在过渡卡上显示进度，而不是让画面无声无息地换来换去。
  */
 private fun beginFailover(channel:Channel,message:String,serial:Int){
  val now=android.os.SystemClock.elapsedRealtime()
  val idle=if(lastBurstPressAt<=0L)Long.MAX_VALUE else now-lastBurstPressAt
  when(AutoRecoveryPolicy.hopPhase(failoverHops,idle,app.prefs.preloadMode)){
   AutoRecoveryPolicy.HopPhase.NONE->{giveUpFailover(channel,message);return}
   AutoRecoveryPolicy.HopPhase.WAIT->{
    // 用户可能还在连按：这一轮先不说话。等他停手 2.5 s 后以巡航段继续，
    // 那时候等待不落在他的手指上。
    failoverJob?.cancel()
    failoverJob=scope.launch{
     delay((AutoRecoveryPolicy.HOP_CRUISE_DELAY_MILLIS-idle).coerceAtLeast(50L))
     if(closed||serial!=tuneSerial||!foreground)return@launch
     beginFailover(channel,message,serial)
    }
    return
   }
   else->{}
  }
  val phase=AutoRecoveryPolicy.hopPhase(failoverHops,idle,app.prefs.preloadMode)
  failoverTried+=channel.id
  val next=nextFailoverTarget(channel)
  if(next==null){giveUpFailover(channel,message);return}
  // 跳台期间硬关预热/快检：否则等额度时又被插一条预热，4 s 的等待会变成 9 s。
  GatewayQuota.setFailoverActive(true)
  // 快跳阶段只占 4 条，永远给用户留 1 条；巡航阶段才允许用满窗口。
  val wait=GatewayQuota.acquireHop(next.id,phase==AutoRecoveryPolicy.HopPhase.FAST)
  if(wait<0L){giveUpFailover(channel,message);return}
  if(wait>0L){
   if(failoverQuotaWaits>=AutoRecoveryPolicy.HOP_QUOTA_RETRIES){giveUpFailover(channel,message);return}
   failoverQuotaWaits++
  }else failoverQuotaWaits=0
  failoverHops++
  // 跳台是 HOPPING 态：快跳段 failoverHint 为空 → 卡副标题回退「正在切换」，
  // 巡航段填入「正在寻找可用频道 N/5」。与限流/重试态互斥，不会串台。
  waitReason=WaitReason.HOPPING
  failoverHint=if(phase==AutoRecoveryPolicy.HopPhase.CRUISE)AutoRecoveryPolicy.hopSubtitle(failoverHops-1) else ""
  android.util.Log.w("NextTVSwitch","hop#$failoverHops ${phase.name} ${channel.name}#${channel.number} -> ${next.name}#${next.number} wait=${wait}ms reason=$message")
  // 跳台期间绝不留下 error：非空 + startLive 会直接把用户踢回首页，那是比红卡
  // 更刺眼的「不无感」。
  error="";loading=false;quietRecovery=true
  failoverJob?.cancel()
  failoverJob=scope.launch{
   delay(wait.coerceAtLeast(AutoRecoveryPolicy.HOP_DELAY_MILLIS))
   if(closed||serial!=tuneSerial||!foreground)return@launch
   if(offline()||networkLost){waitForNetwork();return@launch}
   recoveryBudget.reset();videoFailedRoutes.clear()
   manualDecoderMode="auto";manualDecoderMime=null;lastVideoFormat=null
   // 落点优先用已经预热的那条线路：take 命中就是预加载源直接起播，
   // 而且 key 相同意味着网关窗口里不会再开一条新额度。
   val warmRoute=preloadPool.routeIndex(next.id)?.takeIf{it in next.playbackRoutes.indices}
   val index=warmRoute?:preferredRoute(next)
   recovery.reset(index)
   attempt(next,index)
  }
 }

 /** 沿最后一次按键方向取下一个「本轮没试过、看起来可用」的台。 */
 private fun nextFailoverTarget(channel:Channel):Channel?{
  val ordered=app.channels.displayChannels
  val hide=app.prefs.hideUnavailableRoutes
  val fresh=fallbackCandidates(channel,ordered).filter{it.id!=channel.id&&it.id !in failoverTried}
  val usable=fresh.filter{!hide||RouteHealth.isChannelAvailable(it)}
  // 预热失败只是提示，绝不能因此把唯一候选也丢掉——否则一个过期的预热结果
  // 会让本来可恢复的 404 变成「没有可用频道」，却一次 HTTP 都没发。
  val alive=usable.filterNot{preloader.confirmedUnavailable(it)}
  // 已预热就绪的台排第一：它的 key 已经在网关窗口里，跳过去不占新额度，
  // 还能直接 take 到预加载源（起播 ~0.4 s）。这是 A′ 的核心收益。
  alive.firstOrNull{preloadPool.isReady(it.id)}?.let{return it}
  return alive.firstOrNull()?:usable.firstOrNull()
 }

 /**
  * 真正走不动了才说话。
  *
  * 文案不含技术码（「播放源的媒体或清单格式有误」这类话对观众没有意义），只
  * 说清两件事：试了几个频道、下一步该怎么办。
  */
 private fun giveUpFailover(channel:Channel,message:String){
  quietRecovery=false;failoverHint="";waitReason=WaitReason.NONE
  GatewayQuota.setFailoverActive(false)
  runCatching{player.pause()}
  val tried=failoverTried.size
  val channels=app.channels.channels
  val fused=tried>0&&failoverTried.all{id->channels.firstOrNull{it.id==id}?.sourceId==channel.sourceId}
  error=when{
   fused->"订阅源暂时无法播放，已自动尝试 $tried 个频道\n可在订阅设置里检查该源，或换其他源后再试"
   tried>0->"附近 $tried 个频道都无法播放，可稍后重试或切换到其他频道"
   else->message.ifBlank{"频道暂不可用，可稍后重试"}
  }
  android.util.Log.w("NextTVSwitch","failover-giveup hops=$failoverHops tried=$tried fused=$fused reason=$message")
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
  // 用户按键夺回方向盘：取消还在等额度/等停手的自动跳台。
  failoverJob?.cancel();failoverJob=null;waitReason=WaitReason.NONE
  GatewayQuota.setFailoverActive(false)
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
  if(newRun){beginBurst();freezeForZap()}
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
  failoverJob?.cancel();failoverJob=null;waitReason=WaitReason.NONE
  lastManualZapAt=android.os.SystemClock.elapsedRealtime()
  burstAnchor=null;burstSteps=0;zapTarget=null;zapPreviewJob?.cancel()
  // A drawer row change that lands while the previous row is still preparing is
  // the same situation as a burst retarget: nothing of it is on screen yet, so
  // the in-flight player can just be handed the new source.
  if(channel.id!=current.id)tuneWithFloor(channel) else if(zapFrozen)restoreFromFreeze()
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
 /**
  * True between the first press of a run and the landing tune.
  *
  * A run now has exactly two states, never a chain of intermediate sessions:
  * press start -> the outgoing stream is closed and its last frame is frozen
  * on screen; presses stop -> one tune to the channel the viewer stopped at.
  * Nothing is loaded for the channels passed through, so a 20-key hold leaves
  * one session on the gateway instead of one per hop.
  */
 private var zapFrozen=false
 /** Last moment a tune was handed to the gateway; enforces [ZapBurstPolicy.MIN_TUNE_GAP_MILLIS]. */
 private var lastTuneIssuedAt=0L
 private var deferredTune:Channel?=null
 private var tuneFloorJob:Job?=null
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
  // 第一次按键也不开流。整串连按只落一次台：第一键只负责「关掉当前台的请求 +
  // 把最后一帧冻在屏幕上」（见 freezeForZap），之后每一键只推进 OSD 计数；
  // 按键抬起（zapKeyUp）后由 commitBurst 落台。这里只留一个长兜底，防止某些
  // 遥控器/红外吞掉 UP 事件时整串永远冻在那一帧上。
  burstCommitJob=scope.launch{
   delay(ZapBurstPolicy.BURST_FALLBACK_MILLIS)
   if(!closed&&burstAnchor?.id==anchor.id)commitBurst(anchor)
  }
 }
 /**
 * A vertical key is physically down: cancel any pending landing.
 *
 * This is the second half of the "长按会加载中途台" bug. A remote reports
 * ACTION_DOWN with a growing repeatCount for the whole hold, and different
 * remotes repeat every 100–800 ms. The fixed 320 ms settle therefore expired
 * between two repeats, the run landed on an intermediate channel, and the next
 * repeat started a new run and tuned again — exactly「先停当前台 → 加载邻近台 →
 * 落台再加载」. While the key is down nothing may land; the fallback above only
 * covers a lost UP.
 */
 fun zapKeyDown(){
  if(closed||burstAnchor==null)return
  burstCommitJob?.cancel()
  val anchor=burstAnchor?:return
  burstCommitJob=scope.launch{
   delay(ZapBurstPolicy.BURST_FALLBACK_MILLIS)
   if(!closed&&burstAnchor?.id==anchor.id)commitBurst(anchor)
  }
 }
 /**
 * The key was released: land the run on the channel under the cursor.
 *
 * A settled pause keeps rapid taps coalesced (a second press inside
 * [ZapBurstPolicy.SETTLE_MILLIS] cancels the landing and keeps stepping), while
 * a real hold lands immediately after the release instead of loading every
 * channel it passed through.
 */
 fun zapKeyUp(){
  if(closed)return
  val anchor=burstAnchor?:return
  burstCommitJob?.cancel()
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
  if(target.id==current.id){
   // UP/DOWN 净 0 步：没有要落的新台，但当前台的请求在 freeze 时已经关了，
   // 必须把原台重新打开，否则画面会一直冻在那一帧上。
   if(zapFrozen)restoreFromFreeze()
   return
  }
  tuneWithFloor(target)
 }
 /**
  * Freeze the picture at the start of a run: close the outgoing request but keep
  * the last painted frame, so the viewer sees「画面定住 + 信息栏在滚」而不是黑屏，
  * and the gateway sees no new session until the keys stop.
  *
  * The surface keeps its last buffer after stop(), so nothing has to be copied or
  * re-attached (this is also why 4K — where PixelCopy returns black — behaves the
  * same as 1080/720 here). Stall watchdogs and loading timers are cancelled first
  * so a frozen frame can never be read as a stall and turned into an error card.
  */
 private fun freezeForZap(){
  zapFrozen=true
  paused=false
  // 预热是另一个请求源：连按期间它必须停手，不能一边冻结一边给邻居开流。
  warmJob?.cancel();clearWarm()
  timeoutJob?.cancel();loadingJob?.cancel();stableJob?.cancel()
  loading=false;quietRecovery=false
  if(rendered&&!closed){
   runCatching{player.playWhenReady=false}
   // 只暂停，绝不 stop()：stop() 会释放 MediaCodec，Surface 立刻被擦成黑，之后
   // 「换台保留画面」抓到的就是一张全黑位图（实测长按期间整块视频区变黑，还盖上了
   // 「正在切换」过渡卡）。暂停保留解码器与最后一帧，同时加载器在缓冲打满后就不再
   // 向网关取片，等于「不再有请求」，两件事同时满足。
   runCatching{player.pause()}
   SurfaceTrace.set("zap-freeze gen=$tuneSerial")
  }
 }
 /** Open the original channel again after a run that ended where it started. */
 private fun restoreFromFreeze(){
  if(!zapFrozen)return
  zapFrozen=false
  if(closed||!foreground)return
  attempt(current,routeIndex,true)
 }
 /**
  * Opens a session on the gateway, but never sooner than
  * [ZapBurstPolicy.MIN_TUNE_GAP_MILLIS] after the previous one.
  *
  * Measured against the proxy: six different channels pass in any ~10 s window,
  * the seventh answer is "短时间内连续请求了 N 个不同频道…已暂停解析" and every
  * following channel keeps failing for a few seconds. Merging presses into one
  * tune already removes most of that traffic; this floor removes the rest for a
  * viewer who presses slowly enough that each press starts its own run.
  *
  * A commit that arrives too early is not dropped: the newest destination is
  * kept and lands when the floor has elapsed, so a run always ends on the
  * channel the viewer stopped at, at most one floor late.
  */
 private fun tuneWithFloor(target:Channel){
  // Nothing of the outgoing tune is on screen yet, so its player can be handed
  // the new source instead of paying for a new one (see attempt()).
  retargetInFlight=!rendered
  val now=android.os.SystemClock.elapsedRealtime()
  val wait=(ZapBurstPolicy.MIN_TUNE_GAP_MILLIS-(now-lastTuneIssuedAt)).coerceAtLeast(0L)
  if(wait==0L){
   tuneFloorJob?.cancel();deferredTune=null
   lastTuneIssuedAt=now
   tuneChannel(target)
   return
  }
  deferredTune=target
  android.util.Log.i("NextTVSwitch","tune-deferred ${wait}ms -> ${target.name}#${target.number}")
  tuneFloorJob?.cancel()
  tuneFloorJob=scope.launch{
   var remaining=wait
   // 关键：地板只能推迟落台，不能在「还在按」的时候落台。
   // 真机响应侧日志坐实过这件事——一次 3 秒的长按里，2 秒地板到点就把 4K 台
   // 落了下去，网关在按键尚未松手时收到了 /relay/…4k.m3u8 与 /ysp-cast/media。
   // 观众的理解是「换台过程中不该碰网关」，所以这里等按键真正停下来
   // （最后一个键之后 SETTLE_MILLIS 内没有新键）再提交；连按期间零请求。
   while(true){
    delay(remaining)
    if(closed)return@launch
    val dest=deferredTune?:return@launch
    if(dest.id==current.id){deferredTune=null;return@launch}
    val idleFor=android.os.SystemClock.elapsedRealtime()-lastBurstPressAt
    if(burstAnchor!=null&&lastBurstPressAt>0L&&idleFor<ZapBurstPolicy.SETTLE_MILLIS){
     remaining=ZapBurstPolicy.SETTLE_MILLIS-idleFor
     continue
    }
    deferredTune=null
    retargetInFlight=!rendered
    lastTuneIssuedAt=android.os.SystemClock.elapsedRealtime()
    tuneChannel(dest)
    return@launch
   }
  }
 }
 /** True while a run of presses is still in flight: the gateway must stay quiet. */
 private fun zapping():Boolean =
  burstAnchor!=null&&lastBurstPressAt>0L&&
   android.os.SystemClock.elapsedRealtime()-lastBurstPressAt<ZapBurstPolicy.BURST_HOLD_MILLIS
 private fun cancelZapBurst(){
  burstAnchor=null
  burstSteps=0
  zapFrozen=false
  zapTarget=null
  zapPreviewJob?.cancel()
  burstCommitJob?.cancel()
  tuneFloorJob?.cancel()
  deferredTune=null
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
  // 每轮预热都同步档位：应用启动时 applyPreloadSetting 未必被调用过，
  // 而 mode 3 双预热 / mode 0 全关都依赖闸门按档位放行。configure 幂等，
  // 且不动已有记账，重复调用安全。
  GatewayQuota.configure(app.prefs.preloadMode)
  // 换台进行中只做 OSD 预览，不碰网关：预热邻居会在一次长按里叠出好几路
  // 会话，正是把上游打成限流（返回错误文本）的那股流量。
  if(zapping())return
  // 4K 只在起播未稳定前让路；稳定后仍只预热 1 个邻居，且默认浅预热。
  // 深预热要链路明显有余量（≥3× 当前 4K 码率且已缓冲 ≥8 s）才开启，
  // 这样"能预加载"与"不影响当前换台/播放"才不冲突。
  if(uhd&&!uhdSettled)return
  // 落台后先安静 2.5 s 再预热：这段时间的窗口额度必须留给可能到来的连按，
  // 否则「坐一个台看几秒→再按下一台」会先被自己上一轮的预热堵住。
  val settle=GatewayQuota.WARM_QUIET_AFTER_TUNE_MILLIS-
   (android.os.SystemClock.elapsedRealtime()-lastTuneIssuedAt)
  if(settle>0L){
   delay(settle)
   // 冷却期间又换台了：这一轮预热作废，等新落台重新计时。
   if(closed||!foreground||zapping())return
  }
  val serial=tuneSerial
  val direction=direction
  preloader.warm(current.id,direction,shallowOnly=uhd&&!deepWarmAllowed()){
   serial==tuneSerial&&!closed&&foreground&&replay==null&&!offline()&&!loading&&!recovering
  }
 }
 /** 4K 深预热闸门：重缓冲后 10 分钟内一律只做浅预热，避免继续抢带宽。 */
 private fun deepWarmAllowed():Boolean{
  if(!uhd)return true
  // 实验开关：量「只预取不预解码」到底能不能把 4K→4K 的首帧压进 0.7 s。
  if(sysPropInt("debug.nexttv.deepuhd",0)==1)return true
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
  if(!value){failoverJob?.cancel();failoverJob=null;waitReason=WaitReason.NONE;GatewayQuota.setFailoverActive(false);val pendingRetune=retuneJob?.isActive==true;retuneJob?.cancel();stableJob?.cancel();resumeMain=if(pendingRetune||waitingForNetwork)requestedAutoplay else player.playWhenReady;if(!pendingRetune&&replay!=null&&player.currentPosition>0)resumePosition=player.currentPosition;if(LaunchPolicy.resetOnReturn(context))player.stop()else player.pause();prepareJob?.cancel();retryJob?.cancel();recovering=false;clearWarm();preloader.clearFailures();warmJob?.cancel();timeoutJob?.cancel()}
  else if(waitingForNetwork)resumeAfterNetworkWait()
  else{recoveryBudget.reset();if(player.playbackState==Player.STATE_IDLE||player.playerError!=null||(!ready&&!rendered)){pendingPosition=if(replay!=null)resumePosition else null;attempt(current,routeIndex,resumeMain)}else if(resumeMain){player.play();if(!ready)watch(tuneSerial);warmJob=scope.launch{delay(150);warm()}}}
 }
 fun release(){retuneJob?.cancel();GatewayQuota.setFailoverActive(false);network.unregister(networkCallback);stableJob?.cancel();uhdSettleJob?.cancel();if(active===this){active=null;app.channels.onChannelsChanged=null};closed=true;flushRetained();rateJob?.cancel();loadingJob?.cancel();timeoutJob?.cancel();prepareJob?.cancel();warmJob?.cancel();retryJob?.cancel();player.release();clearWarm();preloadPool.release()}
}
