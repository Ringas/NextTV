// SPDX-License-Identifier: GPL-3.0-only
@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
package com.nexttv.core.tv

import com.nexttv.core.log.LogTags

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
  /**
   * 三句失败文案只有一个出处，免得两个分支各写各的、说法越来越绝望。
   *
   * [MSG_ALL_ROUTES_DEAD] 是终态结论：这台每一条线路都走完了还是播不出来。
   * 它只能由 failed() 下——探到候选全坏、或某一条线路挂了，都不够格说这句话。
   */
  internal const val MSG_ROUTE_SWITCHING="线路不可用，正在切换"
  internal const val MSG_ROUTE_UNAVAILABLE="此线路暂不可用，请切换其他线路"
  internal const val MSG_ALL_ROUTES_DEAD="该频道所有线路均暂不可用"
  /**
   * 上游自报的等待到了这个量级，就不要再「原地退避」跟它讨价还价。
   *
   * 3 s 是分界：实测网关 503 的恢复窗口 ≤1 s，那种抖动值得立刻重试；而 429 +
   * `Retry-After: 12`、正文「冷却中 12 秒」是明确的点名，退避 1.5/2.5/4 s 只会在
   * 窗口里再撞三次。低于这个值仍走原来的短退避，避免把一次抖动拖成一次等待。
   */
  internal const val UPSTREAM_SAYS_WAIT_MS=3_000L
  /**
   * 整份订阅都试完了还是没台能播：这是「源」的问题，不是「这台」的问题。
   *
   * 以前这种情况也说「该频道所有线路均暂不可用」，观众会以为是自己运气差挑到了一个
   * 坏台，于是一个个点过去——而其实整个源都黑了，该做的是刷新订阅或换个源。
   */
  /** 单簇源整簇在冷却：不是「源里没台」，是「这家上游让我们歇一会儿」。 */
  internal const val HOP_COOLING_TEXT="上游正在冷却，请稍后重试"
  internal const val MSG_SOURCE_DEAD="该源当前没有可播放的频道，请刷新订阅或切换源"
  /** 上游额满（429/5xx）或接触预算用尽时的终态：只让人等，不让人换个台继续撞。 */
  internal const val MSG_SOURCE_BUSY="源站繁忙，请稍后重试"
  /** 正在按上游给的秒数等：这不是失败结论，别用「请稍后重试」把观众推去手按。 */
  internal const val MSG_SOURCE_HOLD="源站限流，正在等待恢复"
  /**
   * 播放器读到「正文不是清单」时给这条线路记多少可疑。
   *
   * 这类正文几乎都是网关的负缓存（「…链接请求失败…30 秒内暂停向官方请求」），
   * 属于「这会儿没源」，不是「这条线路坏了」。旧值沿用 10 分钟，等于把上游说的
   * 30 秒升级成 10 分钟：同族另一档还活着的线路随后排不上，整台被判死、自动跳到
   * 别的簇，而观众手动点回来又能播。可疑只该覆盖一个负缓存周期。
   */
  private const val PLAYER_BODY_SUSPECT_MS=60_000L
  /** 同一个族在一次自救链里最多用几次；总量仍受 AutoRecoveryPolicy 的硬额度约束。 */
  private const val HOP_PER_FAMILY=1
  /** 多久之内被拒的族算「刚拒过我们」，挑台时必须避开。 */
  private const val HOP_AVOID_FRESH_MS=6_000L
  /** 一族占到全源这个比例，就认为结构层没分出信息，族过滤整档退化成顺序挑。 */
  private const val BROAD_FAMILY_SHARE_PERCENT=55L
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
 /** 会话创建时按初始线路预建的播放器；首次 attempt 配置一致时直接复用。 */
 private var pristinePlayer:ExoPlayer?=null
 private var pristineContext=""
 private var pristinePrefs=DecoderPreferences()
 private var pristinePin:Pair<Int,Int>?=null
 val player:ExoPlayer get()=checkNotNull(activePlayer)
 var routeIndex by mutableIntStateOf(0);private set
 val routeCount get()=current.playbackRoutes.size
 val currentRoute: ChannelRoute? get()=current.playbackRoutes.getOrNull(routeIndex)
 /** True while the player has not produced a stable first frame; background probes yield briefly. */
 val starting: Boolean get()=loading||!ready||!rendered
 val visibleRouteCount get()=visibleRouteIndices().size
 val visibleRouteIndex get()=visibleRouteIndices().indexOf(routeIndex).takeIf{it>=0}?:routeIndex.coerceIn(0,(routeCount-1).coerceAtLeast(0))
 val routeLabel get()=if(visibleRouteCount==0)"暂无可用线路" else "线路 ${visibleRouteIndex+1}"
 /** 线路徽标始终给出"当前第几条/共几条"：观众要靠它判断这个台有几条线、自己在哪条。
  *  只有整个台一条线路都没有时才回落到破折号。 */
 val routeBadgeIndex get()=visibleRouteIndex
 private fun visibleRouteIndices()=current.playbackRoutes.indices.toList()
 var loading by mutableStateOf(false);private set
 var quietRecovery by mutableStateOf(false);private set
 var error by mutableStateOf("");private set
 /** 与 error 分开的常驻说明（设备解不出超高清画面），只在新台/离开时清除。 */
 var uhdNote by mutableStateOf<String?>(null);private set
 /**
  * 自动跳台时的说明（A122）：只在这个台全坏、正自动跳到下一个时出现，白字无框，
  * 跳到的那台一出画就撤下。和 [uhdNote] 分开是因为 attempt() 会在每次换线开头
  * 清 uhdNote，而这句话必须在 attempt 之后仍然压得住屏。
  */
 var autoHopNote by mutableStateOf<String?>(null);private set
 var ready by mutableStateOf(false);private set
 var rendered by mutableStateOf(false);private set
 var tuneSerial by mutableIntStateOf(0);private set
 var aspect by mutableIntStateOf(initialAspect.coerceIn(0,ASPECT_MAX));private set
 /** Source display aspect from Media3; 0 until the first video size is known. */
 var videoAspect by mutableFloatStateOf(0f);private set
 /** Real decoded video size. Surface buffers must match it or 4K is cropped/scaled twice. */
 var videoWidth by mutableIntStateOf(0);private set
 var videoHeight by mutableIntStateOf(0);private set
 /** 当前视频轨帧率（未知为 0）：显示模式对齐/视频层帧率提示按它选 50/60。 */
 internal val videoFrameRate:Float get()=(activePlayer?.videoFormat?:lastVideoFormat)?.frameRate?.takeIf{it.isFinite()&&it>0f}?:measuredFrameRate
 /** HLS/TS 的 Format 常常没有 frameRate，用解码帧 PTS 间隔实测一个。 */
 private var measuredFrameRate by mutableFloatStateOf(0f)
 private var frameRatePrevPtsUs=Long.MIN_VALUE
 private val frameRateDeltas=ArrayDeque<Long>()
 private var frameRateEstimateLocked=false
 private fun resetFrameRateEstimate(){
  frameRatePrevPtsUs=Long.MIN_VALUE;frameRateDeltas.clear();frameRateEstimateLocked=false
  if(measuredFrameRate!=0f)measuredFrameRate=0f
 }
 private fun sampleVideoFrameRate(presentationTimeUs:Long){
  if(frameRateEstimateLocked||presentationTimeUs<=0L)return
  val prev=frameRatePrevPtsUs
  frameRatePrevPtsUs=presentationTimeUs
  if(prev==Long.MIN_VALUE)return
  val delta=presentationTimeUs-prev
  if(delta<=0L||delta>250_000L){frameRateDeltas.clear();return}
  frameRateDeltas.addLast(delta)
  while(frameRateDeltas.size>20)frameRateDeltas.removeFirst()
  if(frameRateDeltas.size<12)return
  // 用中位数而不是平均值：偶发一帧被渲染器跳过时，平均值会被拉低成 48/42，
  // 导致帧率提示来回跳；中位数仍稳定落在 20000us（50fps）。
  val sorted=frameRateDeltas.sorted()
  val median=sorted[sorted.size/2]
  val raw=1_000_000.0/median
  val snapped=snapFrameRate(raw)
  if(kotlin.math.abs(snapped-raw)>2.5f)return
  frameRateEstimateLocked=true
  scope.launch(Dispatchers.Main.immediate){if(!closed){measuredFrameRate=snapped;runCatching{android.util.Log.i(LogTags.DISPLAY,"measured frameRate=${snapped} raw=${"%.2f".format(raw)}")}}}
 }
 private fun snapFrameRate(raw:Double):Float {
  val candidates=floatArrayOf(23.976f,24f,25f,29.97f,30f,48f,50f,59.94f,60f,100f,119.88f,120f)
  return candidates.minByOrNull{kotlin.math.abs(it-raw)}?:raw.toFloat()
 }
 /** 电视面板声明的 HDR 能力（播放详情「屏幕HDR」用）。 */
 internal val displayHdrCapability:String get()=displayHdrLabel(context)
 /** True once the selected video track is 4K/UHD; drives preload/probe/surface policy. */
 var uhd by mutableStateOf(false);private set
 /** 4K is still in its settle window; preload/probe stay quiet until it is stable. */
 var uhdSettled by mutableStateOf(false);private set
 /** True only during the short 4K startup window, not for the whole playback. */
 internal val uhdSettling get()=uhd&&!uhdSettled
 /** 4K/8K 在本机放不出来时不再自动跳台：观众是主动按到这一台的，画面被换掉更糟。 */
 private var noHopThisTune=false
  /**
   * 兄弟出口一次换台只借一次。
   *
   * `/relay/x.m3u8` 与 `/ysp-cast/cast/x.m3u8` 互为兄弟：从前者借到后者，失败后
   * 又会把前者当兄弟借回来，于是两条死线在几十毫秒一轮里无限对打（新疆卫视实测
   * 30 秒内互跳 120 次，既不报错也不跳台）。兄弟出口是「主出口可能只是被拒了」
   * 的一次补救，不是重连通道，因此只许一次。
   */
  private var siblingUsed=false
 /** 本台已经起播过几条不同线路（一次上游接触记一次，规则 3 的预算单位）。 */
 private var tuneContacts=0
 /** 兜底重试（回到最好那条慢慢等）是否已经用掉。 */
 private var fallbackUsed=false
 /** 本轮快速失败走到了第几轮（0 表示还没触发过）。 */
 private var roundIndex=0
 /** 当前这条线路这次起播的时刻，分轮窗口从这里算。 */
 private var routeAttemptAt=0L
 private var uhdSettleJob:Job?=null
 /**
  * 本次运行里已经放过 4K 的频道 id。
  *
  * CCTV16 这类台的线路元数据里 resolution/routePixels 是空的（上游不给），于是
  * `uhdRoute` 判不出来，第一轮等待窗口就按普通台的自适应值（实测 1830ms）算——
  * 而 4K 从我们的中继拿首包本来就要 1.5–2.2 秒，第一次必被判「线路暂无响应」，
  * 观众看到的就是一次无谓的黑屏换线。放过一次 4K 就记住它，下一轮按 4K 的
  * 2500ms 窗口等。
  */
 private val uhdChannelIds=mutableSetOf<String>()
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
   val wasUhd=uhd
   uhd=isUhdVideo(width,height)
   // 尺寸一确认是超高清就立刻停掉已经跑起来的预热：warm() 可能在视频尺寸回调
   // 到达之前就按普通分辨率发出去了（实测 4K 台 dwell=2.19s 就已经在预热邻台）。
   if(!wasUhd&&uhd&&!uhdSettled){
    runCatching{android.util.Log.w(LogTags.UHD,"enter uhd ${width}x$height → warm paused")}
    yieldWarm("uhd")
    clearWarm()
    startUhdSettle(player,tuneSerial)
   }
   // 报出非超高清尺寸 = 这台设备这一路确实放出画了，之前那句「不支持超高清」作废。
   if(!uhd&&uhdNote!=null)uhdNote=null
   // A103：超高清尺寸一旦确认就钉住；这条线路明确报出 <1440p 才松手。
   if(height>=1440||width>=2560){
    if(uhdPin!=width to height){uhdPin=width to height;runCatching{android.util.Log.w(LogTags.PLANE,"pin learned ${width}x$height")}}
   }else if(uhdPin!=null){
    uhdPin=null;runCatching{android.util.Log.w(LogTags.PLANE,"pin cleared ${width}x$height")}
   }
   // A227：名字/清单猜错时，实际尺寸说了算——**但只在真的不是超高清时**撤掉，
   // 免得一条 1080p 线路被永久钉在 4K buffer 上。
   if(pinHint!=null&&height<1440&&width<2560){
    pinHint=null;runCatching{android.util.Log.w(LogTags.PLANE,"pin hint dropped ${width}x$height")}
   }
   // 网关 cast 清单只留 4 片（约 16 s），4K 一片 4.48 s / 17.7 MB：12 s 判死
   // 意味着一次抖动就被直接判死，4K 上放宽到 15 s。
   if(uhd&&stallTimeoutMillis<15_000L)stallTimeoutMillis=15_000L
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
  override fun onTransferEnd(s:androidx.media3.datasource.DataSource,d:androidx.media3.datasource.DataSpec,n:Boolean){
   if(!n)return
   val now=android.os.SystemClock.elapsedRealtime()
   if(d.uri.toString().substringBefore('?').endsWith(".m3u8",true))manifestAt=now
   else if(firstSegmentAt==0L)firstSegmentAt=now
  }
 }
 private val resources=context.getSystemService(Context.ACTIVITY_SERVICE) as android.app.ActivityManager
 private val sourceFactory=PlaybackSourceFactory(
  app,transfer,
  isCurrent={id,index,replayStart->current.id==id&&routeIndex==index&&replay?.start==replayStart},
  // playbackRoutes 里存的永远是 m3u 原地址（relay），cast 替换只活在这一轮解析里，
  // 所以「这次失败到底是 relay 还是 cast 的」只能从这里回传。
  onResolved={channelId,url->tuneResolvedChannel=channelId;tuneResolvedUrl=url},
 )
 private val preloader=PlaybackPreloader(app,resources,preloadPool,sourceFactory,::preferredRoute,::sweepDirection,
  isPlaying={rendered&&!loading&&!recovering})
 // 单槽：规范明确不做双槽；相邻台预热由 PlaybackPreloader 串行、错开 2 秒执行。
 // 4K 稳定前不预热：刚起播的超高清正在抢带宽与硬解，邻居预热会把它拖成卡顿；
 // 稳定 3 秒后由 startUhdSettle 重新拉起（预热模式为「关闭」时始终是 0）。
 private val warmSlots get()=if(app.prefs.preloadMode==0||uhdSettling)0 else 1
 private val lastGoodRoutes=mutableMapOf<String,String>()
 /** lastGoodRoutes 的时间戳（elapsedRealtime），用来判断这条"上次成功"还新不新。 */
 private val lastGoodAt=mutableMapOf<String,Long>()
 /** 30 分钟内播成功过的线路，可以直接起播、不必再竞速。 */
 private val HEALTHY_WINDOW_MS=30*60_000L
 // 扫台判定窗口：最后一次同向换台距今超过这个时间就不再算扫台，反方向预热恢复。
 private val SWEEP_WINDOW_MS=15_000L
 private fun routeKey(channel:Channel,index:Int)=channel.playbackRoutes.getOrNull(index)?.healthKey.orEmpty()
 private fun aspectKey(channel:Channel,index:Int)=channel.playbackRoutes.getOrNull(index)?.healthKey?.takeIf{it.isNotBlank()}?:"${channel.id}#$index"
 private val softwareAttempts=mutableSetOf<String>()
 private var tuneStarted=0L
 private var firstFrameMs=0L
 private var firstFrameBudgetMs=stallTimeoutMillis
 private var firstByteAt=0L
 // 起播时间拆到"playlist 往返"和"首段到达"两段：没有这个拆分，1.4 s 的冷启
 // 尾巴只能靠猜是播放列表慢还是首段慢。
 private var manifestAt=0L
 private var firstSegmentAt=0L
 // 本次起播是否吃到预热槽。基线只有累计计数（warmHits），缺每次起播的标记，
 // ZapStat 就没有 hit 字段可打。
 private var tuneWarmHit=false
 private var tuneWarmReady=false
 private var readyAt=0L
 /** 本轮解析出的最终地址，只在判断「cast 也失败了」时用。 */
 @Volatile private var tuneResolvedChannel: String?=null
 @Volatile private var tuneResolvedUrl: String?=null
 private var firstFrameAt=0L
 // Boundary between pulling and decoding: the first video sample handed to the
 // renderer, plus the decoder's own init cost reported by ExoPlayer.
 private var videoSampleAt=0L
 private var decoderInitAt=0L
 private var decoderInitMs=0L
 private var lastRebufferAt=0L
 // 码率自适应：一条流连续重缓冲说明这条线路的码率已经超过链路能力，降一档
 // 比继续硬扛更划算。每次起播重置，避免一次网络抖动之后永久停在低画质。
 private var sameRouteRetries=0
 private var sameRouteJob:Job?=null
 // 已经出过图之后的掉线重连次数。HLS 切段、上游偶发 5xx、被踢连接都会在播出
 // 当中抛一次 onPlayerError，这时画面上还是这一台的画面，绝不能当成「整台不能播」。
 private var frameLossRetries=0
 /** A100：4K 解码输出塌陷的自愈计数，见 guardUhdVideoStall()。 */
 private var uhdStallGuardAt=0L
 private var uhdStallRestarts=0
 /**
  * 掉帧计数器的上一次读数。`onDroppedVideoFrames` 给的是**累计**帧数与累计时长，
  * 直接拿累计值判塌陷，等于把「起播时 pin/configure 丢掉的那一整秒」当成了塌陷
  * （见 UhdCollapsePolicy.STARTUP_GRACE_MS）。所以这里记上一次读数，只判增量。
  */
 private var dropSeenFrames=-1
 private var dropSeenAtMs=0L
 /** 本次换台是否已经因为 4K 解码塌陷降过档，避免反复切换。 */
 private var uhdCollapseDowngraded=false
 /** A103：已确认的超高清尺寸。换线路不清，只有换台或新线路自己报出 <1440p 才清。 */
 private var uhdPin: Pair<Int,Int>? = null
 /**
  * A227：**首帧之前**就能确定的超高清尺寸（清单声明 / 台名线路名里的 4K·8K·UHD）。
  *
  * A103 的预钉只认"这条线路历史解出过 4K"，新源第一次播 CCTV4K 时历史为空，
  * 于是解码器先按 1080p 绑了 Surface，首帧后才 `pin learned → configure`：日志里
  * 那 3.97s 首帧的最后一步和「闪一下」都出在这里。这条提示让首帧之前就能钉住。
  */
 private var pinHint: Pair<Int,Int>? = null
 /** A215：这一轮实际交给播放器的 PCM 强制结果，只用于诊断埋点。 */
 private var pcmForced=false
 /** A103：视频层三档自愈的入口，由播放页挂载 SurfaceView 时注入。 */
 internal var videoPlaneRecovery: ((Int) -> String)? = null
 /**
  * 4K「有声无画」回读的入口，同样由播放页注入。
  *
  * 只在 [UhdBlankGuard] 判定值得怀疑时才会被调用；播放正常时一次都不读，
  * 因为像素回读会让 TCL 视频层退出厂商 overlay（见 A101）。
  */
 internal var videoPlaneProbeBlank: (((Boolean) -> Unit) -> Unit)? = null

 /**
  * A103：交给视频宿主的预钉尺寸。
  *
  * 已确认 4K 就用确认值；还没确认但线路历史里记着这条线解出过 4K，也先钉住。
  * 这样冷启动第一次进 4K 也能命中——解码器第一次绑 surface 就是 4K buffer，
  * 不会留下 setPortMode … err -1010，也就不会掉进 9–10fps 的 GPU 合成路径。
  */
 val videoPinSize: Pair<Int,Int>?
  get()=uhdPin ?: pinHint ?: prePinFor(current.playbackRoutes.getOrNull(routeIndex))

 private fun prePinFor(route: ChannelRoute?): Pair<Int,Int>?{
  if(route==null) return null
  return when(runCatching{app.channels.decodedClass(route)}.getOrNull()){
   ResolutionClass.UHD8K -> 7680 to 4320
   ResolutionClass.UHD4K -> 3840 to 2160
   else -> null
  }
 }
 // 观众自己按左右键（或在线路选择里点）选中的线路。为真时这条线路的命运由观众
 // 决定：它挂了就如实说「此线路暂不可用」，不许自动换到别的线路，也不许被
 // 竞速结果顶掉。出画或换台后自动失效。
 private var manualPick=false
 // 这次换台试过哪几条线。全试完仍然没画面时，文案要说「该频道所有线路均
 // 暂不可用」，而不是把最后一条的异常类名（例如「播放时发生未知错误」）
 // 当成结论丢给观众。
 private val triedRoutes=mutableSetOf<Int>()
 // 这一轮换台有没有用过「兜底再试一条」。缓存里的「可疑/已判死」只用来排先后，
 // 不用来决定「还有没有下一条」——否则一次偶发 403 就能让整台被判死。
 private var lastResortUsed=false
 // 观众是不是明确点了一个台（列表/侧栏），而不是在上下键连按翻台。
 // 明确点台时允许「所有线路都失败就跳下一台」，连按翻台时不允许，否则一秒
 // 内按过的三台会被自动跳成一串。
 private var intentionalPick=false
  // 自动跳台链进行中：跳过去的台不是观众点的，但也不该被「刚换台 2 秒保护」
  // 拦住——那条保护是给「观众正在按上下键连翻」用的。跳台链要能一直跳到能播的
  // 台为止（上限由 AutoRecoveryPolicy 的硬/软跳台额度管），所以这个标记让
  // 后续失败按「明确点台」同等待遇处理。观众一按遥控器就清掉。
  private var hopChain=false
 // 本次自救链「不该再碰」的族：刚失败那条线路的族、以及链上已经跳过的那一族。
 // 只在链内累积，链一结束（出画稳定/观众按键）就清空——否则一次坏源会把某一家
 // 上游永久拉黑，直到重启 App。
 private val hopAvoid=mutableSetOf<String>()
 // 本次自救链里每一族已经用掉几次（上限 HOP_PER_FAMILY，总量仍受硬额度管）。
 private val hopByFamily=mutableMapOf<String,Int>()
 // 本次自救链已经「等 → 重试」过几次（上限 HopWaitPolicy.MAX_AUTO_RETRIES）。
 private var hopWaits=0
 // 正在等的原因；非空表示屏幕上挂的是倒计时而不是错误结论。
 private var waitReason:HopPlanner.Reason?=null
 // 上一次「等一次」的日志指纹：同一原因、同一模式在 1.5 s 内重复打印只说明
 // 一次失败被两条路径各报了一遍（定时器确实重排，但总等待时长不变），不必刷两行。
 private var waitLogKey:String?=null
 private var waitLogAt:Long=0L
 private var countdownJob:Job?=null
 // planHop 的结果按「这一次落台 + 方向 + 已试集合大小」缓存：一轮失败里会问它三遍
 // （候选、推迟、等待），每次都遍历整份频道表重复算族不划算。
 private var hopPlanKey:String?=null
 private var hopPlanValue:HopPlanner.Plan?=null
 // 单线路退避期间的温和提示：不会被 attemptPrepared 的「起播即清空」冲掉。
 private var softNotice:String?=null
 private var rebufferCount=0
 private var downgradedThisTune=false
 private var peakVideoBitrate=0
 private var lastLoadMs=0L
 private var statsListener:androidx.media3.exoplayer.analytics.PlaybackStatsListener?=null
 // A238：换台时复用同一只 ExoPlayer。
 // 省掉的是 player / Renderer / AudioTrack / Surface 的重新初始化（电视实测 200~500ms，
 // 就是 ZapStat 里 ff 减去 pull+dec 的差额）。它不发起任何新请求，不吃 GatewayContactBudget。
 // 复用的前提是「解码配置一字不差」：软硬解、PCM 强制、4K 尺寸预钉、要避开的解码器集合，
 // 任何一项变了都必须重建，否则会用错解码器。
 private data class PlayerBuildKey(val prefs:DecoderPreferences,val pin:Pair<Int,Int>?,val emu:Boolean,val discouraged:Set<String>)
 private var builtKey:PlayerBuildKey?=null
 private var tuneReused=false
 private var softReuses=0
 private var attachedStats:androidx.media3.exoplayer.analytics.PlaybackStatsListener?=null
 private var attachedAnalytics:androidx.media3.exoplayer.analytics.AnalyticsListener?=null
 private var attachedListener:Player.Listener?=null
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
 private fun failWithReason(code:String,message:String,serial:Int,definitive:Boolean=false,unreachable:Boolean=false){
  if(closed||serial!=tuneSerial||recovering||!foreground)return
  recordFailure(code,message)
  failed(message,serial,definitive,unreachable)
 }
 /** 当前频道/线路/已解析格式是否属于超高清；返回 4000/2160/0。 */
 private fun currentUhdHeight(format:Format?=null):Int{
  val route=current.playbackRoutes.getOrNull(routeIndex)
  val px=route?.routePixels?:0L
  val fmtW=maxOf(format?.width?.takeIf{it>0}?:0,lastVideoFormat?.width?.takeIf{it>0}?:0)
  val fmtH=maxOf(format?.height?.takeIf{it>0}?:0,lastVideoFormat?.height?.takeIf{it>0}?:0)
  return UhdNotice.uhdHeight(px,current.name,fmtW,fmtH,videoWidth,videoHeight,uhd)
 }
 /** 设备确实解不出超高清：不论硬解还是允许的软解都失败后，统一收口到这一句。 */
 private fun failUhdUnsupported(serial:Int,code:String,height:Int,format:Format?=lastVideoFormat){
  if(closed||serial!=tuneSerial||recovering||!foreground)return
  val message=UhdNotice.deviceUnsupported(height)
  failureInfo=FailureInfo(code,message,format)
  noHopThisTune=true
  failWithReason(code,message,serial,true)
 }
 private var audioDecoderName=""
 internal val videoDecoderLabel get()=decoderName
 internal val audioDecoderLabel get()=audioDecoderName
 private var audioSoftwareDecoder=false
 /** 音频是否被强制转成 PCM（诊断面板「输出方式」用）；4K 期间按 A215 不强制。 */
 internal val audioPcmForced get()=pcmForced
 internal val audioUsesSoftwareDecoder get()=audioSoftwareDecoder
 private var warmHits=0
 private var warmReadyHits=0
 private var warmMisses=0
 /** 4K 最近一次重缓冲后的深预热冻结时刻：链路已经吃紧，先只做浅预热。 */
 private var deepWarmBlockedUntil=0L
 fun diagnostics():String{
  val ratio=stallRatioPct
  val stall=if(ratio<0)"-" else java.lang.String.format(java.util.Locale.ROOT,"%.1f",ratio)
  return "channel=${current.name}#${current.number} route=$routeIndex video=${videoWidth}x${videoHeight} uhd=$uhd settled=$uhdSettled warmSlots=$warmSlots prepared=${preloadPool.size()} deep=${preloadPool.deepCount()} shallow=${preloadPool.shallowCount()} deepWarm=$deepWarmLabel readyIds=${preloadPool.readyIds()} hits=$warmHits readyHits=$warmReadyHits misses=$warmMisses burst=${burstAnchor?.number}:${burstSteps} reuse=$retargetReuses burstGapMs=$lastBurstGapMs firstFrameMs=$firstFrameMs pullMs=${startupPullMillis} decodeMs=${startupDecodeMillis} decInitMs=${startupDecoderInitMillis} bufMs=${player.totalBufferedDuration.coerceAtLeast(0)} bufTargetMs=$bufferTargetMillis stallPct=$stall softwareAttempts=${softwareAttempts.size} decoder=$decoderName software=$softwareDecoder audioDecoder=$audioDecoderName audioSoftware=$audioSoftwareDecoder pcm=${decoderPreferences.forcePcm} audioRetries=${audioRecoveryAttempts.size} failures=${recentFailures.joinToString(" | ")} family=${LineFamily.stats()}"
 }
 internal fun currentFailureRecord(): RouteFailureRecord? = currentRoute?.let{RouteFailureJournal.get(routeKey(current,routeIndex))}
 internal fun recentFailureRecords(limit:Int=1): List<RouteFailureRecord> = RouteFailureJournal.recent(limit)
 fun trimMemory(){warmJob?.cancel();raceJob?.cancel();RouteRacer.cancelActiveProbes();clearWarm();RouteRaceCache.clear()}
 private fun clearWarm(){preloadPool.clear()}
 private var prepareJob:Job?=null;private var warmJob:Job?=null;private var raceJob:Job?=null;private var retryJob:Job?=null;private var loadingJob:Job?=null;private var timeoutJob:Job?=null;private var watchSerial=0
 // Merged zap burst: the destination the viewer asked for, plus the timer that
 // executes it once the presses stop.
 private var burstAnchor:Channel?=null;private var burstSteps=0;private var lastBurstPressAt=0L;private var lastBurstGapMs=-1L
 /** 连按滚动模式下待落的台；不为空时界面只滚台名/编号，不换流（A118）。 */
 var zapPreview by mutableStateOf<Channel?>(null);private set
 private var burstSettleJob:Job?=null;private var burstPresses=0
 // A press that only retargets an in-flight tune reuses the player that is still
 // preparing, instead of releasing it and paying a fresh ExoPlayer/decoder init
 // on every press of a 4-key burst.
 private var retargetInFlight=false;private var retargetReuses=0
 private var stableJob:Job?=null
 /** 4K「有声无画」哨兵：出画后读两次像素，全黑才判死。 */
 private var uhdBlankJob:Job?=null
 private var waitingForNetwork=false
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
 private fun resetAutoHopWindow(){autoChannelHops=0;softChannelHops=0;quietRecovery=false;resetHopChain()}
 /**
  * 一次自救链结束（观众自己落台、或某个台稳定出画 30 秒）。
  *
  * 三个集合必须一起清：避让族、按族计数、等待次数。只清前两个的话，下一次自救
  * 会因为「已经等过一次」而直接放弃；只清等待次数的话，某一家上游会被上一轮
  * 的避让永久拉黑，直到重启 App。
  */
 private fun resetHopChain(){
  hopAvoid.clear();hopByFamily.clear();hopWaits=0
  waitReason=null;countdownJob?.cancel();countdownJob=null
  hopPlanKey=null;hopPlanValue=null
 }
 private fun waitForNetwork(){
  if(waitingForNetwork)return
  waitingForNetwork=true
  tuneSerial++
  prepareJob?.cancel();timeoutJob?.cancel();loadingJob?.cancel();stableJob?.cancel();warmJob?.cancel()
  recoveryBudget.pause()
  loading=false;ready=false;rendered=false;surfaceHasFrame=false
  recordFailure("NETWORK_DISCONNECTED","网络已断开")
  error="网络已断开，等待恢复…"
  activePlayer?.stop()
  clearWarm();preloadPool.releaseBorrowed()
 }
 private var direction=1;private var closed=false;private var recovering=false
 // 同向连按扫台追踪：连续 ≥2 次同向、最后一次换台在 15 s 内就算正在扫台。
 // 扫台时预热只打主方向（见 PlaybackPreloader），把每分钟 12 次配额全用在下一台上。
 private var sweepDir=0;private var sweepStreak=0;private var sweepAt=0L
 /** 正在扫台就返回当前连按方向（±1），否则 null。 */
 private fun sweepDirection():Int?{
  val live=sweepStreak>=2&&android.os.SystemClock.elapsedRealtime()-sweepAt<SWEEP_WINDOW_MS
  return if(live)direction else null
 }
 /** 最近十次换台方向统计：第 3 层真播主方向按它选。 */
 private val zapDirections=ZapDirectionHistory()
 private var autoChannelHops=0;private var softChannelHops=0
 /** Last time the viewer asked for another channel themselves. */
 private var lastManualZapAt=0L
 private var foreground=true;private var resumeMain=false;private var resumePosition=0L;private var pendingPosition:Long?=null
 private val recovery get()=playbackRecovery.liveRoutes
 private val replayRecovery get()=playbackRecovery.replayRoutes
 private fun replayRoutes()=current.playbackRoutes.indices.filter{replay?.let{p->replayAddress(current.playbackRoutes[it],p,System.currentTimeMillis())!=null}==true}
 private val exhausted get()=playbackRecovery.exhausted
 private fun decoderKey(channel:Channel=current,index:Int=routeIndex)=channel.id+":"+routeKey(channel,index)+":"+(replay?.start?:0)
 private fun deviceAudioLanguage():String? = runCatching{
  val tag=java.util.Locale.getDefault().toLanguageTag()
  tag.takeIf{it.isNotBlank()&&!it.equals("und",true)}
 }.getOrNull()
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
   // 多音轨频道：跟随系统语言选轨（中文电视即普通话优先），避免默认落到
   // 英文/解说/无障碍轨。单音轨流不受影响。
   .setPreferredAudioLanguage(deviceAudioLanguage())
  selector.setParameters(parameters)
  // 声道自适应：电视不能直通 AC3/EAC3、但本机有解码器时，直接本地解成 PCM，
  // 不再等第一次音频初始化失败再靠恢复流程去救（那条路会黑一下，也未必触发）。
  // A215（对齐 A102「4K 期间禁用 AudioOutputPolicy.shouldForcePcm」）：超高清这条
  // 线路不再无条件先把环绕声解成 PCM。PCM 要重采样到设备支持的采样率，重采样会带进
  // 音频时钟漂移；4K 的视频时钟本来就紧，音画不同步最先出在这里。
  // 关掉是安全的，两条既存兜底都还在：平台解码器仍会按需解 AC3/EAC3（只是不再事先
  // 强制），真播放不出来时 tryAudioDecoder(output=true) 会自己 retryDecoder(forcePcm=true)。
  // 只认「是否超高清」，不认当前是否已经出画：出画前 videoPinSize 由线路历史预判，
  // 换线时也不会突然把 PCM 打开又关上。
  val uhdTune=videoPinSize!=null
  val forcePcm=decoderPreferences.forcePcm||(!uhdTune&&AudioOutputPolicy.shouldForcePcm(context))
  pcmForced=forcePcm
  val discouraged=historyRoute?.let{decoderHistory.discouraged(it)}?:emptySet()
  builtKey=PlayerBuildKey(decoderPreferences,videoPinSize,onEmulator,discouraged)
  val p=ExoPlayer.Builder(context,DecoderCompatibility.renderers(context,decoderPreferences.copy(forcePcm=forcePcm,discouragedVideoNames=discouraged),onEmulator=onEmulator){mime->historyRoute?.let{decoderHistory.preferred(it,mime)}}).setTrackSelector(selector)
   .setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(),true)
   .setHandleAudioBecomingNoisy(true).setPlaybackLooper(preloadPool.looper).setLoadControl(preloadPool.playbackLoadControl).build()
  p.setVideoFrameMetadataListener(object:androidx.media3.exoplayer.video.VideoFrameMetadataListener {
   override fun onVideoFrameAboutToBeRendered(presentationTimeUs:Long,releaseTimeNs:Long,format:Format,mediaFormat:android.media.MediaFormat?){
    if(p===activePlayer)sampleVideoFrameRate(presentationTimeUs)
   }
  })
  return p
 }
 private fun retryDecoder(preferences:DecoderPreferences){
  val autoplay=player.playWhenReady
  decoderPreferences=preferences;pendingPosition=if(replay!=null)player.currentPosition.coerceAtLeast(0)else null
  attempt(current,routeIndex,autoplay);if(!autoplay){timeoutJob?.cancel();recoveryBudget.pause()}
 }
 private fun trySoftwareVideo(format:Format):Boolean {
  val key=decoderKey()
  if(recoveryBudget.remaining(stallTimeoutMillis)<=0||manualDecoderMode!="auto"||softwareDecoder||decoderPreferences.videoSoftwareMime!=null||key in softwareAttempts)return false
  // 自动软解只服务 1080p 及以下。4K/8K 一律硬解，模拟器也不例外：模拟器没有
  // 硬解，所以它上面 4K 会直接落到「该设备不支持超高清」，需要时由观众在播放
  // 详情里手动切软解（那条路径不受这里约束）。
  val budget=softwareVideoBudget(format.sampleMimeType,format.width,format.height,format.frameRate,resources.memoryClass,Runtime.getRuntime().availableProcessors(),format.drmInitData!=null||format.cryptoType!=C.CRYPTO_TYPE_NONE)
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
   if(trySoftwareVideo(format))return true
   // 4K/8K 的自动软解被规则挡掉（渲染器返回空列表 → 解码器查询/初始化失败）。
   // 这时屏幕上是纯黑，如果只抛原始技术码，观众永远不知道是设备不行。
   val uhdHeight=currentUhdHeight(format)
   if(uhdHeight>0){
    failUhdUnsupported(tuneSerial,"UHD_DECODER_EXHAUSTED res=${format.width}x${format.height} mime=$mime",uhdHeight,format)
    return true
   }
   return false
  }
  if(!mime.startsWith("audio/"))return false
  val output=error.errorCode==PlaybackException.ERROR_CODE_AUDIO_TRACK_INIT_FAILED||error.errorCode==PlaybackException.ERROR_CODE_AUDIO_TRACK_WRITE_FAILED
  if(!decode&&!output)return false
  return tryAudioDecoder(format,output)
 }
 /** 当前选中的音轨设备放不出声时，改选同频道里第一条能播的音轨（通常是 AAC）。 */
 private fun preferPlayableAudioTrack(tracks:Tracks):Boolean{
  val groups=tracks.groups.filter{g->g.type==C.TRACK_TYPE_AUDIO&&g.length>0}
  val selected=groups.firstOrNull{it.isSelected}?:return false
  val selectedMime=selected.getTrackFormat(0).sampleMimeType
  if(!AudioOutputPolicy.surroundUnplayable(context,selectedMime))return false
  val alternative=groups.firstOrNull{g->!g.isSelected&&!AudioOutputPolicy.surroundUnplayable(context,g.getTrackFormat(0).sampleMimeType)}?:return false
  runCatching{
   player.trackSelectionParameters=player.trackSelectionParameters.buildUpon()
    .setOverrideForType(androidx.media3.common.TrackSelectionOverride(alternative.mediaTrackGroup,0))
    .build()
   android.util.Log.i(LogTags.AUDIO,"ch=${current.number} ${current.name} surround=$selectedMime -> ${alternative.getTrackFormat(0).sampleMimeType}")
  }
  return true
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

  /** 首帧只结算一次。三条独立信号（Player.Listener、AnalyticsListener、看门狗状态判定）
   *  都进来，任何一路送到就算已出画——实测过播放器已经在播、会话却收不到首帧回调，
   *  30 秒后被看门狗误判超时并自动跳台。 */
  /** 4K 起播后先静默 UHD_SETTLE_MS，再让预热接管：这 3 秒正是解码器与带宽最紧的时候。
   *  条件不满足（还在缓冲、已经换台、退到后台）就不置位，等下一次 READY 重新计时。 */
  private fun startUhdSettle(target:ExoPlayer,serial:Int){
   uhdSettled=false;uhdSettleJob?.cancel()
   uhdSettleJob=scope.launch{
    delay(UHD_SETTLE_MS)
    val ok=!(closed||serial!=tuneSerial||!uhd||!rendered||!foreground||!target.isPlaying)
    runCatching{android.util.Log.w(LogTags.UHD,"settle ch=${current.name} ok=$ok uhd=$uhd rendered=$rendered fg=$foreground playing=${target.isPlaying}")}
    if(!ok)return@launch
    uhdSettled=true
    if(warmSlotCount>0&&warmJob?.isActive!=true)warmJob=scope.launch{delay(150);warm()}
   }
  }
  /**
  * 出画之后的 4K「有声无画」哨兵。
  *
  * 只处理一种情况：首帧事件已经到、音频在正常推进，但读回来的像素连续两次
  * 全黑。解码器起不来、首帧超时这些由首帧看门狗负责，这里不重复判；软解不判，
  * 因为软解慢不是"没画面"。判死之后走 [failUhdUnsupported]，屏幕上留
  * [UhdNotice.DEVICE_UNSUPPORTED]，并且不再自动跳台。
  */
 private fun startUhdBlankGuard(serial:Int){
  uhdBlankJob?.cancel()
  if(!UhdBlankGuard.eligible(videoHeight,videoWidth,softwareDecoder)){
   runCatching{android.util.Log.i(LogTags.BLANK,"guard skip res=${videoWidth}x$videoHeight sw=$softwareDecoder")}
   return
  }
  runCatching{android.util.Log.i(LogTags.BLANK,"guard arm res=${videoWidth}x$videoHeight dec=$decoderName host=${videoPlaneProbeBlank!=null}")}
  uhdBlankJob=scope.launch{
   delay(UhdBlankGuard.FIRST_DELAY_MS)
   var blanks=0
   var probe=0
   val deadline=android.os.SystemClock.elapsedRealtime()+UhdBlankGuard.WINDOW_MS
   fun stop(why:String){runCatching{android.util.Log.i(LogTags.BLANK,"guard stop $why probes=$probe blanks=$blanks")}}
   fun elapsedOut()=android.os.SystemClock.elapsedRealtime()>deadline
   while(probe<UhdBlankGuard.MAX_PROBES){
    if(closed||serial!=tuneSerial||!rendered||!foreground){stop("context");return@launch}
    val playing=runCatching{
     UhdBlankGuard.playing(
      playWhenReady=player.playWhenReady,
      ready=player.playbackState==ExoPlayer.STATE_READY,
      buffering=player.isLoading,
     )
    }.getOrDefault(false)
    // 4K 高码率会周期性缓冲：撞上就等下一轮，不把「正在缓冲」当成结论。
    if(!playing){
     if(elapsedOut()){
      val pwr=runCatching{player.playWhenReady}.getOrDefault(false)
      val st=runCatching{player.playbackState}.getOrDefault(-1)
      val loading=runCatching{player.isLoading}.getOrDefault(false)
      stop("window pwr=$pwr st=$st loading=$loading")
      return@launch
     }
     delay(UhdBlankGuard.INTERVAL_MS)
     continue
    }
    probe++
    val blank=probeVideoBlank()
    runCatching{android.util.Log.i(LogTags.BLANK,"probe res=${videoWidth}x$videoHeight dec=$decoderName n=$probe blank=$blank buf=${player.totalBufferedDuration}")}
    // 读到画面就收手：正常 4K 只付这一次回读的代价。
    if(!blank){stop("visible");return@launch}
    blanks++
    if(blanks<UhdBlankGuard.MAX_PROBES)delay(UhdBlankGuard.INTERVAL_MS)
   }
   if(UhdBlankGuard.confirmed(blanks)&&serial==tuneSerial&&!closed){
    runCatching{android.util.Log.w(LogTags.BLANK,"ch=${current.number} ${current.name} uhd blank confirmed res=${videoWidth}x$videoHeight dec=$decoderName probes=$blanks")}
    failUhdUnsupported(serial,"UHD_BLANK_AUDIO res=${videoWidth}x$videoHeight",maxOf(videoHeight,2160),lastVideoFormat)
   }
  }
 }
 /** 单次回读；读不回来（没有宿主/超时）一律按「有画面」处理，绝不靠超时判死。 */
 private suspend fun probeVideoBlank():Boolean{
  val probe=videoPlaneProbeBlank?:return false
  val result=CompletableDeferred<Boolean>()
  runCatching{probe{done->if(!result.isCompleted)result.complete(done)}}
  return withTimeoutOrNull(UhdBlankGuard.PROBE_TIMEOUT_MS){result.await()}?:false
 }
 private fun markFirstFrame(target:ExoPlayer,serial:Int){if(closed||serial!=tuneSerial||rendered)return;current.playbackRoutes.getOrNull(routeIndex)?.let{LineFamily.notePlayed(it.url);ForbiddenGuard.forget(it.url)};manualPick=false;rendered=true;failureInfo=null;surfaceHasFrame=true;error="";uhdNote=null;autoHopNote=null;softNotice=null;recovering=false;quietRecovery=false;recordVideoAspect(target.videoSize.width,target.videoSize.height,target.videoSize.pixelWidthHeightRatio);if(target.videoSize.height>=2160||target.videoSize.width>=3840)uhdChannelIds.add(current.id);quietRecovery=false;currentRoute?.let(RouteHealth::markPlaybackSuccess);RouteFailureJournal.clear(routeKey(current,routeIndex));recentFailures.clear();recoveryBudget.pause();lastVideoFormat=target.videoFormat;target.videoFormat?.let{decoderHistory.success(routeKey(current,routeIndex),it.sampleMimeType.orEmpty(),decoderName)};lastGoodRoutes[current.id]=routeKey(current,routeIndex);lastGoodAt[current.id]=android.os.SystemClock.elapsedRealtime();preloadPool.releaseBorrowed();val frameNow=android.os.SystemClock.elapsedRealtime();firstFrameAt=frameNow;firstFrameMs=frameNow-tuneStarted;RouteTiming.record(routeKey(current,routeIndex),(firstByteAt-tuneStarted).coerceAtLeast(0),firstFrameMs,true)
   // 「READY 已到、首帧未到」这段以前还被 loading 覆盖着，现在直接让画面接上。
   // 打点记下到底让出了多少毫秒，防止我凭感觉说"提前了"。
   // ZapLoading hold=（「READY 早于出画多久」）已删：readyAt 在本函数之前一定是 0
   // （tuneStarted 时清零，READY 回调在 markFirstFrame 之后才赋值），条件永假、
   // 从未打印过。真实关系看下一行的 readyAfterFrame（恒为正，READY 晚于出画）。
   runCatching{android.util.Log.w(LogTags.STAT,"ch=${current.number} ${current.name} ff=$firstFrameMs pull=$startupPullMillis dec=$startupDecodeMillis hit=${if(tuneWarmHit)1 else 0} ready=${if(tuneWarmReady)1 else 0} res=${videoWidth}x${videoHeight} route=$routeIndex routeN=${current.playbackRoutes.size} pl=${if(manifestAt>tuneStarted)manifestAt-tuneStarted else -1} seg=${if(firstSegmentAt>tuneStarted)firstSegmentAt-tuneStarted else -1} hdr=${displayHdrLabel(context)} srcColor=${colorInfoLogLabel(target.videoFormat?.colorInfo)} uiDisp=${currentDisplayModeLabel(context)} pcm=${if(pcmForced)1 else 0} devpcm=${if(AudioOutputPolicy.shouldForcePcm(context))1 else 0} uhd=${if(videoPinSize!=null)1 else 0} reuse=${if(tuneReused)1 else 0}")};startUhdBlankGuard(serial);timeoutJob?.cancel();loadingJob?.cancel();loading=false;stableJob?.cancel();stableJob=scope.launch{delay(30000);if(!closed&&serial==tuneSerial&&target.isPlaying){exhausted.clear();recoveryBudget.reset();videoFailedRoutes.clear();resetAutoHopWindow();recovery.reset(routeIndex);replayRecovery.reset(replayRoutes().indexOf(routeIndex))}};warmJob?.cancel()
   if(uhd){
    // 4K 稳定前一格预热都不发：只清池 + 起稳定计时，3 秒后由 startUhdSettle 拉起。
    // 稳定后仍只做清单层（warm() 传 shallowOnly=uhd），不做真播探针。
    clearWarm()
    startUhdSettle(target,serial)
   }else{
    uhdSettleJob?.cancel();uhdSettled=false
    warmJob=scope.launch{delay(150);warm()}
   }
  }
 private fun listen(target:ExoPlayer,serial:Int)=object:Player.Listener {
  private fun valid()=target===player&&!closed&&serial==tuneSerial
  override fun onPlaybackStateChanged(state:Int){if(!valid())return;ready=state==Player.STATE_READY
   if(ready&&readyAt==0L){readyAt=android.os.SystemClock.elapsedRealtime()
    // 首帧先到、READY 后到：这段差值就是「画面已经在了、状态机还没称就绪」的滞后。
    // UI 不再靠它决定要不要转圈，这里只留作诊断。
    if(rendered&&firstFrameAt>0L)runCatching{android.util.Log.i(LogTags.LOADING,"readyAfterFrame=${readyAt-firstFrameAt}ms ch=${current.number} ${current.name}")}}
   if(ready){if(rendered){timeoutJob?.cancel();recoveryBudget.pause()};loadingJob?.cancel();loading=false;if(!recovering&&target.playWhenReady)error=""}
   if(state==Player.STATE_BUFFERING){if(rendered&&target.playWhenReady){lastRebufferAt=android.os.SystemClock.elapsedRealtime();maybeDowngradeBitrate()};stableJob?.cancel();if(uhd){uhdSettled=false;uhdSettleJob?.cancel();warmJob?.cancel();clearWarm();if(rendered)deepWarmBlockedUntil=PreloadDeepPolicy.backoffUntil(android.os.SystemClock.elapsedRealtime())};if(warmJob?.isActive==true){warmJob?.cancel();clearWarm()};if(foreground&&target.playWhenReady)watch(serial)}
   if(ready&&rendered){sameRouteRetries=0;stableJob?.cancel();stableJob=scope.launch{delay(30000);if(!closed&&serial==tuneSerial&&target.isPlaying){frameLossRetries=0;uhdStallRestarts=0;uhdStallGuardAt=0L;uhdCollapseDowngraded=false;exhausted.clear();recoveryBudget.reset();videoFailedRoutes.clear();resetAutoHopWindow();recovery.reset(routeIndex);replayRecovery.reset(replayRoutes().indexOf(routeIndex))}};if(uhd&&!uhdSettled&&uhdSettleJob?.isActive!=true)startUhdSettle(target,serial);if(foreground&&replay==null&&warmJob?.isActive!=true)warmJob=scope.launch{delay(150);warm()}}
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
  override fun onRenderedFirstFrame(){if(!valid())return;markFirstFrame(target,serial)}
  override fun onVideoSizeChanged(videoSize:VideoSize){
  if(!valid())return
  recordVideoAspect(videoSize.width,videoSize.height,videoSize.pixelWidthHeightRatio)
  // 8K（7680×4320）以前在这里直接判死：只要报出这个尺寸就立刻说"放不出来"。
  // 尺寸不是结论，解不出来才叫放不出来——现在只记一笔，让它照常去解，
  // 真出不来由首帧看门狗判超时，那时才带着 8K 的说法给提示。
  if(videoSize.height>=4000)runCatching{android.util.Log.i(LogTags.EIGHT_K,"res=${videoSize.width}x${videoSize.height} allow decode attempt")}
 }
  override fun onPlayWhenReadyChanged(playWhenReady:Boolean,reason:Int){if(!valid())return
   if(!playWhenReady){timeoutJob?.cancel();recoveryBudget.pause()}
   else if(foreground&&(!ready||!rendered)){recoveryBudget.enter(current.id);watch(serial)}
  }
  override fun onTracksChanged(tracks:Tracks){if(valid()){
   if(foreground&&!recovering&&!offline()){
    val video=unsupportedTrackFormat(tracks,C.TRACK_TYPE_VIDEO)
    if(video!=null){
     videoFailedRoutes+=routeIndex
     val allFailed=(if(replay!=null)replayRoutes()else current.playbackRoutes.indices.toList()).all{it in videoFailedRoutes}
     if(!(allFailed&&trySoftwareVideo(video))){
      val uhdHeight=currentUhdHeight(video)
      if(uhdHeight>0)failUhdUnsupported(serial,"UNSUPPORTED_VIDEO "+video.sampleMimeType,uhdHeight,video)
      else failWithReason("UNSUPPORTED_VIDEO "+video.sampleMimeType,"当前设备没有可用的视频解码器",serial,true)
     }
     return
    }
    unsupportedAudioFormat(tracks)?.let{format->
     // 声道/音轨自适应：这条轨既不能直通、本机也解不了时，先换到同频道里
     // 一条真能出声的音轨（常见是 AAC 主音轨），而不是直接判「无可用音轨解码器」。
     if(!preferPlayableAudioTrack(tracks)&&!tryAudioDecoder(format,false)){failWithReason("UNSUPPORTED_AUDIO "+format.sampleMimeType,"当前设备没有可用的音频解码器",serial,true)}
    }
   }
   if(foreground&&!recovering&&!rendered)watch(serial)
  }}
  override fun onPlayerError(e:PlaybackException){if(valid()){
   val http=generateSequence<Throwable>(e){it.cause}.take(8).filterIsInstance<androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException>().firstOrNull()?.responseCode
   val routeUrl=current.playbackRoutes.getOrNull(routeIndex)?.url
   // 先落 suspect 标记，再判 knownTextError：顺序反了的话第一次报错永远读不到
   // 刚写的那条，观众看到的是通用文案，第二次重试才变成「线路返回内容异常」。
   val malformed=e.errorCode==PlaybackException.ERROR_CODE_PARSING_MANIFEST_MALFORMED||e.errorCode==PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED
   // 网关回的中文正文（「…链接请求失败，30 秒内暂停向官方请求」）不是「格式坏」，
   // 是这个台此刻上游没源。把这种正文记成「可疑 10 分钟」，等于把上游说的「等 30 秒」
   // 升级成「这条线死了」——同族另一档还活着的线路（4K 版）随后就再也排不上，
   // 整台被判死、自动跳到别的簇。这类只认冷却，不记可疑、不判死。
   val upstreamSaidWait=routeUrl?.let{FamilyCooldown.lineCooling(it)}==true
   if(malformed&&!upstreamSaidWait){routeUrl?.let{route->com.nexttv.net.StreamFormatGuard.mark(route,PLAYER_BODY_SUSPECT_MS);runCatching{android.util.Log.i(LogTags.RESOLVE,"ch=${current.number} ${current.name} route=${routeIndex+1} marked suspect(${PLAYER_BODY_SUSPECT_MS}ms): body was not a playlist")}}}
   val knownTextError=malformed&&(upstreamSaidWait||(routeUrl!=null&&com.nexttv.net.StreamFormatGuard.isSuspect(routeUrl)))
   val message=if(knownTextError)"线路返回内容异常，正在切换" else playbackFailureMessage(e,e.errorCode)
   // 网关忙 → 立刻给预热/竞速踩刹车，否则重试和预热会一起把它继续打满。
   if(GatewayCooldown.isGatewayBusyCode(http)){
    GatewayCooldown.mute()
    runCatching{android.util.Log.i(LogTags.COOL,"ch=${current.number} ${current.name} http=$http mute=${GatewayCooldown.DEFAULT_MUTE_MS}ms")}
    // 方案第五节：看到 429/503 全局冻结，包括预热——在途的预热请求当场掐掉，不等它超时。
    yieldWarm("gateway-busy")
   }
   recordFailure(e.errorCodeName+(http?.let{" HTTP $it"}?:""),message)
   val format=(e as? ExoPlaybackException)?.rendererFormat?:lastVideoFormat
   val decodeError=e.errorCode in setOf(PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,PlaybackException.ERROR_CODE_DECODER_QUERY_FAILED,PlaybackException.ERROR_CODE_DECODING_FAILED,PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES,PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED)
   val videoDecode=decodeError&&format?.sampleMimeType?.startsWith("video/")==true
   val uhdHeight=if(videoDecode&&!rendered)currentUhdHeight(format) else 0
   failureInfo=FailureInfo(e.errorCodeName,message,format)
   val definitive=isDefinitiveRouteFailure(e)
   val unreachable=!rendered&&isUnreachableRoute(e)
   if(!tryDecoderRecovery(e)){
    if(uhdHeight>0)failUhdUnsupported(serial,"UHD_DECODE_FAIL ${e.errorCodeName}",uhdHeight,format)
    else failed(message,serial,definitive,unreachable)
   }
  }}
 }
 init{
  network.register(networkCallback)
  active=this
  app.channels.onChannelsChanged={scope.launch{updateChannelRoutes()}}
  // 多线路事前竞速会把首次 attempt 推迟到 0.7 秒之后，而播放页在组合阶段就会读取
  // player；先按初始线路把播放器建好，保证 activePlayer 从会话创建起就非空。
  val initialIndex=preferredRoute(initial)
  routeIndex=initialIndex
  decoderContext=decoderKey(initial,initialIndex)
  decoderPreferences=modePreferences()
  pinHint=UhdPinHint.resolve(initial.name,initial.playbackRoutes.getOrNull(initialIndex)?.channelName,initial.playbackRoutes.getOrNull(initialIndex)?.resolution)
  activePlayer=makePlayer()
  pristinePlayer=activePlayer
  pristineContext=decoderContext
  pristinePrefs=decoderPreferences
  pristinePin=videoPinSize
  tune(initial)
  rateJob=scope.launch{while(isActive){delay(1000);bytesPerSecond=synchronized(this@PlaybackSession){val now=android.os.SystemClock.elapsedRealtime();val b=byteCount;byteCount=0;val rate=transferWindow.add(b,now-rateSampleAt);rateSampleAt=now;rate}}}
 }
 private fun updateChannelRoutes(){
  if(closed)return
  val route=current.playbackRoutes.getOrNull(routeIndex)
  val channels=app.channels.channels
  fun routeIndexIn(channel:Channel)=channel.playbackRoutes.indexOfFirst { it.url==route?.url && it.sourceId==route?.sourceId }
  // 同一条线在源刷新后常常只换了 URL 和序号：CCTV 系清单地址里的 token 是每次
  // 重签的（1–2 分钟过期），线路表也会因某条线被标记而整体前移。用 originalId
  // 把「还是那条线」认回来——只要线没变，就没有理由把正在播的画面推倒重来。
  fun sameLineIndexIn(channel:Channel)=channel.playbackRoutes.indexOfFirst {
   route!=null&&it.originalId==route.originalId&&it.sourceId==route.sourceId }
  val sameChannel=channels.firstOrNull{it.id==current.id}
  val withCurrentRoute=sameChannel?.takeIf{routeIndexIn(it)>=0||sameLineIndexIn(it)>=0}
   ?:channels.firstOrNull{channel->channel.playbackRoutes.any{it.originalId==route?.originalId}&&
    (routeIndexIn(channel)>=0||sameLineIndexIn(channel)>=0)}
  val previousIds=current.playbackRoutes.mapTo(hashSetOf()){it.originalId}
  val updated=sameChannel ?: channels.firstOrNull { channel ->
   channel.id in previousIds || channel.playbackRoutes.any { it.originalId in previousIds }
  }
  if(withCurrentRoute!=null){
   val exact=routeIndexIn(withCurrentRoute)
   val index=if(exact>=0)exact else sameLineIndexIn(withCurrentRoute)
   val routesChanged=current.playbackRoutes!=withCurrentRoute.playbackRoutes
   // 只换了 URL/序号、线还是那条线：这不是「当前线路没了」，是源刷新重签了 token。
   val tokenOnly=exact<0&&index>=0
   val activeRouteChanged=current.id!=withCurrentRoute.id||index!=routeIndex||
    withCurrentRoute.playbackRoutes[index]!=route
   current=withCurrentRoute;routeIndex=index
   if(routesChanged){
    warmJob?.cancel();clearWarm()
    // 能走到这里就说明正在播的那条线（URL 相同，或 originalId 相同只换了 token）
    // 在新表里还在。既然线还在，出画期间就没有理由重启播放器：重启就是一次可见的
    // 黑屏重载——实测 CCTV16 播了 2.5 秒后撞上源刷新，解码器被整个重建、dropped=9、
    // 信息栏重来一遍。只把新 URL 记进 current/routeIndex，下次重连自然用上新 token。
    val liveHold=rendered&&foreground&&!recovering&&!loading&&player.playWhenReady
    if(liveHold)runCatching{android.util.Log.w(LogTags.RESOLVE,"keep ch=${current.name} route=${index+1}/${current.playbackRoutes.size} tokenOnly=$tokenOnly moved=${activeRouteChanged}")}
    if(!liveHold&&(activeRouteChanged||(recovering&&retryJob?.isActive==true))){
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
   else{retryJob?.cancel();prepareJob?.cancel();timeoutJob?.cancel();player.stop();error="暂无已启用频道"}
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
   var byteSampleTaken=false
   var tick=0
   while(isActive&&!closed&&serial==tuneSerial&&foreground){
    val target=activePlayer?:return@launch
    if((ready&&rendered)||!target.playWhenReady)return@launch
    if(ready&&runCatching{target.currentTracks.groups.none{it.type==C.TRACK_TYPE_VIDEO}}.getOrDefault(false))return@launch
    delay(500)
    if(!isActive||closed||serial!=tuneSerial||!foreground)return@launch
    val now=android.os.SystemClock.elapsedRealtime()
    val bytes=synchronized(this@PlaybackSession){byteCount}
    // 只认「像样的一坨数据」：一次正常的 HLS 分片是几十 KB 起步，而坏线路
    // 反复重试时每轮只回 18 字节的「地址格式错误」，把这点字节也算成「上游还
    // 有数据」，看门狗就永远等不到超时——这正是两条线都判死后 30 秒纯黑、
    // 一条 ZapFail 都不打的直接原因。低于 2 KB 的增量不计入「有数据」。
    if(bytes-lastBytes>=2048){
     lastBytes=bytes;lastDataAt=now
     // 首包耗时是自适应窗口的样本：网关今天慢，第一轮就自动放宽。
     if(!byteSampleTaken){byteSampleTaken=true;StartupRound.recordFirstByte(now-routeAttemptAt)}
    }
    if(runCatching{target.bufferedPosition>0}.getOrDefault(false))lastDataAt=now
    tick++
    if(!rendered&&tick%2==0)runCatching{android.util.Log.w(LogTags.DIAG,"ch=${current.number} st=${target.playbackState} pwr=${target.playWhenReady} ready=$ready rendered=$rendered vs=${videoWidth}x$videoHeight dec=$decoderName sw=$softwareDecoder buf=${target.bufferedPosition} pos=${target.currentPosition} bytes=$bytes")}
    // 状态兜底：直接问播放器要画面尺寸，而不是等回调。实测过播放器已经在播、
    // 界面也能看到画面，会话却始终 rendered=false，于是 30 秒后被误判超时、
    // 自动跳台。READY + 已知视频尺寸 + 正在播 就当作已出画；真假由探黑检测把关。
    if(!rendered&&ready&&target.playWhenReady){
     val vsNow=runCatching{target.videoSize}.getOrNull()
     if(vsNow!=null&&vsNow.width>0&&vsNow.height>0){
      recordVideoAspect(vsNow.width,vsNow.height,vsNow.pixelWidthHeightRatio)
      runCatching{android.util.Log.w(LogTags.DIAG,"ch=${current.number} ${current.name} settle by state vs=${vsNow.width}x${vsNow.height} dec=$decoderName st=${target.playbackState} pos=${target.currentPosition}")}
      markFirstFrame(target,serial)
      return@launch
     }
    }
    // 分轮快速失败（方案 规则 2）+ 4K/8K 的等待提示。
    // 只在「这一条线路一个像样的字节都还没回来」时按轮次提前换线：已经读到大块
    // 数据说明上游就在正常输出，慢是解码/缓冲的事，换线只会更黑。
    val routeNow=current.playbackRoutes.getOrNull(routeIndex)
    val routePixels=routeNow?.routePixels?:0L
    val uhdRoute=routePixels>=3840L*2160L||current.id in uhdChannelIds
    // 8K 台的线路清单里常声明成 4K（7680 只在解码后才知道），台名里写着 8K
    // 的就按 8K 说话，免得观众在黑屏上看到「4K 线路较慢」。
    val uhdLabel=UhdNotice.uhdHeight(routePixels,current.name,lastVideoFormat?.width?.takeIf{it>0}?:0,lastVideoFormat?.height?.takeIf{it>0}?:0,videoWidth,videoHeight,uhd)
    if(!rendered&&lastDataAt==started){
     val waited=now-routeAttemptAt
     // 超高清先不说话，等到 8 s 还没画面再给一句「正在等」，避免正常起播时闪字。
     if(uhdLabel>0&&waited>=UhdNotice.WAIT_NOTICE_MS&&error.isBlank()&&softNotice==null){
      error=UhdNotice.waiting(uhdLabel)
      runCatching{android.util.Log.i(LogTags.ROUND,"ch=${current.number} ${current.name} uhd wait hint res=$routePixels waited=${waited}ms")}
     }
     // 4K 只给一轮（2.5 s）就够换线了：它本来就要 0.5 s 级起播，轮次压太紧会
     // 把能播的 4K 当成坏线路；普通台三轮递进。
     val switchable=current.playbackRoutes.size>=2
     val maxRounds=when{!switchable->0;uhdRoute->1;else->StartupRound.MAX_ROUNDS}
     val window=if(uhdRoute)StartupRound.windowFor(StartupRound.MAX_ROUNDS-1)else StartupRound.windowFor(roundIndex)
     if(roundIndex<maxRounds&&waited>window){
      roundIndex++
      val msg=if(uhdLabel>0)UhdNotice.routeSlow(uhdLabel)else"线路暂无响应，正在切换"
      runCatching{android.util.Log.w(LogTags.ROUND,"ch=${current.number} ${current.name} round=$roundIndex waited=${waited}ms window=${window}ms contacts=$tuneContacts route=${routeIndex+1}/${current.playbackRoutes.size}")}
      failWithReason("ROUTE_ROUND_$roundIndex",msg,serial)
      return@launch
     }
    }
    val failure=FirstFrameWatchdogPolicy.failure(now-started,now-lastDataAt,firstFrameBudgetMs)
    if(failure!=null){
     // 上游真的没数据（FIRST_FRAME_NO_DATA）是线路问题，不是设备解不出来；
     // 只有数据已经到了、但硬解/允许的软解都出不了画面，才落到超高清不支持。
     val dataArrived=failure.code!="FIRST_FRAME_NO_DATA"
     val uhdUnsupported=dataArrived&&uhdLabel>0&&(current.playbackRoutes.size<=1||tuneContacts>=2)
     if(uhdUnsupported){
      val height=if(uhdLabel>=4000)4000 else 2160
      val code=if(height>=4000)"UHD_8K res=${videoWidth}x$videoHeight" else "UHD_UNSUPPORTED res=$routePixels"
      runCatching{android.util.Log.w(LogTags.ROUND,"ch=${current.number} ${current.name} uhd decode exhausted res=${videoWidth}x$videoHeight routePx=$routePixels waited=${now-started}ms code=${failure.code} dec=$decoderName sw=$softwareDecoder")}
      failUhdUnsupported(serial,code,height,lastVideoFormat)
     }else failWithReason(failure.code,failure.message,serial)
     return@launch
    }
   }
  }
 }
 fun applyPreloadSetting(){warmJob?.cancel();clearWarm();warmJob=scope.launch{warm()}}
 fun playReplay(channel:Channel,program:Program):Boolean{recoveryBudget.reset();videoFailedRoutes.clear();resetAutoHopWindow();val i=preferredReplayRoute(channel,program,System.currentTimeMillis());if(i<0)return false;resumePosition=0;pendingPosition=null;replay=program;current=channel;replayRecovery.reset(replayRoutes().indexOf(i));exhausted.clear();recovery.reset(i);attempt(channel,i);return true}
 fun returnLive(){replay=null;tune(current)}
 fun tune(channel:Channel){
  cancelZapBurst();retargetInFlight=false;direction=1
  // 从首页卡片、侧栏、节目单进来的都是「明确要看这个台」，和上下键连按不是
  // 一回事：它全坏时应当自动跳到下一个能播的台，而不是停在黑屏上。
  intentionalPick=true
  lastManualZapAt=android.os.SystemClock.elapsedRealtime();tuneChannel(channel)
 }
 private fun tuneChannel(channel:Channel){if(closed)return;PreviewGate.onTune()
  // 观众真的落台了：跳台链从这一台重新起算。
  hopChain=false
  // 明确选择（首页卡片/侧栏/节目单/数字键）打断扫台；上下键连按累加同向次数。
  if(intentionalPick){sweepDir=0;sweepStreak=0}
  else if(direction==sweepDir)sweepStreak++ else{sweepDir=direction;sweepStreak=1}
  sweepAt=android.os.SystemClock.elapsedRealtime()
  tuneContacts=0;fallbackUsed=false;roundIndex=0;firstByteAt=0L;manualPick=false;sameRouteRetries=0;frameLossRetries=0;uhdStallRestarts=0;uhdStallGuardAt=0L;uhdCollapseDowngraded=false;dropSeenFrames=-1;dropSeenAtMs=0L;lastResortUsed=false;ForbiddenGuard.reset();triedRoutes.clear();sameRouteJob?.cancel();uhdBlankJob?.cancel();softNotice=null;uhdNote=null;autoHopNote=null;recoveryBudget.reset();videoFailedRoutes.clear();resetAutoHopWindow();error="";recovering=false;quietRecovery=false;if(channel.id!=current.id){manualDecoderMode="auto";manualDecoderMime=null;lastVideoFormat=null;deepWarmBlockedUntil=0L;uhdPin=null};recentFailures.clear();if(channel.id!=current.id){softwareAttempts.clear();audioRecoveryAttempts.clear()};replay=null;pendingPosition=null;resumePosition=0;exhausted.clear()
  yieldWarm("tune")
  // 记录最近十次换台方向（只统计上下键翻台），第 3 层真播主方向按它统计。
  if(!intentionalPick)zapDirections.record(direction)
  raceJob?.cancel()
  RouteRacer.cancelActiveProbes()
  // 先作废旧会话的回调，再决定事前竞速还是直接起播。
  val serial=++tuneSerial
  val now=android.os.SystemClock.elapsedRealtime()
  // 能播优先：缓存不再按画质档过滤。竞速挑出来的可能是低档线路，若这里仍要求
  // 「落在最高档内」，下次换台就会推翻自己的结论、把同一个台反复重竞速。
  val cached=RouteRaceCache.best(channel.id,now)
  // B（2026-12-18）：本会话里这个频道已经真出过画，且记录还在 30 分钟内 —— 直接起播。
  // 竞速要并发碰 2 条线路，等于用 2 次网关接触换一个「我们其实已经知道」的答案。
  // 记录过期、线路被判死、画质档变了，都照旧走竞速，不做无条件跳过。
  val healthyIndex=lastGoodAt[channel.id]?.takeIf{now-it<=PerfTuning.long("healthy_window_ms",HEALTHY_WINDOW_MS,0,24*60*60_000L)}
   ?.let{channel.playbackRoutes.indices.firstOrNull{i->routeKey(channel,i)==lastGoodRoutes[channel.id]&&RouteHealth.isAvailable(channel.playbackRoutes[i])}}
  val candidates=preRaceCandidates(channel)
  // 三层分工：第 1 层事前竞速 + 第 2 层轻度预热 + 第 3 层深度预热。
  // 4K 只接入到第 2 层（1+2 层，不做第 3 层真播）；非 4K 三层全接入。
  // 跳台来的这一跳不做事前竞速：救场的时机，多打两条探测不如尽快落到画面上；
  // 目标台在 planHop 里已经按「近期播过 + 活线路数」排过序，首选就够用。
  // 这件事在结构上已经成立——跳台链（hopChain=true 之后）走的是 attempt() 直达，
  // 根本不进这个函数；这里不再补一次 `!hopChain` 判断，免得留下一条永远不会命中的
  // 分支（实测日志里只会看到 `ZapRoute pick ... src=order`，没有 prerace 那几行）。
  val raceEligible=replay==null&&candidates.size>=2&&cached==null&&healthyIndex==null&&
   PreheatPolicy.raceAllowed(isUhdChannel(channel))&&
   !RouteRaceCache.isMuted(channel.id,now)&&!GatewayCooldown.cooling()
  // 竞速探测与预热共用全局每分钟 12 次接触额度；余额不够就退回直接起播。
  val canRace=raceEligible&&GatewayContactBudget.tryReserve(candidates.size,now)
  if(!canRace){
   // 诊断：一句话说清这次为什么没竞速。拒绝原因有五种且表现完全一样，
   // 不打这行就只能靠猜——排查「这个台怎么没走竞速」时先看 reason=。
   val why=when{
    replay!=null->"replay"
    candidates.size<2->"single"
    cached!=null->"cached"
    healthyIndex!=null->"healthy"
    !PreheatPolicy.raceAllowed(isUhdChannel(channel))->"policy"
    RouteRaceCache.isMuted(channel.id,now)->"muted"
    GatewayCooldown.cooling()->"cooling"
    else->"budget"
   }
   // 单线路台没竞速可言，不刷日志；只记「本来该竞速却没竞速」的台。
   if(channel.playbackRoutes.size>=2)runCatching{android.util.Log.w(LogTags.RACE,
    "skip ch=${channel.number} ${channel.name} reason=$why cand=${candidates.size} routes=${channel.playbackRoutes.size} used=${GatewayContactBudget.countLastMinute(now)}/${PreheatBudget.PER_MINUTE_CAP}")}
   val index=cached?:healthyIndex?:preferredRoute(channel)
   recovery.reset(index);attempt(channel,index)
   return
  }
  // 事前竞速：换台先开 0.7 秒短窗口筛出「真清单」，再起播赢家。
  // 竞速期间先把上一路停住，避免旧台声音继续播。
  runCatching{activePlayer?.pause()}
  val concurrency=candidates.size.coerceAtMost(2)
  val raceWindow=PerfTuning.long("race_window_ms",RouteRacer.WINDOW_MS,0,5_000)
  runCatching{android.util.Log.w(LogTags.RACE,"prerace ch=${channel.number} ${channel.name} routes=${channel.playbackRoutes.size} cand=$candidates window=$raceWindow used=${GatewayContactBudget.countLastMinute(now)}/${PreheatBudget.PER_MINUTE_CAP}")}
  raceJob=scope.launch{
   val outcome=RouteRacer.race(app,channel.playbackRoutes,candidates,concurrency,raceWindow)
   if(closed||serial!=tuneSerial||!foreground||replay!=null)return@launch
   // 一次竞速算一次「挑线路」的接触，而不是按探了几条算几次。
   // 按 raced 记的旧写法让双线路台在起播前就吃掉 2/3 预算（日志：CCTV5 prerace
   // raced=2 → 第一次起播 contacts=3 已到顶），于是一轮「暂无响应」就直接落到
   // 「源站繁忙」兜底、同一地址重试、然后跳台，而第二条线路一次都没播过。
   tuneContacts+=if(outcome.raced>0)1 else 0
   if(outcome.throttled)RouteRaceCache.mute(channel.id)
   val winner=outcome.winner
   if(winner!=null){
    RouteRaceCache.put(channel.id,winner)
    runCatching{android.util.Log.w(LogTags.RACE,"prerace win ch=${channel.number} ${channel.name} win=$winner raced=${outcome.raced} ms=${outcome.timings.joinToString(","){"${it.first}:${it.second}"}}")}
    recovery.reset(winner);attempt(channel,winner)
    return@launch
   }
   val allHard=candidates.isNotEmpty()&&candidates.all{idx->outcome.probes[idx]?.definitive==true}
   runCatching{android.util.Log.w(LogTags.RACE,"prerace none ch=${channel.number} ${channel.name} raced=${outcome.raced} allHard=$allHard throttled=${outcome.throttled} ms=${outcome.timings.joinToString(","){"${it.first}:${it.second}"}}")}
   val remaining=firstNonDeadRoute(channel)
   if(allHard&&remaining==null){
    recovering=false
    failWithReason("ROUTE_ALL_SUSPECT",MSG_ROUTE_SWITCHING,tuneSerial,false)
    return@launch
   }
   val index=remaining?:preferredRoute(channel)
   recovery.reset(index);attempt(channel,index)
  }
 }
 /** 是否 4K/8K 频道：线路声明、分辨率或台名任一指向超高清即算。 */
 private fun isUhdChannel(channel:Channel):Boolean=
  channel.playbackRoutes.any{it.routePixels>=3_840L*2_160L}||
   channel.resolution.contains("2160")||channel.resolution.contains("4320")||
   channel.name.contains("4K",true)||channel.name.contains("8K",true)||
   channel.name.contains("UHD",true)
 /** 事前竞速候选：多线路就参与，不看画质档。排序规则与单测见 [raceCandidates]。 */
 private fun preRaceCandidates(channel:Channel):List<Int> =
  raceCandidates(channel.playbackRoutes,preferredRoute(channel))
   // 线族正在冷却的不要进竞速：网关已经说过这一家还要等，再并发打一次只是
   // 白占一格接触预算，还会把「赢家」判给一条注定失败的线。
   .filterNot{FamilyCooldown.routeCooling(channel.playbackRoutes[it].url)}
 /** 避开已被判死/被标坏的线路，按画质优先挑第一条还能试的。 */
 private fun firstNonDeadRoute(channel:Channel):Int? {
  val routes=channel.playbackRoutes
  val tier=topTier(channel)
  val rest=routes.indices.filterNot{tier.contains(it)}.sortedByDescending{routes[it].routePixels}
  return (tier+rest).distinct().firstOrNull{i->
   RouteHealth.isAvailable(routes[i])&&!com.nexttv.net.StreamFormatGuard.isSuspect(routes[i].url)
  }
 }
 private fun preferredRoute(channel:Channel):Int {
  val all=channel.playbackRoutes.indices.toList()
  if(all.isEmpty())return 0
  // 线族正在冷却的线路不选：选它只会撞一次再换，白烧一格接触预算。全都冷却时
  // 退回原样，交给 failed() 的「等冷却」分支处理，而不是在这里假装没有线路。
  val fresh=all.filterNot{FamilyCooldown.routeCooling(channel.playbackRoutes[it].url)}
  val available=if(fresh.isEmpty())all else fresh
  // 多线路里常混着 2160p/1080p/720p：先把范围收在最高清晰度那一档，
  // 再在档内用预热/历史/竞速结果挑最快的，不能用画质换速度。
  val tier=preferredTier(channel)
  val fromPool=preloadPool.routeIndex(channel.id)?.takeIf{it in tier}
  // 能播优先：竞速赢家 / 上次真出画 / 解码器验证过，这三种都是实测证据，
  // 不再要求落在最高档内。画质档只是推断，实测出过画的线路比它可信。
  val fromRace=RouteRaceCache.best(channel.id)?.takeIf{it in available}
  val fromGood=available.firstOrNull{routeKey(channel,it)==lastGoodRoutes[channel.id]}
  val fromDec=available.firstOrNull{decoderHistory.hasSuccess(routeKey(channel,it))}
  val (picked,src)=when{
   fromPool!=null->fromPool to "pool"
   fromRace!=null->fromRace to "race"
   fromGood!=null->fromGood to "good"
   fromDec!=null->fromDec to "dec"
   else->tier.first() to "order"
  }
  // 多线路频道才打，单线路没有"选"可言。这一行回答"这条线是谁定的"，
  // 排查起播慢时先看它，能立刻区分是预热/竞速/历史/表序哪一环出了结论。
  // 注意：历史首帧加权（TTFF）验证过一版、无收益已撤，别再重走，理由见 HANDOFF 文档。
  if(tier.size>=2)runCatching{android.util.Log.w(LogTags.ROUTE,
   "pick ch=${channel.number} ${channel.name} route=$picked src=$src tier=$tier")}
  return picked
 }
 /**
  * 最高档。可疑线路只影响「档内先试哪条」，**不再整档降级**：
  * 网关那批 relay 1080p 线路会 HTTP 200 + JSON 正文返回错误说明，旧逻辑据此
  * 把整档跳过、改从次一档起播，等于凭一次可疑就把 4K 降到 1080p。现在档内
  * 干净的优先，全可疑也照样从最高档起播，真失败再由 failed() 换线降档。
  */
 private fun preferredTier(channel:Channel):List<Int> {
  val routes=channel.playbackRoutes
  val top=topTier(channel)
  val clean=top.filter{!com.nexttv.net.StreamFormatGuard.isSuspect(routes[it].url)}
  if(clean.isNotEmpty())return clean
  if(top.size<routes.size)android.util.Log.w(LogTags.RACE,"ch=${channel.number} ${channel.name} top tier all suspect -> attempt top anyway (${top.size})")
  return top
 }
 /** 比最高档低一级的那一档；没有声明分辨率时返回 null。 */
 private fun nextTier(routes:List<com.nexttv.core.data.ChannelRoute>):List<Int>? {
  val pixels=routes.map{it.routePixels}
  val best=pixels.maxOrNull()?:0L
  if(best<=0L)return null
  val target=pixels.filter{it>0L&&it<best}.maxOrNull()?:return null
  return routes.indices.filter{pixels[it]==target}
 }
 /** 该频道声明分辨率最高的那一档线路；没有任何分辨率声明时返回全部。 */
 private fun topTier(channel:Channel):List<Int> {
  val routes=channel.playbackRoutes
  val pixels=routes.map{it.routePixels}
  val best=pixels.maxOrNull()?:0L
  if(best<=0L)return routes.indices.toList()
  // 画质优先：有 4K 就选 4K，缩放交给电视自己做。早期版本用面板像素数当上限，
  // 结果 1080p 面板的机器在有 4K 线路时被强行降到 1080p，观感反而变差。
  // 面板大小只影响「谁能解」，不影响「该选哪条」。
  return routes.indices.filter{pixels[it]==best}
 }
 /** 次一档：给重缓冲降码率用，返回比当前低一档的最高线路。 */
 private fun lowerTier(channel:Channel,currentPixels:Long):Int? {
  if(currentPixels<=0L)return null
  val routes=channel.playbackRoutes
  val lower=routes.indices.filter{i->val p=routes[i].routePixels;p>0L&&p<currentPixels}
  if(lower.isEmpty())return null
  val target=lower.map{routes[it].routePixels}.maxOrNull()?:return null
  // 降到 720p 以下没有意义：画面糊到不能看，还不如重缓冲。
  if(target<1280L*720L)return null
  return lower.filter{routes[it].routePixels==target}.firstOrNull()
 }
 /** 连续两次重缓冲说明这一档的码率链路已经撑不住，降到下一档（不低于 720p）。 */
 private fun maybeDowngradeBitrate(){
  if(downgradedThisTune||replay!=null||current.playbackRoutes.size<2)return
  rebufferCount++
  if(rebufferCount<2)return
  val pixels=current.playbackRoutes.getOrNull(routeIndex)?.routePixels?:0L
  val target=lowerTier(current,pixels)?:return
  downgradedThisTune=true
  android.util.Log.i(LogTags.BITRATE,"ch=${current.number} ${current.name} p=$pixels -> ${current.playbackRoutes[target].routePixels} route=$routeIndex->$target")
  // 码率自救不是观众选线，别把 manualPick 带过去。
  chooseRoute(target,userPicked=false)
 }
 fun chooseRoute(index:Int,userPicked:Boolean=true):Boolean{
  if(index !in current.playbackRoutes.indices||index==routeIndex)return false
  recoveryBudget.reset();videoFailedRoutes.clear();resetAutoHopWindow()
  if(replay!=null&&replayAddress(current.playbackRoutes[index],replay!!,System.currentTimeMillis())==null)return false
  if(replay!=null){pendingPosition=player.currentPosition.coerceAtLeast(0);replayRecovery.reset(replayRoutes().indexOf(index))};exhausted.clear();recovery.reset(index);attempt(current,index,userPicked=userPicked);return true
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
 private fun attempt(channel:Channel,index:Int,autoplay:Boolean=true,forceReuse:Boolean=false,userPicked:Boolean=false){
  if(closed)return
  runCatching{android.util.Log.w(LogTags.TRY,"ch=${channel.number} ${channel.name} route=${index+1}/${channel.playbackRoutes.size} forceReuse=$forceReuse rendered=$rendered")}
  // 先把这条线路的域名丢给后台解析：冷解析 ~95 ms 不该压在起播关键路径上。
  // 只对 https 生效（明文网关没有 DNS 成本可省），已在跑的不重复排。
  runCatching{channel.playbackRoutes.getOrNull(index)?.url?.let{NextHttpClient.warmDns(it)}}
  // 「明确点台」只管一次：自动跳到下一台之后就不再是观众点的那个台了，否则
  // 一次点击之后的整条自动跳台链都会被当成用户意图。
  if(current.id!=channel.id)intentionalPick=false
  // 观众自己按左右键选中的线路：这条线路挂了也不许自动换成别的线路。
  // 自动选路只在换台时做一次，之后线路归观众管——否则按键的结果会被悄悄撤销，
  // 徽标闪一下又弹回上一条，看起来就是「切不了线路」。
  manualPick=userPicked
  retuneJob?.cancel();requestedAutoplay=autoplay
  timeoutJob?.cancel();retryJob?.cancel();prepareJob?.cancel();stableJob?.cancel()
  // 「这台设备不支持超高清」是上一路流的结论，不能跟着压到新画面上：换台、换线路、
  // 原地重试一开始，先把这句撤下来。新的一路如果同样出不来，它会自己再报一次。
  uhdNote=null
  if(error==UhdNotice.DEVICE_UNSUPPORTED)error=""
  val routeChanged=current.id!=channel.id||routeIndex!=index
  // 接触预算按「这次换台碰了几条不同线路」计数：同一条线路原地重试不算新接触。
  // 换台时 tuneContacts 已在 tuneChannel 归零并计入事前竞速探测，这里不再清零。
  if(current.id!=channel.id){fallbackUsed=false;roundIndex=0;siblingUsed=false}
  if(routeChanged||tuneContacts==0){tuneContacts++;roundIndex=0}
  routeAttemptAt=android.os.SystemClock.elapsedRealtime()
  // Must be read before anything below clears `rendered`: only a tune that has
  // not painted yet may be retargeted in place.
  val reuseEligible=(forceReuse||retargetInFlight)&&activePlayer!=null&&!rendered&&PerfTuning.bool("reuse_player",true)
  val retained=beforeRetune!=null&&surfaceHasFrame
  // Software HEVC/AV1 needs far longer than a hardware decoder to paint 4K. The
  // short budget killed the exact attempt the viewer asked for and then hopped.
  // The emulator has no hardware decoder, so every tune there is slow by nature;
  // `uhd` cannot be used here because it is reset below per route change.
  val slowDecoder=softwareDecoder||manualDecoderMode=="software"||onEmulator
  firstFrameBudgetMs=FirstFrameWatchdogPolicy.budgetMillis(retained,slowDecoder,stallTimeoutMillis)
  current=channel;routeIndex=index;triedRoutes.add(index);aspect=app.prefs.routeAspect(aspectKey(channel,index));uhdSettleJob?.cancel();uhdSettled=false;noHopThisTune=false;zapPreview=null
  if(routeChanged){ready=false;rendered=false;videoWidth=0;videoHeight=0;videoAspect=0f;uhd=false;uhdStallRestarts=0;uhdStallGuardAt=0L;uhdCollapseDowngraded=false;dropSeenFrames=-1;dropSeenAtMs=0L}
  // A227：换台/换线都在这里过一遍——首帧之前就把"这条线是不是超高清"定下来，
  // 供视频层在 attach 之前钉 Surface。
  val pinRoute=channel.playbackRoutes.getOrNull(index)
  pinHint=UhdPinHint.resolve(channel.name,pinRoute?.channelName,pinRoute?.resolution)
  if(pinHint!=null)runCatching{android.util.Log.w(LogTags.PLANE,"pin hint ${pinHint?.first}x${pinHint?.second} from ${channel.name}")}
  tuneSerial++
  // 「全部线路都可疑」不再拦住起播（起播与预热方案 规则 1：可疑不算死）。
  // 旧逻辑在这里直接报错返回，一个上游请求都没发就告诉观众「没救了」——
  // 而观众看到的现实是「明明有线路可播，却换台了」。现在照常发请求，真的播不出来
  // 再交给 failed() 去换线/跳台，判死只认硬错误。
  if(!forceReuse&&channel.playbackRoutes.size>1&&
   channel.playbackRoutes.all{com.nexttv.net.StreamFormatGuard.isSuspect(it.url)}){
   android.util.Log.w(LogTags.RACE,"ch=${channel.number} ${channel.name} all ${channel.playbackRoutes.size} routes suspect -> still attempt")
  }
  if(beforeRetune!=null&&foreground){
   rendered=false
   retuneJob=scope.launch(start=CoroutineStart.UNDISPATCHED){beforeRetune?.invoke();ensureActive();if(!closed&&foreground)attemptPrepared(channel,index,autoplay,retained,reuseEligible,forceReuse)}
  }else attemptPrepared(channel,index,autoplay,false,reuseEligible,forceReuse)
 }
 private fun attemptPrepared(channel:Channel,index:Int,autoplay:Boolean=true,keepOld:Boolean=false,reuseEligible:Boolean=false,forceReuse:Boolean=false){
  if(closed)return
  if(!foreground){current=channel;routeIndex=index;zapPreview=null;return}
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
  current=channel;routeIndex=index;app.prefs.lastChannelId=channel.playbackRoutes.getOrNull(index)?.originalId?:channel.id;error=softNotice.orEmpty();ready=false;rendered=false;loading=false;zapPreview=null
  val serial=tuneSerial
  tuneStarted=android.os.SystemClock.elapsedRealtime();tuneResolvedChannel=null;tuneResolvedUrl=null;firstFrameMs=0;failureInfo=null;firstByteAt=0;manifestAt=0;firstSegmentAt=0;tuneWarmHit=false;tuneWarmReady=false;readyAt=0;firstFrameAt=0;videoSampleAt=0;decoderInitAt=0;decoderInitMs=0;lastRebufferAt=0;peakVideoBitrate=0;lastLoadMs=0;statsListener=null;rebufferCount=0;downgradedThisTune=false
  val old=activePlayer
  val pristine=old!=null&&old===pristinePlayer
  pristinePlayer=null
  val reusePristine=pristine&&nextDecoderContext==pristineContext&&decoderPreferences==pristinePrefs&&videoPinSize==pristinePin
  // Burst retarget: the outgoing tune has not produced a frame yet, so nothing
  // is on screen from it. Keep that player and hand it the new media source;
  // rebuilding it for every press cost a player + audio-track + surface re-init
  // and was most of the extra landing latency of a burst.
  // forceReuse：同一线路的静默重试复用当前播放器，只换 MediaSource，
  // 不再「新建一只 player + 再打一次网关」——那是把一次 503 放大成三次的原因。
  val reuse=reusePristine||(reuseEligible&&old!=null&&(retargetInFlight||forceReuse))
  retargetInFlight=false
  val cached0=if(replay==null&&decoderPreferences.defaultSelection)preloadPool.take(channel.id,index)else null
  // 线路号对不上、但条目已经就绪：换台首选的线路在预热之后被账本改了（第 3 层
  // 刚测完首帧、或上一次换台记了耗时），按线路号硬匹配就会把一个准备好的源丢掉，
  // 只能冷启一遍——实测 CCTV12 就是这样多花 0.7 秒。就绪优先，并同步 routeIndex。
  var cached=cached0
  if(cached==null&&replay==null&&decoderPreferences.defaultSelection){
   preloadPool.existing(channel.id)?.takeIf{!it.failed&&it.ready&&it.routeIndex!=index}?.let{alt->
    val got=preloadPool.take(channel.id,alt.routeIndex)
    if(got!=null){cached=got;routeIndex=got.routeIndex
     runCatching{android.util.Log.i(LogTags.PREHEAT,"layer=adopt-alt ch=${channel.name} want=$index got=${got.routeIndex}")}}
   }
  }
  // 命中诊断：命中失败要么是池里根本没有，要么是池里有但线路号对不上（见 ZapPreheat）。
  if(cached==null&&replay==null)runCatching{
   val why=preloadPool.existing(channel.id)?.let{"route=${it.routeIndex} failed=${it.failed} ready=${it.ready}"}?:"absent"
   android.util.Log.i(LogTags.PREHEAT,"layer=miss ch=${channel.name} want=$index pool=$why")
  }
  // A238：解码配置没变就把旧实例交给新台，不再重建。isReleased 防住已释放实例。
  val wantRoute=if(decoderContext.isBlank())null else routeKey(current,routeIndex)
  val wantKey=PlayerBuildKey(decoderPreferences,videoPinSize,onEmulator,wantRoute?.let{decoderHistory.discouraged(it)}?:emptySet())
  // A 项的主路径也受热调开关管：`nexttv_reuse_player 0` 时连"解码配置没变"的复用也关掉，
  // 这样才是一份能对照的开关；否则开关只挡住了 forceReuse，A 照样在跑。
  val softReuse=!reuse&&old!=null&&old===activePlayer&&!old.isReleased&&builtKey!=null&&builtKey==wantKey&&
   PerfTuning.bool("reuse_player",true)
  if(softReuse)softReuses++
  val target=if(reuse){if(!reusePristine)retargetReuses++;checkNotNull(old)} else if(softReuse){checkNotNull(old)} else makePlayer()
  activePlayer=target;surfaceHasFrame=false
  resetFrameRateEstimate()
  if(cached!=null){warmHits++;if(cached.ready)warmReadyHits++}else warmMisses++
  tuneWarmHit=cached!=null;tuneWarmReady=cached?.ready==true
  // 这里不再 clearWarm()：清空整池等于「换一次台就把刚预热好的另一个邻居扔掉」，
  // 现场日志里 pool=absent 有一半是这么来的。该收的由预热的 retain(keepIds) 和
  // pruneStale 负责，只把借出去的那份还回去。
  preloadPool.releaseBorrowed();decoderName="";softwareDecoder=false;audioDecoderName="";audioSoftwareDecoder=false
  // 保留画面的双层交接：旧播放器一旦 release 就会从旧 SurfaceView 上解绑，
  // 部分电视（TCL/海信）解绑后那一层直接刷成黑底——这就是换台仍会闪黑的根因。
  // 保留路径下只把旧播放器静音停住，等新层真正出画、旧层被释放时再由画面层释放。
  if(reuse||softReuse){/* 同一个实例继续用：既不 pause 也不 release */}
  else if(keepOld&&old!=null){runCatching{old.pause()}}else old?.release()
  // 复用时先把上一轮挂在同一只 player 上的监听器摘掉，否则每换一次台就多挂一份。
  if(reuse||softReuse){attachedStats?.let{runCatching{target.removeAnalyticsListener(it)}};attachedAnalytics?.let{runCatching{target.removeAnalyticsListener(it)}};attachedListener?.let{runCatching{target.removeListener(it)}}}
  val playbackStats=androidx.media3.exoplayer.analytics.PlaybackStatsListener(false){_,_->};statsListener=playbackStats;attachedStats=playbackStats;target.addAnalyticsListener(playbackStats)
  val tuneAnalytics=object:androidx.media3.exoplayer.analytics.AnalyticsListener {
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
   // 第二条独立通道：Player.Listener 这条会漏首帧（实测画面已经在播，会话却始终
   // rendered=false，30 秒后被首帧看门狗误杀并自动跳台）。分析事件走另一条派发
   // 链，在这里再结算一次。
   override fun onRenderedFirstFrame(eventTime:androidx.media3.exoplayer.analytics.AnalyticsListener.EventTime,output:Any,renderTimeMs:Long){
    if(target!==player||serial!=tuneSerial)return
    markFirstFrame(target,serial)
   }
   override fun onVideoSizeChanged(eventTime:androidx.media3.exoplayer.analytics.AnalyticsListener.EventTime,videoSize:androidx.media3.common.VideoSize){
    if(target!==player||serial!=tuneSerial)return
    recordVideoAspect(videoSize.width,videoSize.height,videoSize.pixelWidthHeightRatio)
   }
   override fun onDroppedVideoFrames(eventTime:androidx.media3.exoplayer.analytics.AnalyticsListener.EventTime,droppedFrames:Int,elapsedMs:Long){
    runCatching{android.util.Log.w(LogTags.FPS,"dropped=$droppedFrames in ${elapsedMs}ms")}
    // 这两个数是「自本次播放开始」的累计值：只判增量，且起播宽限期内一律不动手。
    val prevFrames=dropSeenFrames;val prevAt=dropSeenAtMs
    dropSeenFrames=droppedFrames;dropSeenAtMs=elapsedMs
    if(prevFrames<0||elapsedMs<prevAt)return
    val delta=droppedFrames-prevFrames
    val window=elapsedMs-prevAt
    if(UhdCollapsePolicy.isSustainedCollapse(elapsedMs,delta,window))guardUhdVideoStall(delta,window)
   }
  }
  target.addAnalyticsListener(tuneAnalytics);attachedAnalytics=tuneAnalytics
  val tuneListener=listen(target,serial);target.addListener(tuneListener);attachedListener=tuneListener
  tuneReused=reuse||softReuse
  target.volume=1f;target.playWhenReady=foreground&&autoplay
  loadingJob=scope.launch{delay(500);if(serial==tuneSerial&&!ready)loading=true}
  watch(serial)
  if(cached!=null){preloadPool.adopt(cached);target.setMediaSource(cached.source);target.prepare();target.playWhenReady=foreground&&autoplay;return}
  prepareJob=scope.launch{
   try{val media=sourceFactory.create(channel,index,replay);ensureActive();if(serial==tuneSerial&&!closed){val position=pendingPosition;pendingPosition=null;if(position!=null)target.setMediaSource(media,position)else target.setMediaSource(media);target.prepare();target.playWhenReady=foreground&&autoplay}}
   catch(e:CancellationException){throw e}catch(e:Exception){failWithReason(e.javaClass.simpleName,playbackFailureMessage(e),serial,isDefinitiveRouteFailure(e),isUnreachableRoute(e))}
  }
 }
 /**
  * 上游的 429/503 与「4 秒无数据」几乎都是瞬时的：实测同一路会话在 1 s 内就能
  * 重新建好（并发的第 7 路才 503，紧接着就 200）。所以先在原线路上静默退避重试，
  * 只有真正退避完了才对外报错、才考虑切线路。
  */
 /**
  * A100：4K 解码输出塌陷的自愈。
  *
  * 现场日志（TCL 播 CCTV4K，A99）抓到过一段 80 多秒的持续卡顿：
  * 送进解码器的是满帧率（`[QIB]V 50/s`），但解码器交出来的只有 `[ROB]V 9-10/s`，
  * 于是渲染端每秒丢 40 帧、画面一顿一顿、音频照真实时间走，观众看到的就是
  * “卡顿 + 音画不同步”。这段之前有 `MS_OMX_HEVCDEC Error Code 0 0 10 0`，
  * 紧接着厂商的 video overlay 被 `MISVP_Close` + `setMute` 整套拆掉。
  *
  * 也就是说：一旦厂商解码/显示通路在播放当中塌了，我们的播放器自己不会恢复，
  * 界面还显示在播，实际只有 10 fps。缓冲、首帧、卡顿看门狗都看不见这个状态
  * （数据一直是满的、画面一直在出），只有丢帧速率能反映出来。
  *
  * 处理方式：确认是持续塌陷（3 秒内丢 40 帧以上）就原地重建一路播放器——解码器
  * 和 surface 都会重新挂一遍，等于把厂商通路重新打开。4K 仍然只走硬解，不会因为
  * 这次自愈降软解。每 20 秒最多一次、每次换台最多两次，避免自愈本身变成抖动。
  */
 /**
  * A103：4K 解码输出塌陷的**前置探测**，不再重建播放器。
  *
  * 旧实现（A100）一丢帧就 attempt() 重建：每重建一次就是一次新的上游请求、
  * 一次解码器初始化、还会再关一次视频层，等于"自愈风暴"。现在这里只做统计与
  * 判断，真正的动作交给 [videoPlaneRecovery] 的三档本地自愈：
  *   1 重打尺寸 → 2 重绑 surface → 3 换一个 SurfaceView（同一个播放器）。
  * 三档都不拉流，所以失败也不会多打一次上游。冷却 8 秒、每台最多 3 次。
  */
 private fun guardUhdVideoStall(dropped:Int,elapsedMs:Long){
  if(closed)return
  val now=android.os.SystemClock.elapsedRealtime()
  // 缓冲不足时的丢帧是上游/网络问题，重打 surface 没用，只会把画面再黑一次。
  val buffered=player.totalBufferedDuration.coerceAtLeast(0)
  val action=UhdCollapsePolicy.decide(
   uhd=uhd,
   foreground=foreground,
   replay=replay!=null,
   bufferedMs=buffered,
   sinceLastMs=now-uhdStallGuardAt,
   planeRecoveries=uhdStallRestarts,
   alreadyDowngraded=uhdCollapseDowngraded,
  )
  if(action==UhdCollapseAction.NONE)return
  uhdStallGuardAt=now
  if(action==UhdCollapseAction.DOWNGRADE){
   uhdCollapseDowngraded=true
   val pixels=current.playbackRoutes.getOrNull(routeIndex)?.routePixels?.takeIf{it>0L}
    ?: (videoWidth.toLong()*videoHeight)
   val target=lowerTier(current,pixels)
   if(target==null){
    runCatching{android.util.Log.w(LogTags.BITRATE,"ch=${current.number} ${current.name} uhd collapse no lower route p=$pixels dropped=$dropped/${elapsedMs}ms")}
    return
   }
   runCatching{android.util.Log.w(LogTags.BITRATE,"ch=${current.number} ${current.name} uhd collapse downgrade p=$pixels -> ${current.playbackRoutes.getOrNull(target)?.routePixels} route=$routeIndex->$target dropped=$dropped/${elapsedMs}ms")}
   chooseRoute(target,userPicked=false)
   return
  }
  uhdStallRestarts=(uhdStallRestarts+1).coerceAtMost(UhdCollapsePolicy.MAX_PLANE_RECOVERIES)
  val tier=uhdStallRestarts
  val result=videoPlaneRecovery?.invoke(tier) ?: "no-host"
  runCatching{android.util.Log.w(LogTags.PLANE,"recover ch=${current.number} ${current.name} route=${routeIndex+1}/${current.playbackRoutes.size} dropped=${dropped}/${elapsedMs}ms buf=${buffered}ms res=${videoWidth}x${videoHeight} $result")}
 }
 private fun retrySameRoute(message:String,serial:Int):Boolean{
  // 这条线路已经被证实「回的不是播放列表」（比如网关那句「30 秒内暂停向官方
  // 请求」），原地再打一次只是读它的缓存，白白拖掉 1 秒起播预算。
  current.playbackRoutes.getOrNull(routeIndex)?.let{ if(com.nexttv.net.StreamFormatGuard.isSuspect(it.url))return false }
  // 上游已经明确说了「等 N 秒再来」（429 + Retry-After，或正文里的「冷却中 N 秒」）。
  // 这时候原地退避 1.5/2.5/4 秒连打三次，只是在上游刚点过名的窗口里再撞三次：一次
  // 也成功不了，还多烧两格接触额度。交给 failed() 的「等冷却」分支按它给的秒数等，
  // 等完再重试同一条线——那里本来就有 wait-same。
  current.playbackRoutes.getOrNull(routeIndex)?.let{ route->
   val family=LineFamily.of(route.url)
   if(FamilyCooldown.routeRemainingMs(route.url)>=UPSTREAM_SAYS_WAIT_MS)return false
  }
  // 单线路频道没有备线可换，退避必须更耐心：第一次完全静默等 1.5 s（实测网关
  // 1 s 内就恢复），第二次才显示「线路无响应，正在重试」，第三次仍失败才把
  // 真实错误（例如 HTTP 503）交给界面。多线路频道有竞速/换线兜底，退避仍然用
  // 250/700 ms，避免把用户的换台动作拖慢。
  val single=current.playbackRoutes.size<=1
  // 单线路多给一次机会：1.5 s 静默 → 2.5 s（此时才提一句）→ 4 s。
  val maxRetries=if(single)3 else 2
  if(sameRouteRetries>=maxRetries)return false
  val transient=message.contains("HTTP 429")||message.contains("HTTP 503")||message.contains("HTTP 502")||
   message.contains("HTTP 504")||message.contains("HTTP 500")||message.contains("秒无数据")
  if(!transient)return false
  sameRouteRetries++
  val delayMs=when{
   single&&sameRouteRetries==1->1500L
   single&&sameRouteRetries==2->2500L
   single->4000L
   // 多线路原先 250/700 ms，两跳加起来不到 1 s——网关 503 的恢复窗口本身就是
   // 「≤1 s」，等于每次都在恢复之前就打完收手，然后换线再撞一次。改成 400/1200，
  // 把第一次重试放到恢复之后，换线留给真正的坏线路。
   sameRouteRetries==1->400L
   else->1200L
  }
  // 重试期间不弹原始错误：单线路第一次重试保持安静，第二次给一句人话，
  // 并且这句话要活过下一次 attemptPrepared（所以存进 softNotice）。
  if(single&&sameRouteRetries==2){softNotice=if(message.contains("秒无数据"))"线路无响应，正在重试"else"线路繁忙，正在重试";error=softNotice.orEmpty()}
  runCatching{android.util.Log.i(LogTags.RETRY,"ch=${current.number} ${current.name} route=${routeIndex+1}/${current.playbackRoutes.size} try=$sameRouteRetries wait=${delayMs}ms single=$single msg=${message.replace('\n',' ').take(60)}")}
  sameRouteJob?.cancel()
  // 复用当前播放器，只换 MediaSource：重建播放器会再打一次网关，把一次 503
  // 放大成三次请求，正好撞在上游并发限额上。
  sameRouteJob=scope.launch{delay(delayMs);if(!closed&&serial==tuneSerial&&foreground)attempt(current,routeIndex,forceReuse=true)}
  return true
 }
 private fun failed(message:String,serial:Int,definitive:Boolean=false,unreachable:Boolean=false){RouteTiming.record(routeKey(current,routeIndex),(firstByteAt-tuneStarted).coerceAtLeast(0),-1,false);
  // 跳台额度按「地址还能不能救」算：连接层不通（拒绝/域名解不出/不可达）重试同一个地址
  // 没有任何意义，按硬失败给足跳台额度。但它不参与 RouteHealth 判死——网关可能只是
  // 拒了一下，把线路拉进隐藏组会把好线路藏起来。
  val hopHard=definitive||unreachable
  // 兄弟出口也倒了才算两条路都走不通：这时才该冷却，避免在主出口/兄弟出口之间反复弹。
  // playbackRoutes 里是 m3u 原地址，看不出实际播的是兄弟出口，所以用本轮解析结果判。
  if(tuneResolvedChannel==current.id&&tuneResolvedUrl?.let{com.nexttv.net.SiblingFallback.isSibling(it)}==true)
   com.nexttv.net.SiblingFallback.markFailed(current.id)
  runCatching{android.util.Log.w(LogTags.STOP,"enter ch=${current.number} ${current.name} contacts=$tuneContacts rounds=$roundIndex definitive=$definitive unreachable=$unreachable closed=$closed serial=${serial==tuneSerial} recovering=$recovering fg=$foreground msg=${message.replace('\n',' ').take(50)}")}
  if(closed||serial!=tuneSerial||recovering||!foreground){runCatching{android.util.Log.w(LogTags.STOP,"guard-drop ch=${current.number} ${current.name} closed=$closed serial=${serial==tuneSerial} recovering=$recovering fg=$foreground")};return}
  // 设备解不出超高清是终态结论：不再按源站繁忙重试，也不自动跳台，直接把
  // 「该设备不支持超高清，请换台或换线路」留在屏幕上。多线路台先让 failed()
  // 把其它线路走完，全部都不行才落到这句。
  val uhdUnsupported=message==UhdNotice.DEVICE_UNSUPPORTED
  if(uhdUnsupported&&(replay!=null||routeCount<=1)){
   timeoutJob?.cancel();loadingJob?.cancel();sameRouteJob?.cancel();retryJob?.cancel();loading=false
   ready=false;quietRecovery=false;recovering=false
   player.pause()
   uhdNote=message
   error=message
   return
  }
  // 已经出过图（这一台真的播出过画面）时的失败，是「播出当中掉了一下」，不是
  // 「这台不能播」：HLS 切段、上游偶发 5xx、被上游踢连接都会抛一次 onPlayerError。
  // 旧逻辑会一路落到「所有线路都暂时不可用」再 pause()，屏幕上是这一台冻住的画面，
  // 上面却盖一句整台没救——河南/吉林/CCTV17 实测都是这么来的。先原地重连。
  val hadFrame=rendered&&firstFrameAt>0L
  // 403 只在「一次都没出过画」时才等于这条地址被判死（要鉴权、被拉黑）。
  // 已经出过画的 403 通常是上游把某一个分片拒了：实测 1905 relay 的 4K 分片平均
  // 六个里就有一个 403，裸 curl 也一样拿到 403，而清单本身是好的——这时按「播出
  // 当中掉了一下」原地重连，别升格成「这条线路不能用」，否则观众看到的是画面闪
  // 一下接着自动跳台。重连次数仍由 frameLossRetries 封顶，真坏掉的线路照样会走到
  // 换线/跳台。
  val renderedForbidden=hadFrame&&message.contains("403")
  // 403 且一次画都没出过：现场日志里这是「我方把上游额度打满」的典型形态——
  // 事前竞速探到 200，起播几秒后抛 403，网关正文写的是「30 秒内暂停向官方请求」。
  // 旧逻辑当场 definitive=true → 换线/判死 → 自动跳台，观众看到信息栏的台名自己
  // 往上跳、过一会儿又跳回来，而这台其实等一轮就能播。改成先等再试：同一地址在
  // 一轮里等满两次仍 403，才交回判死流程去跳台。
  // 还有一条一次都没播过的线路时，403 不该拿去换 5 s + 15 s 的等待：同台的另一条
  // 地址是比「等这一家恢复」更快的出路（CCTV5 两条线路，403 那条等了 20 s 才跳台，
  // 另一条从头到尾没播过）。等一等只留给「换无可换」的台。
  val otherRouteFree=current.playbackRoutes.indices.any{idx->
   idx!=routeIndex&&idx !in triedRoutes&&
    RouteHealth.isAvailable(current.playbackRoutes[idx])&&
    !FamilyCooldown.routeCooling(current.playbackRoutes[idx].url)
  }
  if(!hadFrame&&message.contains("403")&&!otherRouteFree){
   val forbiddenUrl=current.playbackRoutes.getOrNull(routeIndex)?.url
   val now=android.os.SystemClock.elapsedRealtime()
   val hold=forbiddenUrl?.let{ForbiddenGuard.noteForbidden(it,now)}
   if(forbiddenUrl!=null&&hold!=null){
    val wait=maxOf(hold,FamilyCooldown.routeRemainingMs(forbiddenUrl))
    FamilyCooldown.muteLine(forbiddenUrl,wait,"status403")
    timeoutJob?.cancel();loadingJob?.cancel();retryJob?.cancel();loading=false
    ready=false;quietRecovery=false;recovering=false
    softNotice=MSG_SOURCE_HOLD;error=MSG_SOURCE_HOLD
    runCatching{android.util.Log.w(LogTags.COOL,"forbidden-hold ch=${current.number} ${current.name} route=${routeIndex+1}/${current.playbackRoutes.size} wait=${wait}ms")}
    sameRouteJob?.cancel()
    sameRouteJob=scope.launch{delay(wait+150L);if(!closed&&serial==tuneSerial&&foreground)attempt(current,routeIndex,forceReuse=true)}
    return
   }
  }
  val fatal=definitive&&!renderedForbidden
  if(hadFrame&&(!definitive||renderedForbidden)&&frameLossRetries<3){
   frameLossRetries++
   sameRouteJob?.cancel()
   runCatching{android.util.Log.i(LogTags.RECONNECT,"ch=${current.number} ${current.name} route=${routeIndex+1}/${current.playbackRoutes.size} try=$frameLossRetries msg=${message.replace('\n',' ').take(80)}")}
   val waitMs=if(frameLossRetries==1)600L else 1200L
   sameRouteJob=scope.launch{delay(waitMs);if(!closed&&serial==tuneSerial&&foreground)attempt(current,routeIndex,forceReuse=true)}
   return
  }
  // 多线路频道不做原地重试：在原地址上重试和换一条地址都是一次网关请求，但换
  // 地址还能绕开单条线路的限额。原地退避只留给没有备线的台（那里换无可换）。
  val multi = current.playbackRoutes.size > 1
  if(!fatal&&!unreachable&&!multi&&retrySameRoute(message,serial)){runCatching{android.util.Log.w(LogTags.STOP,"same-route-retry ch=${current.number} ${current.name} try=$sameRouteRetries")};return}
  // Both the player callback and the prepare/resolve exception path converge
  // here. Mark the route that actually failed before the retry job advances
  // current/routeIndex; otherwise the 404 card stays visible until the next
  // five-minute idle sweep.
  if(definitive)currentRoute?.let(RouteHealth::markPlaybackDefinitiveFailure)
  // 换台本身会让上一路流中断，这不是"线路故障"。手动换台 1.5 s 内的失败不记
  // 日志，否则 ZapFail 里全是自己按出来的噪声。
  if(android.os.SystemClock.elapsedRealtime()-lastManualZapAt>=1500L)runCatching{android.util.Log.w(LogTags.FAIL,"ch=${current.number} ${current.name} route=${routeIndex+1}/${current.playbackRoutes.size} warm=${if(tuneWarmHit)1 else 0}/${if(tuneWarmReady)1 else 0} definitive=$definitive unreachable=$unreachable msg=${message.replace('\n',' ').take(120)}")}
  if(offline()||networkLost){
   if(replay!=null)pendingPosition=pendingPosition?:player.currentPosition.coerceAtLeast(resumePosition)
   waitForNetwork()
   return
  }
  // 规则 4：429/5xx 立即止血。冷却期内不换线、不跳台、不探测、不预热，
  // 冷却结束再从原来那条线路续上——限额被打穿正是「被拒之后还在猛打」造成的。
  if(replay==null&&!hadFrame&&!uhdUnsupported&&GatewayCooldown.cooling()){
   val wait=GatewayCooldown.remainingMs()
   recovering=false;quietRecovery=false;ready=false
   loadingJob?.cancel();timeoutJob?.cancel();sameRouteJob?.cancel();loading=false
   error=MSG_SOURCE_HOLD
   runCatching{android.util.Log.i(LogTags.COOL,"hold ch=${current.number} ${current.name} wait=${wait}ms route=${routeIndex+1}/${current.playbackRoutes.size}")}
   sameRouteJob=scope.launch{delay(wait+150L);if(!closed&&serial==tuneSerial&&foreground)attempt(current,routeIndex,forceReuse=true)}
   return
  }
  // 规则 3：每台 3 次上游接触封顶，兜底另给 1 次。到顶之后不再换线、不再跳台。
  // 但「预算到顶」不能压过「这个台还有一条线路一次都没播过」：预算的用途是别把
  // 一次失败放大成一片失败，不是让第二条线路永远没机会（CCTV5/16 现场日志里
  // 两条线路的台从头到尾只播过竞速赢家那一条，然后直接跳台）。
  val untriedRouteNow=current.playbackRoutes.indices.any{idx->
   idx!=routeIndex&&idx !in triedRoutes&&
    RouteHealth.isAvailable(current.playbackRoutes[idx])&&
    !FamilyCooldown.routeCooling(current.playbackRoutes[idx].url)
  }
  if(replay==null&&!hadFrame&&!uhdUnsupported&&!StartupBudget.canSwitch(tuneContacts)&&!untriedRouteNow){
   loadingJob?.cancel();timeoutJob?.cancel();sameRouteJob?.cancel();loading=false
   ready=false;quietRecovery=false;recovering=false
   if(StartupBudget.canFallback(fallbackUsed)){
    fallbackUsed=true
    error=MSG_SOURCE_BUSY
    runCatching{android.util.Log.w(LogTags.BUDGET,"fallback ch=${current.number} ${current.name} contacts=$tuneContacts route=${routeIndex+1}/${current.playbackRoutes.size}")}
    sameRouteJob=scope.launch{delay(1_500L);if(!closed&&serial==tuneSerial&&foreground)attempt(current,routeIndex,forceReuse=true)}
    return
   }
   // 预算只封顶「同一个台的上游接触」。跳台换的是另一个台，接触计数随换台清零，
   // 所以不能因为本台钱花完就拒绝跳台——否则多线路台（竞速一次记两格）反而比
   // 单线路台更难自救。软/硬跳台额度、观众正在按键、手动选线这些保护照算。
   val orderedBudget=app.channels.displayChannels
   // 预算封顶这一支同样按线族挑：跳台换的是另一个台，不该继续撞刚拒了我们的那一簇。
   val planBudget=planHopCached(current,orderedBudget)
   val jump=planBudget.channel
   val hop=HopPolicy.afterBudgetExhausted(
    autoRecovery=RollbackFlags.AUTO_RECOVERY,autoHop=app.prefs.autoHop,
    intentionalPick=intentionalPick||hopChain,manualPick=manualPick,quietRecovery=quietRecovery,
    now=android.os.SystemClock.elapsedRealtime(),lastManualZapAt=lastManualZapAt,
    hopsUsed=autoChannelHops,softHopsUsed=softChannelHops,definitive=hopHard,
    lineupSize=orderedBudget.size,candidateAvailable=jump!=null)
   if(hop.allowed&&jump!=null){
    exhausted+=current.id
    if(hopHard)autoChannelHops++ else softChannelHops++
    rememberHopFamily()
    runCatching{android.util.Log.w(LogTags.HOP,"budget-exhausted ch=${current.number} ${current.name} -> ${jump.number} ${jump.name} definitive=$hopHard contacts=$tuneContacts tier=${planBudget.tier}")}
    player.pause();autoHopNote=AUTO_HOP_NOTE
    retryJob=scope.launch{delay(300);if(!closed&&serial==tuneSerial&&foreground){error="";val index=preferredRoute(jump);tuneContacts=0;fallbackUsed=false;roundIndex=0;recovery.reset(index);hopChain=true;attempt(jump,index)}}
    return
   }
   // 没台可跳，但「没台可跳」本身分三种：都在冷却、族额度用完、真的全试过。
   // 前两种值得等一次（8 秒内原地转圈，45 秒内给倒计时），不该甩一句「源站繁忙」。
   if(!noHopThisTune&&scheduleWaitRetry(current,planBudget,serial,hopHard))return
   // 以前这里静默落到「源站繁忙」，看不出是哪一条闸门拦的。原因落日志，
   // 下次「为什么没跳台」一条 ZapHop skip 就能回答。
   runCatching{android.util.Log.w(LogTags.HOP,"skip ch=${current.number} ${current.name} reason=${hop.reason} definitive=$hopHard hops=$autoChannelHops/$softChannelHops candidates=${orderedBudget.size}")}
   noHopThisTune=true
   player.pause()
   error=MSG_SOURCE_BUSY
   runCatching{android.util.Log.w(LogTags.BUDGET,"exhausted ch=${current.number} ${current.name} contacts=$tuneContacts cap=${StartupBudget.totalCap()} hopable=false")}
   return
  }
  stableJob?.cancel();recoveryBudget.enter(current.id)
  if(replay!=null){
   recovering=true;quietRecovery=true;loadingJob?.cancel();timeoutJob?.cancel();loading=false
   resumePosition=player.currentPosition.coerceAtLeast(resumePosition);pendingPosition=resumePosition
   val eligible=replayRoutes();val next=if(recoveryBudget.remaining(stallTimeoutMillis)<=0)null else replayRecovery.next(eligible.size,eligible.indexOf(routeIndex))?.let{eligible[it]}
   if(next==null){quietRecovery=false;error="回放暂不可用，可在快捷菜单选择“返回直播”\n$message";return}
   val retry=next;retryJob=scope.launch{delay(1000);if(!closed&&serial==tuneSerial&&foreground){if(offline()||networkLost)waitForNetwork()else attempt(current,retry)}};return
  }
  // 观众自己选的线路挂了：停在原地，如实告诉他这条不行。
  // 自动换线只属于「换台时替观众挑一条」，不属于「撤销观众刚才的按键」。之前的
  // 行为是立刻 failover 回上一条能播的线路，徽标闪一下又弹回去，看起来就是
  // 线路根本切不动——观众还以为按键丢了。
  if(manualPick&&!definitive){
   manualPick=false
   quietRecovery=false;recovering=false
   loadingJob?.cancel();timeoutJob?.cancel();sameRouteJob?.cancel();loading=false
   player.pause()
   error=MSG_ROUTE_UNAVAILABLE
   return
  }
  recovering=true;quietRecovery=true;ready=false;loadingJob?.cancel();timeoutJob?.cancel();loading=false
  // 单线路频道没有「换线」这回事：RouteRecovery.next(1,0) 会返回 0，等于拿同一条
  // 地址再打一次，正好把退避省下的那点额度又撞回去（实测 ch=134 三次 503 之后还
  // 多打了一发）。所以只在真的有第二条线路时才走 failover。
  var nextRoute=if(routeCount<=1) null else if(recoveryBudget.remaining(stallTimeoutMillis)<=0)null else recovery.nextPreferSameTier(current.playbackRoutes,routeIndex)
  // 已知回的不是可播清单的线路不再当候选：换过去只会再黑一次。这里有它，才
  // 能让「两条线都坏」在第一次失败就直接落到跳台/报错，而不是黑屏里绕圈。
  val failRoutes=current.playbackRoutes
  fun unusableRoute(i:Int)=!RouteHealth.isAvailable(failRoutes[i])||com.nexttv.net.StreamFormatGuard.isSuspect(failRoutes[i].url)
  // 「这一家上游刚说过让我们等」不等于「这条线坏了」：不选它，但也不据此判死，
  // 否则 relay 冷却期间整个台会被当成全死、直接跳台。
  fun coolingRoute(i:Int)=FamilyCooldown.routeCooling(failRoutes[i].url)
  while(nextRoute!=null&&(unusableRoute(nextRoute)||coolingRoute(nextRoute)))nextRoute=recovery.nextPreferSameTier(failRoutes,nextRoute)
  // 换线换无可换，但主出口可能只是被上游拒了：同一份内容在别的目录下往往还活着。
  // 兄弟出口由 SiblingMounts 按地址形状给（源里写明的优先），只试一次、
  // 不进竞速、不进预热，失败了照旧走跳台。
  if(nextRoute==null&&!siblingUsed){
   val dead=current.playbackRoutes.getOrNull(routeIndex)
   val sibling=dead?.let{com.nexttv.net.SiblingFallback.take(current.id,it.url)}
   if(sibling!=null){
    val patched=current.playbackRoutes.toMutableList().also{it[routeIndex]=it[routeIndex].copy(url=sibling)}
    val next=current.copy(routes=patched)
    current=next;siblingUsed=true
    runCatching{android.util.Log.i(LogTags.FALLBACK,"ch=${current.number} ${current.name} primary dead -> sibling $sibling")}
    // 这里不能 recovery.reset()：兄弟出口换的是「同一格地址」，不是新的一条线路。
    // 一 reset 就把「第 1 条已经试过」忘了，于是第二格永远轮不到、整台永远判不死，
    // 界面还会说「请切换其他线路」（其实其他线路一次都没试）。
    retryJob?.cancel()
    retryJob=scope.launch{delay(300);if(!closed&&foreground&&serial==tuneSerial)attempt(next,routeIndex)}
    return
   }
  }
  // 到这里还没有候选，但可能只是「上游让我们等」而不是这个台坏了：如果还有
  // 线路处在某一家上游的冷却期里，就等到它冷却结束再试同一条线，别急着跳台。
  // 判据只看线族冷却，不看 GatewayCooldown（那是网关自己忙，全局的）。
  if(nextRoute==null&&!rendered){
   val cooling=current.playbackRoutes.indices
    .filter{coolingRoute(it)}
    .minByOrNull{FamilyCooldown.routeRemainingMs(failRoutes[it].url)}
   if(cooling!=null){
    val family=LineFamily.of(failRoutes[cooling].url)
    val remain=FamilyCooldown.routeRemainingMs(failRoutes[cooling].url)
    val wait=HoldPolicy.familyWaitMs(remain)
    if(wait!=null){
     quietRecovery=false;recovering=false;ready=false;loading=false
     loadingJob?.cancel();timeoutJob?.cancel();sameRouteJob?.cancel()
     error=MSG_SOURCE_HOLD
     runCatching{android.util.Log.w(LogTags.NOTICE,"hold ch=${current.number} ${current.name} family=$family wait=${wait}ms route=${cooling+1}/${current.playbackRoutes.size}")}
     sameRouteJob=scope.launch{delay(wait+150L);if(!closed&&serial==tuneSerial&&foreground)attempt(current,cooling,forceReuse=true)}
     return
    }
    // 等不起：这一家还要很久。别让观众对着黑屏等，往下走跳台路径。
    runCatching{android.util.Log.w(LogTags.NOTICE,"skip-hold ch=${current.number} ${current.name} family=$family remain=${remain}ms route=${cooling+1}/${current.playbackRoutes.size}")}
   }
  }
  // 兜底再试一条：判死整台之前，必须保证「这几条线本轮真的都打过」。
  // RouteHealth / StreamFormatGuard 记的是某一刻的结论（403、正文不是清单、竞速探针
  // 拿到错误页），有效期 10 分钟，分不清「上游让我们等一会儿」和「这条线坏了」。
  // 这种缓存适合用来排先后，不适合用来回答「还有没有下一条可试」——一次偶发 403
  // 就足以让整台在这里被判死、跳到别的簇，而观众手动点回来又能播（实测 CCTV16 就是）。
  // 所以还有没试过的线路时，挑最像的一条硬试一次；试完仍失败，照旧走跳台。
  if(!lastResortUsed){
   val untried=failRoutes.indices.filter{it!=routeIndex&&it !in triedRoutes}
   if(untried.isNotEmpty()){
    // 排序：不在冷却的优先，其次「只是可疑」优先，再按清晰度。宁可先试 4K 那条
    // 活着的，也别拿同族的 1080p 再撞一次限流。
    val pick=untried.sortedWith(
     compareBy<Int>{if(FamilyCooldown.routeCooling(failRoutes[it].url))1 else 0}
      .thenBy{if(com.nexttv.net.StreamFormatGuard.isSuspect(failRoutes[it].url))1 else 0}
      .thenByDescending{failRoutes[it].routePixels}
      .thenBy{it}
    ).first()
    lastResortUsed=true
    runCatching{android.util.Log.w(LogTags.FAIL,"last-resort ch=${current.number} ${current.name} route=${pick+1}/${failRoutes.size} pixels=${failRoutes[pick].routePixels} health=${RouteHealth.status(failRoutes[pick])} suspect=${com.nexttv.net.StreamFormatGuard.isSuspect(failRoutes[pick].url)} cooling=${FamilyCooldown.routeRemainingMs(failRoutes[pick].url)}ms")}
    retryJob?.cancel()
    retryJob=scope.launch{delay(300);if(!closed&&foreground&&serial==tuneSerial)attempt(current,pick,forceReuse=true)}
    return
   }
  }
  val channel=current
  var searchPaused=false
  // Auto-hop is for an idle viewer stuck on a dead channel. While the viewer is
  // pressing next/prev, hopping as well is what made a quick zap run through
  // several channels on its own.
  // 明确点进一个台（列表/侧栏）时，「刚换台」保护不该生效：观众要看的是内容，
  // 这个台全坏就该自动跳到下一个能播的台，而不是停在这里讲道理。
  val intentional=intentionalPick||hopChain
  val browsing=noHopThisTune||AutoRecoveryPolicy.browsingNow(intentional,android.os.SystemClock.elapsedRealtime(),lastManualZapAt)
  val hopGate=if(!RollbackFlags.AUTO_RECOVERY)"auto-recovery-off" else if(!app.prefs.autoHop)"auto-hop-off" else if(nextRoute!=null)"has-route" else if(browsing)"browsing" else "ok"
  runCatching{android.util.Log.w(LogTags.STOP,"hop-gate ch=${current.number} ${current.name} gate=$hopGate hops=$autoChannelHops/$softChannelHops hopHard=$hopHard nextRoute=$nextRoute browsing=$browsing intentional=$intentionalPick chain=$hopChain")}
  val nextChannel=if(!RollbackFlags.AUTO_RECOVERY||!app.prefs.autoHop)null else if(nextRoute==null&&!browsing){
   exhausted+=channel.id
   // Keep the failing channel at its original position. Appending it to the
   // visible list put it last, so a forward search had no candidate after it.
   val ordered=app.channels.displayChannels
   if(!AutoRecoveryPolicy.canHop(autoChannelHops,softChannelHops,hopHard,ordered.size)){
    // A large lineup is capped for safety. Only claim "no channels" when the
    // whole visible list was actually exhausted; otherwise say we paused.
    searchPaused=AutoRecoveryPolicy.searchPaused(autoChannelHops,ordered.size)
    null
   } else {
    // 按线族挑，不按「下一个是哪一号」挑：紧挨着的几个台常常同属刚拒了我们
    // 的那一簇，逐个试过去等于反复撞同一份额度。
    val plan=planHopCached(channel,ordered)
    plan.channel?.let{ch->
     android.util.Log.w("NextTVSwitch","dir=$direction cur=${channel.name}#${channel.number} all=${app.channels.channels.size} exhausted=${exhausted.size} soft=$softChannelHops auto=$autoChannelHops definitive=$hopHard tier=${plan.tier} chosen=${ch.name} switched=${plan.switchedFamily} skipped=${plan.skipped.size} wait=${plan.shortestWaitMs}")
    } ?: android.util.Log.w("NextTVSwitch","dir=$direction cur=${channel.name}#${channel.number} tier=${plan.tier} reason=${plan.reason} skipped=${plan.skipped.size} wait=${plan.shortestWaitMs} unknown=${plan.unknownFamily}")
    plan.channel
   }
  }else null
  if(nextChannel!=null){if(hopHard)autoChannelHops++ else softChannelHops++;rememberHopFamily()}
  if(nextRoute==null&&nextChannel==null){
   quietRecovery=false;player.pause()
   if(uhdUnsupported){uhdNote=message;error=message;return}
   // 终态文案要看「这份源还认不认得出第二条上游」：单簇源里没有台可跳是真的整源
   // 都黑了，说「该频道所有线路均暂不可用」会把观众引去一个个点台。
   val planFinal=if(app.prefs.autoHop&&RollbackFlags.AUTO_RECOVERY)planHopCached(channel,app.channels.displayChannels)else null
   // 「刚换台 2 秒内不跳」只是推迟跳台，不是取消跳台：观众点一个 404 的台，失败在
   // 几十毫秒内回来，正落在这个窗口里，旧写法把这一次判定当成了最终判定——自动换台
   // 开着也一直停在「该频道所有线路均暂不可用」。这里等窗口过去再判一次；期间观众
   // 只要再按一次键，tuneSerial 就变了，这次判定自然作废。预算耗尽（noHopThisTune）
   // 不参与推迟，那是真的没额度了。
   if(!noHopThisTune&&browsing&&app.prefs.autoHop&&RollbackFlags.AUTO_RECOVERY){
    val orderedDefer=app.channels.displayChannels
    val waitDefer=AutoRecoveryPolicy.deferMillis(android.os.SystemClock.elapsedRealtime(),lastManualZapAt)
    val planDefer=planHopCached(channel,orderedDefer)
    val jumpDefer=planDefer.channel
    if(waitDefer!=null&&jumpDefer!=null&&AutoRecoveryPolicy.canHop(autoChannelHops,softChannelHops,hopHard,orderedDefer.size)){
     runCatching{android.util.Log.w(LogTags.HOP,"defer ch=${channel.number} ${channel.name} wait=${waitDefer}ms -> ${jumpDefer.number} ${jumpDefer.name}")}
     retryJob?.cancel()
     retryJob=scope.launch{
      delay(waitDefer)
      // 「保留画面」会把上一台的 ready 带过来，所以这里不能拿 ready 当「已经能播了」
      // 的判据：迟到的那一次判定只需要确认「还是这个台、还在前台、观众没再按键、
      // 依然没有画面」。
      val stillDead=error.isNotEmpty()
      if(closed||serial!=tuneSerial||!foreground||!app.prefs.autoHop||!stillDead){
       runCatching{android.util.Log.w(LogTags.HOP,"defer-skip ch=${channel.number} ${channel.name} closed=$closed serial=$serial/$tuneSerial fg=$foreground autoHop=${app.prefs.autoHop} dead=$stillDead")}
       return@launch
      }
      // 观众这段时间里自己换了台，这次推迟就作废；否则按当下的额度再判一次。
      if(!AutoRecoveryPolicy.canHop(autoChannelHops,softChannelHops,hopHard,app.channels.displayChannels.size))return@launch
      exhausted+=channel.id
      if(hopHard)autoChannelHops++ else softChannelHops++
      rememberHopFamily()
      runCatching{android.util.Log.w(LogTags.HOP,"deferred-now ch=${channel.number} ${channel.name} -> ${jumpDefer.number} ${jumpDefer.name} hops=$autoChannelHops/$softChannelHops")}
      val index=preferredRoute(jumpDefer);tuneContacts=0;fallbackUsed=false;roundIndex=0;recovery.reset(index);autoHopNote=AUTO_HOP_NOTE;hopChain=true;error=""
      attempt(jumpDefer,index)
     }
    }
   }
   // 附近能去的台，整台的线路都在冷却里（这一簇刚拒过我们 / 族额度已经用过）。
   // 按线族的意义就是「别再去撞它」：不盲试下一个台，等它歇过来再换过去。
   // ≤8 s 原地转圈，8–45 s 倒计时（允许观众随时自己换），>45 s 直接说结论。
   if(!noHopThisTune&&app.prefs.autoHop&&RollbackFlags.AUTO_RECOVERY){
    val planCool=planFinal?:planHopCached(channel,app.channels.displayChannels)
    if(scheduleWaitRetry(channel,planCool,serial,hopHard))return
   }
   // 用户看到的是「播放源服务器异常（HTTP 503）」这种技术码，但它其实只说明上游
   // 网关这会儿忙。码留在 ZapFail 日志里给排查用，界面上说人话。
   val busy=message.contains("HTTP 5")||message.contains("HTTP 429")
   val noData=message.contains("秒无数据")
   // 走到这里已经没有下一次重试了，再借 softNotice 那句「正在重试」就是在
   // 骗人：观众看到的是冻住的一帧配一句永远不兑现的承诺。宁可说「稍后再试」。
   val reason=when{busy->"源站繁忙，请稍后重试";noData->"线路无响应，请稍后重试";else->message.ifBlank{"该频道暂时无法播放"}}
   val allRoutesTried=failRoutes.size>1&&triedRoutes.containsAll(failRoutes.indices.toList())
   // 整台判死的唯一口径：没有任何一条线路还站着。
   //  - allProvenDead：每一条都已被证实不可播（探测拿到非清单正文、或真的播挂了）；
   //  - allRoutesTried：每一条都真的走过一遍（含按证据跳过）。
   // 只要还有一条不该被判死的兄弟线路在，「所有线路都暂时不可用」就是假话——
   // 观众手动切到某条坏线路时看到的正是这句，而其它线路其实好好的。
   val allProvenDead=failRoutes.indices.all{unusableRoute(it)}
   // 「还有一条线站着」只算真的没试过的：试过一遍的线路（含兄弟出口借来的那条）
   // 再拿它当「别的线路其实好好的」就是假话——观众看到的是「请切换其他线路」，
   // 可其他线路刚刚全都试完了（新疆卫视实测：两条线全死，界面还在让他切）。
   val healthySibling=failRoutes.indices.any{it!=routeIndex&&it !in triedRoutes&&!unusableRoute(it)}
   error=when{
    noHopThisTune->reason
    // 单簇源里「附近一个能去的台都没有」等于整份源都黑了。这时候说「该频道所有
    // 线路均暂不可用」是把源的问题说成台的问题，观众会一个台一个台点过去。
    planFinal?.let{it.tier==HopPlanner.Tier.SEQUENTIAL&&it.channel==null}==true->
     if(planFinal.reason==HopPlanner.Reason.ALL_COOLING)HOP_COOLING_TEXT else MSG_SOURCE_DEAD
    else->routeFailureMessage(routeCount,healthySibling,allProvenDead,allRoutesTried,browsing,searchPaused,reason)
   }
   runCatching{android.util.Log.w(LogTags.STOP,"final ch=${current.number} ${current.name} reason=${if(planFinal?.reason==HopPlanner.Reason.ALL_COOLING)"上游正在冷却，请稍后重试" else reason} text=${error.replace('\n',' ').take(60)} hops=${autoChannelHops}/${softChannelHops} canHop=${AutoRecoveryPolicy.canHop(autoChannelHops,softChannelHops,hopHard,failRoutes.size)} line=${AutoRecoveryPolicy.canHop(autoChannelHops,softChannelHops,hopHard,app.channels.displayChannels.size)} tier=${planFinal?.tier} cause=${planFinal?.reason} skipped=${planFinal?.skipped?.size?:0} avoid=${planFinal?.shortestWaitMs} waits=$hopWaits")}
   return
  }
  retryJob=scope.launch{
   // 网关刚回 429/503 时立刻再打一发，等于把一次 503 变成一个连着一个的 503：
   // 换线也一样会撞在同一个额度上。所以换线前先把冷却熬过去（最多等 1.5 s，
   // 实测恢复 ≤1 s），再换地址。
   val base=if(nextRoute!=null&&routeCount==1)1000L else 300L
   delay(base+if(nextRoute!=null)GatewayCooldown.remainingMs().coerceIn(0L,1500L) else 0L)
   if(closed||serial!=tuneSerial||!foreground)return@launch
   if(offline()||networkLost){waitForNetwork();return@launch}
   // 换线复用播放器实例，只换 MediaSource：重建播放器会把「一次失败」放大成两次网关请求。
   if(nextRoute!=null){runCatching{android.util.Log.i(LogTags.RETRY,"ch=${channel.number} ${channel.name} failover $routeIndex->$nextRoute of $routeCount msg=${message.replace('\n',' ').take(60)}")};attempt(channel,nextRoute,forceReuse=true)}
   else {recoveryBudget.reset();videoFailedRoutes.clear();manualDecoderMode="auto";manualDecoderMime=null;lastVideoFormat=null;val target=nextChannel!!;val index=preferredRoute(target);tuneContacts=0;fallbackUsed=false;roundIndex=0;recovery.reset(index);autoHopNote=AUTO_HOP_NOTE;hopChain=true;attempt(target,index)}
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

 /**
  * 自动换台的候选挑选：按线族（管线簇）过滤，避开刚拒过我们的那一簇。
  *
  * 顺次换台的做法是「下一个台不管属于谁，先请求了再说」，于是紧挨着的几个台
  * 同属一簇时，每个都要先去撞一次已经拒过我们的上游。线族的用处恰恰是：知道
  * A 簇到额度了，就直接去找 B/C 簇的台。
  *
  * [avoid] 只放「刚失败那一条线路的族」+「近几秒新进冷却的族」+「链上已避开的族」，
  * 不放当前台的全部族：多线路台（relay 坏、proxy 好）失败时把两族一起拉黑，第一轮
  * 就永远选不出来，只能一路退到「同族兜底」。
  */
 /** 这个台近期真的出过画（会话内的 lastGood 记录还新）。 */
 private fun playedRecently(channelId:String):Boolean{
  val at=lastGoodAt[channelId]?:return false
  return android.os.SystemClock.elapsedRealtime()-at<=HopQuality.PROVEN_WINDOW_MS
 }
 private fun planHop(from:Channel,ordered:List<Channel>):HopPlanner.Plan{
  val nearby=fallbackCandidates(from,ordered)
  // 拉黑谁：这一跳真正试过的那一族，加上这个台身上「已经被判死」的线路所属族。
  // 后者是坑出来的——快检/预热已经把这个台的线路判了 404，落台时直接判失败，
  // 这时 routeIndex 还是 -1（根本没 attempt 过），只看 routeIndex 就等于谁都没拉黑，
  // 第一跳会原地撞回同一簇里紧挨着的下一个台，白烧一次额度。
  // 只取「已判死」的那几条，不取整台的全部族：多线路台（relay 坏 proxy 好）不能一起拉黑。
  val deadFamilies=current.playbackRoutes
   .filter{com.nexttv.core.data.RouteHealth.status(it)==com.nexttv.core.data.RouteHealth.Status.UNAVAILABLE}
   .map{LineFamily.of(it.url)}
  val failedFamily=current.playbackRoutes.getOrNull(routeIndex)?.let{LineFamily.of(it.url)}
  val avoid=buildSet{
   if(failedFamily!=null)failedFamily.takeIf{it!=LineFamily.OTHER}?.let{add(it)}
   else deadFamilies.filter{it!=LineFamily.OTHER}.forEach{add(it)}
   addAll(FamilyCooldown.recentlyCooled(HOP_AVOID_FRESH_MS))
   addAll(hopAvoid)
  }
  // 真机上「该跳走却跳回同族」这类问题只能靠这一行对账：谁被拉黑、每个候选落在哪族。
  runCatching{android.util.Log.w(LogTags.FAMILY,"hop-plan from=${from.name} route=${routeIndex}/${current.playbackRoutes.size} avoid=$avoid cand="+nearby.joinToString(","){c->c.name+"@"+c.playbackRoutes.map{LineFamily.of(it.url)}.joinToString("+")})}
  return HopPlanner.plan(
   candidates=nearby,
   excluded=exhausted,
   familyOf={ch->ch.playbackRoutes.map{LineFamily.of(it.url)}},
   cooling={f->FamilyCooldown.cooling(f)},
   remaining={f->FamilyCooldown.remainingMs(f)},
   avoid=avoid,
   broad={f->isBroadFamily(f)},
   familyHops={f->hopByFamily[f]?:0},
   perFamilyLimit=HOP_PER_FAMILY,
   // 同一方向上「最近但只剩一条活线」的台让位给稍远一点还稳的台：跳台额度比多走
   // 两个台名贵。这里只看本地已有的线路健康，不发探针。近期真出过画的台再加一档：
   // 那等于「这条线路我们亲眼看它播过」，命中之后连竞速都省了。
   quality={ch->HopQuality.score(
    ch.playbackRoutes.count{com.nexttv.core.data.RouteHealth.isAvailable(it)},
    playedRecently(ch.id))},
   // 冷却的「证据强度」要带出去：Retry-After 说几秒就几秒，正文猜出来的秒数通常
   // 偏保守，等待策略要分档（见 HopWaitPolicy）。
   sourceOf={f->FamilyCooldown.sourceOf(f)},
  )
 }

 /** 一轮失败里会问 planHop 三遍（候选 / 推迟 / 等待），同一次落台只算一遍。 */
 private fun planHopCached(from:Channel,ordered:List<Channel>):HopPlanner.Plan{
  val key="${tuneSerial}:${from.id}:${direction}:${exhausted.size}:${hopByFamily.size}:${ordered.size}"
  hopPlanValue?.let{if(hopPlanKey==key)return it}
  val plan=planHop(from,ordered)
  hopPlanKey=key;hopPlanValue=plan
  return plan
 }

 /**
  * 真的跳走了，就记一笔：这一族本次自救已经用过（[HOP_PER_FAMILY] 用完不再去），
  * 并且不要在一个链里回头再碰它。
  */
 private fun rememberHopFamily(){
  val family=current.playbackRoutes.getOrNull(routeIndex)?.let{LineFamily.of(it.url)}?:return
  if(family==LineFamily.OTHER)return
  hopAvoid+=family
  hopByFamily[family]=(hopByFamily[family]?:0)+1
  hopPlanKey=null;hopPlanValue=null
 }

 /**
  * 这一族是不是「大得没有信息量」：占了全源一半以上，**而且这些台基本只有它一条出口**。
  *
  * 结构层在有些源上分不出信息（整份订阅都挂在同一个共用段下），那一族等于全源。
  * 这种族按族过滤只会一扣冷却就全源陪跑，所以整档退化成顺序跳台。
  *
  * 只看占比会误判：央视频、咪咕这类大族可能覆盖过半频道，但每台还挂着卫视/其他
  * 出口，按族过滤恰恰是有用的（换成另一族真能救）。所以再加一维——只有当这些台
  * 平均线路数接近 1 时，才认为「这一族就是全部家当」。
  */
 private fun isBroadFamily(family:String):Boolean{
  val prefix=family.substringAfter(':',family)
  val size=com.nexttv.core.data.RouteTopology.sizeOf(prefix)
  val total=com.nexttv.core.data.RouteTopology.total()
  if(size<=0||total<=0)return false
  if(size*100L/total<BROAD_FAMILY_SHARE_PERCENT)return false
  val channels=app.channels.displayChannels
  var hits=0;var routes=0
  for(c in channels){
   if(c.playbackRoutes.none{com.nexttv.core.data.RouteTopology.prefix(it.url)==prefix})continue
   hits++;routes+=c.playbackRoutes.size
  }
  if(hits==0)return true
  // 平均每条还不到 1.5 条出口 → 这些台就是靠这一族活着，族过滤没信息量。
  return routes*2<=hits*3
 }

 /**
  * 「附近暂时没得挑」时排队等一次。
  *
  * ≤8 s 原地转圈（观众还在加载的心理区里），8–45 s 给倒计时并允许观众随时自己
  * 换台，>45 s 不排定时器（那就不是等待，是骗人）。返回 true 表示已经排上队，
  * 调用方不要再落到终态文案。
  */
 private fun scheduleWaitRetry(channel:Channel,plan:HopPlanner.Plan,serial:Int,hard:Boolean):Boolean{
  if(plan.channel!=null)return false
  // 同一次失败可能在两条路径上各报一遍（播放器 onPlayerError + 解析异常），实测
  // 0.6 s 内排了两次一模一样的等待：日志里两条 wait、倒计时被重置重来、等待被白
  // 拉长。同一个原因已经排上队就直接认，不再重复计时。
  val decision=HopWaitPolicy.decide(plan.reason,plan.shortestWaitMs,hopWaits,plan.shortestWaitSource)
  if(!decision.scheduled)return false
  val ordered=app.channels.displayChannels
  // 等待不占跳台名额：冷却/族额度耗尽时我们并没有「一路往前试台」，而是停在原地
  // 等上游恢复。软额度（1 次）已经用掉不该阻止这次等待——它一次落台最多发生一次
  // （HopWaitPolicy 的 MAX_AUTO_RETRIES=1），真正的闸门是硬额度。
  // 真机踩到过：429 第一次软跳之后全族冷却，canHop 立刻变 false，倒计时方案从来没机会跑，
  // 观众直接吃到「源站繁忙，请稍后重试」。
  val hardLeft=autoChannelHops.coerceAtLeast(0)<AutoRecoveryPolicy.channelHopLimit(ordered.size)
  if(!hardLeft&&!AutoRecoveryPolicy.canHop(autoChannelHops,softChannelHops,hard,ordered.size))return false
  hopWaits++
  waitReason=plan.reason
  countdownJob?.cancel()
  val logKey="${plan.reason}/${decision.mode}/${decision.waitMs}"
  val nowWait=android.os.SystemClock.elapsedRealtime()
  if(logKey!=waitLogKey||nowWait-waitLogAt>1_500L){
   waitLogKey=logKey;waitLogAt=nowWait
   runCatching{android.util.Log.w(LogTags.HOP,"wait ch=${channel.number} ${channel.name} mode=${decision.mode} wait=${decision.waitMs}ms reason=${plan.reason} tier=${plan.tier} retry=$hopWaits skipped=${plan.skipped.size}")}
  }
  if(decision.mode==HopWaitPolicy.Mode.QUICK){
   // 加载态而不是错误态：8 秒内的等待不该先给观众一个「坏了」的结论。
   error="";loading=true
  }else{
   // 首屏文案和逐秒递减必须用同一个取整口径，否则会出现「日志等 30 秒、界面
   // 显示 20 秒」这种自相矛盾（真机踩过）。统一向上取整。
   error=HopWaitPolicy.countdownText(plan.reason,((decision.waitMs+999L)/1000L).toInt())
   countdownJob=scope.launch{
    var left=decision.waitMs
    while(left>0L&&!closed&&serial==tuneSerial&&foreground&&waitReason==plan.reason){
     delay(1_000L);left-=1_000L
     if(left<=0L)break
     if(waitReason==plan.reason)error=HopWaitPolicy.countdownText(plan.reason,((left+999L)/1000L).toInt())
    }
   }
  }
  retryJob?.cancel()
  retryJob=scope.launch{
   delay(decision.waitMs)
   // 观众这期间自己换了台/换了线路/退了前台，这次等待就作废——不能在别人的
   // 落台上补跳一下。
   if(closed||serial!=tuneSerial||!foreground||!app.prefs.autoHop||waitReason!=plan.reason){
    runCatching{android.util.Log.w(LogTags.HOP,"wait-skip ch=${channel.number} ${channel.name} closed=$closed serial=$serial/$tuneSerial fg=$foreground hop=${app.prefs.autoHop}")}
    return@launch
   }
   waitReason=null;countdownJob?.cancel()
   // 整源只有一家上游、而这一族正在冷却：等完了不能「换一个同样在冷却的台」。
   // 那样既烧掉一次跳台额度，又只是把同一个倒计时原样重来一遍——真机上是
   // 忙甲→忙乙→忙丙→忙甲 每隔 12 秒跳一次，永远不给结论。等的是这一族歇过来，
   // 那就重试当前这一条线：不占跳台额度，也不算「跳过一个台」。
   if(plan.tier==HopPlanner.Tier.SEQUENTIAL&&plan.reason==HopPlanner.Reason.ALL_COOLING){
    runCatching{android.util.Log.w(LogTags.HOP,"wait-same ch=${channel.number} ${channel.name} route=${routeIndex+1}/${channel.playbackRoutes.size} hops=$autoChannelHops/$softChannelHops")}
    error="";loading=true;ready=false;recovering=false
    tuneContacts=0;fallbackUsed=false;roundIndex=0;recovery.reset(routeIndex)
    attempt(channel,routeIndex,forceReuse=true)
    return@launch
   }
   if(autoChannelHops.coerceAtLeast(0)>=AutoRecoveryPolicy.channelHopLimit(app.channels.displayChannels.size)){
    error=if(plan.tier==HopPlanner.Tier.SEQUENTIAL)MSG_SOURCE_DEAD else MSG_ALL_ROUTES_DEAD
    return@launch
   }
   // 等过了「额度归还窗口」，按族计数也该重新起算：否则一个两簇源在各自用掉一次
   // 之后就永远被自己的记账拦住，而硬额度还剩 6 次。
   hopByFamily.clear()
   hopPlanKey=null
   val next=planHopCached(channel,app.channels.displayChannels).channel
   if(next==null){
    runCatching{android.util.Log.w(LogTags.HOP,"wait-none ch=${channel.number} ${channel.name}")}
    error=if(plan.tier==HopPlanner.Tier.SEQUENTIAL)MSG_SOURCE_DEAD else MSG_ALL_ROUTES_DEAD
    return@launch
   }
   exhausted+=channel.id
   if(hard)autoChannelHops++ else softChannelHops++
   runCatching{android.util.Log.w(LogTags.HOP,"wait-now ch=${channel.number} ${channel.name} -> ${next.number} ${next.name} hops=$autoChannelHops/$softChannelHops")}
   val index=preferredRoute(next);tuneContacts=0;fallbackUsed=false;roundIndex=0;recovery.reset(index);autoHopNote=AUTO_HOP_NOTE;hopChain=true;error=""
   attempt(next,index)
  }
  return true
 }
 /**
  * 观众自己动了：还在倒计时的自动跳台作废，停在当前台。
  *
  * 倒计时期间不锁界面是刻意的（不该拿一个 20 秒的等待扣住遥控器），所以这里要
  * 主动作废：倒计时和重试两个协程都以 [waitReason] 为凭据，清掉它两边都会退出。
  * 界面上的「X 秒后自动切换」也一并收掉，免得留一句不会再兑现的承诺。
  */
 private fun cancelAutoWait(){
  if(waitReason==null)return
  runCatching{android.util.Log.w(LogTags.HOP,"wait-cancel viewer serial=$tuneSerial reason=$waitReason")}
  waitReason=null
  countdownJob?.cancel()
  retryJob?.cancel()
  if(error.contains("秒后"))error=""
 }
 /** 触摸手势、外部回调等入口：同样只更新预览，停止后统一落台。 */
 fun zap(delta:Int) {
  zapScroll(delta)
 }
 /**
  * A118：按住方向键或快速连按只滚信息栏的台名/编号，不换流、不拉流。
  *
  * 只有输入停止（静默 [ZapBurstPolicy.BURST_HOLD_MILLIS]）后才由
  * [scheduleZapSettle] 落台起播；长按松手时由 [zapCommitNow] 立即落台。
  * 这样中间跳台不会反复触碰网关，避免触发上游限流。
  */
 fun zapScroll(delta:Int){
  if(closed||delta==0)return
  val channels=app.channels.displayChannels
  if(channels.isEmpty())return
  direction=if(delta<0)-1 else 1
  intentionalPick=false
  /** 观众一按方向键，自动跳台链就让位给观众：不再替他继续往前跳。 */
  hopChain=false
  // 倒计时也不该锁住观众：键一响，那一笔自动跳台就作废。
  cancelAutoWait()
  val now=android.os.SystemClock.elapsedRealtime()
  lastManualZapAt=now
  // 锚点只在“真的停了 600ms”之后才落定：按住期间不断累加，不会因为中途某一跳
  // 碰巧出画就把锚点挪到那一台。
  val sinceLast=if(lastBurstPressAt==0L)Long.MAX_VALUE else now-lastBurstPressAt
  lastBurstGapMs=if(sinceLast==Long.MAX_VALUE)-1L else sinceLast
  if(ZapBurstPolicy.startsNewBurst(burstAnchor!=null,rendered,sinceLast))beginBurst()
  lastBurstPressAt=now
  burstPresses++
  // A120：不再只走到 8 步就停——上限按当前频道表的长度算。
  val reachable=channels.size.coerceAtLeast(1)
  burstSteps=(burstSteps+delta).coerceIn(-reachable,reachable)
  zapPreview=burstTarget()?:zapPreview
  scheduleZapSettle()
 }
 /** 快速点按/连按停止后，等静默窗口结束再落台；窗口内继续按键只滚预览。 */
 fun zapCommit(){
  if(zapPreview==null)return
  scheduleZapSettle()
 }
 /** 长按滚动松手：输入已经停止，立即落台起播（不再额外等静默窗口）。 */
 fun zapCommitNow(){
  if(zapPreview==null)return
  burstSettleJob?.cancel();burstSettleJob=null
  if(closed||!foreground){zapPreview=null;return}
  applyBurst()
 }
 /** 频道列表里点中某个频道：同样只保留最新目标，快速划过列表不会为每一行换台。 */
 fun zapTo(channel:Channel){
  if(closed)return
  direction=1
  intentionalPick=true
  cancelAutoWait()
  lastManualZapAt=android.os.SystemClock.elapsedRealtime()
  cancelZapBurst()
  // A drawer row change that lands while the previous row is still preparing is
  // the same situation as a burst retarget: nothing of it is on screen yet, so
  // the in-flight player can just be handed the new source.
  retargetInFlight=!rendered
  if(channel.id!=current.id)tuneChannel(channel)
 }
 private fun beginBurst(){burstAnchor=current;burstSteps=0;burstPresses=0}
 /** 这一串连按此刻会落到哪一台（不改任何播放状态）。 */
 private fun burstTarget():Channel?{
  val anchor=burstAnchor?:return null
  if(burstSteps==0)return anchor
  val dir=if(burstSteps>0)1 else -1
  return ZapBurstPolicy.target(
   from=anchor,
   direction=dir,
   steps=kotlin.math.abs(burstSteps),
   all=app.channels.channels,
   ordered=app.channels.displayChannels,
   blocked={false},
  )
 }
 /**
  * 输入静默兜底：快速连按期间每次按键都会重置计时器；一直收不到 UP 的遥控器
  * 也会在静默窗口后自动落台，不会停在“只滚不播”的状态。
  */
 private fun scheduleZapSettle(){
  burstSettleJob?.cancel()
  burstSettleJob=scope.launch{
   delay(ZapBurstPolicy.BURST_HOLD_MILLIS)
   if(closed||!foreground){zapPreview=null;return@launch}
   if(zapPreview!=null)applyBurst()
  }
 }
 private fun applyBurst(){
  val anchor=burstAnchor?:return
  val steps=burstSteps
  // burstTarget() 依赖 anchor/steps，必须在清空前先算好最终目标。
  val target=if(steps==0)anchor else burstTarget()
  // 落台后结束这一串：下一次按键从新落下的台重新起锚。
  burstAnchor=null;burstSteps=0;burstPresses=0
  // 这里**不能**先 zapPreview=null 再换台。清掉那一刻信息栏读的是 engine.current，
  // 而 current 要等到 attempt() 才换成新台——中间隔着 0.7 秒的事前竞速窗口
  // （CCTV5 有两条线路，必然走竞速），观众看到的就是
  // 「CCTV5+ → CCTV5 → CCTV5+」的横跳（2026-12-20 电视实测）。
  // 改成把预览挂在目标台上，交给 attempt() 真正接管 current 时再清。
  // Net zero: the presses cancelled out. Tune back to the anchor instead of
  // leaving the picture on the last intermediate hop, which is what made an
  // even DOWN/UP sequence drift one channel away from where it started.
  if(steps==0){
   if(current.id!=anchor.id){retargetInFlight=true;zapPreview=anchor;tuneChannel(anchor)}
   else zapPreview=null
   return
  }
  target?:return
  if(target.id==current.id){zapPreview=null;return}
  retargetInFlight=true
  zapPreview=target
  tuneChannel(target)
 }
 private fun cancelZapBurst(){
  burstSettleJob?.cancel()
  burstAnchor=null
  burstSteps=0
  burstPresses=0
  zapPreview=null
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
 /**
  * 让路：换台、离开前台、网关 429/503 时主动中止预热。
  *
  * 只靠循环里 tick 检查 stillCurrent 是被动退出——在途那一次接触会一直跑到超时
  * 才撒手，而这几十毫秒到两秒恰好是换台起播最敏感的窗口。warm() 里的请求都跑在
  * warmJob 的子协程里，取消 warmJob 就连带取消在途的 select/await，finally 把
  * 占位的池条目丢掉，连接随即关闭。
  */
 private fun yieldWarm(reason:String){
  val job=warmJob?:return
  if(!job.isActive)return
  job.cancel()
  warmJob=null
  // release 会按 proguard 规则剥掉 Log.i（-assumenosideeffects），这条诊断必须用 w 才能留到线上。
  runCatching{android.util.Log.w(LogTags.YIELD,"reason=$reason ch=${current.number} ${current.name}")}
 }
 private suspend fun warm(){
  // warmSlots==0（预热关闭 / 4K 尚未稳定）一律不启动。warm() 有多个触发点
  // （首帧、READY、切台完成、改设置），只在触发点判断必漏，统一收口在这里。
  if(warmSlotCount==0)return
  // 4K 只做清单层（第 2 层），不做真播层（第 3 层）：超高清一路就吃掉大半带宽，
  // 再真播邻居等于跟自己抢。普通分辨率走完整三层。
  val serial=tuneSerial
  val direction=zapDirections.dominantDirection(direction)
  // 已经在出画、就在观众眼前播着的时候，邻台只取清单、不抓开头分片：
  // 抓分片要和这一路直播抢带宽和 CPU（实测 1080p 在播时 NextTV-media 线程吃到 36%，
  // ExoPlayer 的 Loader 只有 52%，直接表现为掉帧）。清单层已经省掉 DNS/TLS/解析，
  // 起播加速的大部分还在，抢带宽的那部分去掉。
  preloader.warm(current.id,direction,shallowOnly=uhd){
   // warmSlotCount 也进条件：4K 一旦确认（uhdSettling=true）循环必须当场退出，
   // 否则它会带着普通分辨率的节奏继续给邻台发预热。
   warmSlotCount>0&&serial==tuneSerial&&!closed&&foreground&&replay==null&&!offline()&&!loading&&!recovering
  }
 }
 /** 诊断口径：4K 在播时只保留清单层。 */
 internal val deepWarmLabel get():String=if(uhd)"manifest" else "deep"
 data class DecoderChoice(val id:String,val label:String,val detail:String,val enabled:Boolean=true)
 val selectedDecoderId get()=manualDecoderMode
 /**
  * A115：弹窗里「焦点落在实际在用的那一项」。
  *
  * 自动选择已经不再作为可见选项，所以手没动过（manualDecoderMode=="auto"）时，
  * 要按这一轮真正吃的解码路径给焦点：真的落了软解就停在「软件解码」，否则「硬件解码」。
  */
 val actualDecoderId get()=when(manualDecoderMode){
  "software"->"software"
  "hardware"->"hardware"
  else->if(softwareVideoDecoder)"software" else "hardware"
 }
 private fun modePreferences()=DecoderPreferences(videoHardwareOnly=manualDecoderMode=="hardware",videoSoftwareMime=manualDecoderMime.takeIf{manualDecoderMode=="software"})
 fun decoderChoices()=videoDecoderChoices(context,player.videoFormat?:lastVideoFormat,resources.memoryClass,onEmulator)
 /** A115：不再提供「自动」项；这句说明用于弹窗顶部解释默认口径。 */
 val decoderAutomaticDescription get()="默认优先用电视芯片硬解，4K 只在手动选择时才会走软解"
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
  if(!value){val pendingRetune=retuneJob?.isActive==true;retuneJob?.cancel();stableJob?.cancel();resumeMain=if(pendingRetune||waitingForNetwork)requestedAutoplay else player.playWhenReady;if(!pendingRetune&&replay!=null&&player.currentPosition>0)resumePosition=player.currentPosition;if(LaunchPolicy.resetOnReturn(context))player.stop()else player.pause();prepareJob?.cancel();retryJob?.cancel();recovering=false;clearWarm();yieldWarm("background");timeoutJob?.cancel()}
  else if(waitingForNetwork)resumeAfterNetworkWait()
  else{recoveryBudget.reset();if(player.playbackState==Player.STATE_IDLE||player.playerError!=null||(!ready&&!rendered)){pendingPosition=if(replay!=null)resumePosition else null;attempt(current,routeIndex,resumeMain)}else if(resumeMain){player.play();if(!ready)watch(tuneSerial);warmJob=scope.launch{delay(150);warm()}}}
 }
 fun release(){retuneJob?.cancel();network.unregister(networkCallback);stableJob?.cancel();uhdSettleJob?.cancel();if(active===this){active=null;app.channels.onChannelsChanged=null};closed=true;rateJob?.cancel();loadingJob?.cancel();timeoutJob?.cancel();prepareJob?.cancel();warmJob?.cancel();raceJob?.cancel();RouteRacer.cancelActiveProbes();retryJob?.cancel();activePlayer?.release();clearWarm();preloadPool.release()}
}
