// SPDX-License-Identifier: GPL-3.0-only
// Next TV — player controls (Compose for TV).
@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class,androidx.tv.material3.ExperimentalTvMaterial3Api::class, androidx.compose.ui.ExperimentalComposeUiApi::class)
@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
package com.nexttv.core.tv

import android.media.AudioManager
import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.input.pointer.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.focus.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.key.*
import androidx.compose.ui.platform.*
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.tv.material3.Text
import com.nexttv.core.App
import com.nexttv.core.data.Channel
import com.nexttv.core.data.programmeProgress
import com.nexttv.core.data.playbackFraction
import com.nexttv.core.ui.Ui
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import kotlin.math.roundToInt

private const val EXIT_NOTICE="再按一次退出播放"
/**
 * Double-tap window for OK in replay. The first press arms a deferred pause;
 * a second press inside this window cancels it and opens the side panel, so the
 * picture is never paused for a double-click that was meant to open the list.
 */
private const val OK_DOUBLE_TAP_MILLIS=350L
/**
 * 暂停态只有一枚胶囊、一句文案，直播与回放共用。
 *
 * 复用原来那块「已暂停」胶囊本身：同字号（body）、同内边距（18/12）、同底部偏移，
 * 因此与「继续播放」胶囊高度完全一致——不是另造一枚小一号的胶囊。
 * 唯一的区别是它不随 1.8 s 计时消失，只要还在暂停就一直在。
 */
private const val PAUSE_PILL_TEXT="已暂停"
internal fun playbackErrorTitle(message:String)=message.lineSequence().firstOrNull{it.isNotBlank()}?.trim().orEmpty()
private val ASPECT_NAMES=mapOf(
 ASPECT_ORIGINAL to "原始",
 ASPECT_FILL to "填充",
 ASPECT_CROP to "裁剪",
 ASPECT_4_3 to "4:3",
 ASPECT_16_9 to "16:9",
 ASPECT_2_35 to "2.35:1"
)
internal fun aspectName(mode:Int)=ASPECT_NAMES[mode.coerceIn(0,ASPECT_MAX)] ?: "原始"
private fun aspectSummary(mode:Int)=aspectName(mode)

@Composable fun PlayerScreen(initial:Channel,onClose:(Channel)->Unit,onHome:((Channel)->Unit)?=null,onLaunchReady:(()->Unit)?=null){
 val context=LocalContext.current;val scope=rememberCoroutineScope();val app=App.get()
 val engine=remember{PlaybackSession(context,initial,scope,app.prefs.playerAspect)}
 val keepFramePref=app.prefs.keepLastFrame
 // 换台保留画面必须与分辨率/解码方式无关：4K 软解、模拟器此前都会把开关
 // 强制关掉，于是同一台设备上 720P/1080P 保留、4K 却黑一下。双层交接本身
 // 不依赖分辨率，保留用户开关；是否为 4K 走 SurfaceView 由 forceSurface 决定。
 val emulator=remember{LaunchPolicy.isEmulator()}
 val keepFrame=keepFramePref
 // A launch straight into playback must not keep the splash cover waiting for
 // the first frame: show the player shell and its connecting/error card at once.
 if(onLaunchReady!=null)SideEffect(onLaunchReady)
 androidx.activity.compose.ReportDrawnWhen{engine.rendered}
 val retained=remember{RetainedVideoFrame()}
 var previousSurface by remember{mutableStateOf(false)}
 // 换台那一刻旧 video layer 到底有没有帧。卡是否需要盖上去只看这个 + 位图，
 // 不使用 previousSurface 单独判断：一次失败的落台也会留下一个空层。
 var priorPictureAtTune by remember{mutableStateOf(false)}
 // 台标卡兜底（所有档位通用）。开启「换台保留画面」后，只要这一跳确实没画面了
 // 就盖台标卡：旧层本来就没帧 → 立刻盖；旧解码器被提前放掉（4K↔4K）→ 等
 // 320 ms 让冻结帧先撑一会儿再盖；旧播放器只是 pause 的换台帧会一直在，
 // 只在 2 s 后仍不出画时才盖（极端卡顿的最后一道保险）。
 // 判据与时长见 VideoTransition.tuneCardTrustMs。
 var cardFallback by remember{mutableStateOf(false)}
 val frameOpacity=remember{androidx.compose.animation.core.Animatable(1f)}
 val revealOpacity=remember{androidx.compose.animation.core.Animatable(1f)}
 DisposableEffect(engine,context){val activity=context as TvActivity;activity.videoFrameDiagnostics={retained.diagnostics().put("visible",retained.bitmap!=null&&keepFrame).put("opacity",frameOpacity.value).put("captureVersion",retained.captureVersion).put("surfaceHasFrame",engine.surfaceHasFrame).put("previousSurface",previousSurface).put("previousUhd",engine.previousUhd).put("outgoingUhd",engine.outgoingUhd).put("priorPicture",priorPictureAtTune).put("coverCard",videoTransitionNeedsCard(keepFrame,retained.bitmap!=null||(previousSurface&&priorPictureAtTune),engine.surfaceHasFrame)&&revealOpacity.value>.01f)};onDispose{activity.videoFrameDiagnostics=null}}
 // Only install the retain gate when keep-frame is active. A non-null
 // beforeRetune forces every zap through an async retune job; with keepFrame
 // off (emulator) that raced continuous channel changes into a black surface.
 DisposableEffect(engine,keepFrame){
  if(keepFrame){
   engine.beforeRetune={
    // 「屏上有没有画面」要按保留层算，不能只看 surfaceHasFrame：上一次换台
    // 失败后这个记账位已被清零，但旧画面其实还在保留层上。
    priorPictureAtTune=engine.onScreenPicture
    if(engine.onScreenPicture){
     // 4K 8bit：dataspace 不变（全程 BT.709），合成器不会清层，旧 SurfaceView
     // 上的最后一帧能一直顶到新首帧，不需要位图。
     // 4K 10bit（HLG / HDR10）：换台时显示管线要从 BT.709 切到 BT.2020+HLG，
     // 那一帧会被清空，而新首帧还要 500~800 ms —— 这就是「闪一下黑」。
     // 这一类必须提前抓一张 HDR 位图（F16 目标 + 源色彩空间）当遮罩。
     val hdrTransfer=engine.previousHdrTransfer
     // 4K 一律先按 8bit 试拷：SDR 的 4K 拷得到（与 1080p 同款硬切），10bit 会返回
     // 纯黑，这时自动回退到 BT.2020/HLG 的 F16 目标再拷一次。
     val hdrFallback=if(engine.previousUhd&&hdrTransfer==0)TRANSFER_HLG else 0
     // 以前只在「上一台是 4K」时才抓遮罩，于是 720P/1080P(SDR) → 4K 10bit(HLG)
     // 这一路完全没有遮罩：面板从 BT.709 切到 BT.2020/HLG 时合成器清层，新首帧
     // 又还没到，用户看到的就是「有上一台画面 → 闪一下黑 → 出新台」。
     // SDR 拷贝只要 10~14 ms，直接每次都抓，换来 4K 方向也有遮罩。
     //
     // 这里绝不等待 PixelCopy 完成（原来等 400 ms）：换台会因此晚 0~400 ms 才
     // 开始建播放器，而且等待期间 UI 会把旧播放器绑到新层上。双槽保留层本身
     // 就是主画面源，位图只是非 4K 路径的兜底，异步完成即可。
     retained.capture(replace=true,hdrTransfer=hdrTransfer,hdrFallback=hdrFallback,gen=engine.tuneSerial){!engine.rendered&&keepFrame}
     frameOpacity.snapTo(1f)
    }
   }
  }else{
   engine.beforeRetune=null
   retained.clear()
  }
  onDispose{engine.beforeRetune=null}
 }
 DisposableEffect(retained){onDispose{retained.dispose()}}
 // 4K 10bit（HLG/HDR10）的「闪一下黑」根因是显示管线换 dataspace 时合成器清层。
 // 光靠「首帧之后再多盖 350 ms」是在赌面板什么时候切完；这里改成在首帧之前就
 // 把窗口的 colorMode 提到 HDR，让面板的模式切换提前发生在遮罩下面，
 // 首帧一到就是新模式下的稳定画面。目标不是 HDR 时，等新台出画后再退回默认模式，
 // 避免退回那一下又把旧画面清掉。
 var appliedColorMode by remember{mutableStateOf(-1)}
 LaunchedEffect(engine.targetHdrHint,engine.rendered,engine.tuneSerial){
  val activity=context as? TvActivity?:return@LaunchedEffect
  val hdr=engine.targetHdrHint>0
  if(!hdr&&!engine.rendered)return@LaunchedEffect
  val want=if(hdr)android.content.pm.ActivityInfo.COLOR_MODE_HDR else android.content.pm.ActivityInfo.COLOR_MODE_DEFAULT
  if(appliedColorMode!=want){
   appliedColorMode=want
   android.util.Log.w("NextTVSwitch","window colorMode=$want hdr=$hdr rendered=${engine.rendered}")
   runCatching{activity.window.colorMode=want}
  }
 }
 LaunchedEffect(engine.tuneSerial,engine.rendered,keepFrame,app.prefs.reduceMotion){
  val fadeSerial=engine.tuneSerial
  if(!engine.rendered){revealOpacity.snapTo(1f);if(!keepFrame)retained.clear()}
  else{
   withFrameNanos{};withFrameNanos{}
   // 保留帧还在时，多盖住新流开头约 3 帧（~50 ms）再揭幕：硬解吐出的第一个
   // 输出帧在部分机型（qcom hevc / TV 上的 MT5879）是脏的，露出来就是一块块
   // 花屏，到下一个 IDR 才自愈。旧画面此时是全屏不透明位图，正好可以当遮罩，
   // 代价只有 50 ms，且只在有保留帧时发生。
   // HDR 走的是 F16 位图 + 面板切 HDR 模式（约 100~300 ms），遮罩要盖到新模式
   // 稳定之后，否则中间仍会闪一帧黑。落台目标是 HDR 时实测面板 HAL 在首帧之后
   // 约 300 ms 才完成 `trans_to_hlg_mode`，所以这里按目标色域决定遮罩时长。
   if(retained.bitmap!=null&&keepFrame){
    val holdMs=when{
     // 窗口已在首帧之前切到 HDR（见上面的 LaunchedEffect），面板切换落在遮罩下，
     // 这里只需要盖住「硬解第一帧偏脏」的那几帧，不再赌 350 ms。
     engine.targetHdrHint>0->160L
     retained.hdrFrame->120L
     else->48L
    }
    delay(holdMs)
   }
   if(app.prefs.reduceMotion){frameOpacity.snapTo(0f);revealOpacity.snapTo(0f)}
   else coroutineScope{
    // 保留位图必须硬切，不能淡出：
    // 旧实现 180 ms 把「上一台的一帧」叠在新画面之上渐隐，人眼看到的是两张
    // 图重影（用户口径的「起播花屏」），而且这一段里新画面本身是干净的。
    // 现在等两帧确保新画面已在屏，然后同一帧撤掉旧图 —— 观感是干净的硬切。
    launch{frameOpacity.snapTo(0f)}
    launch{revealOpacity.animateTo(0f,androidx.compose.animation.core.tween(140,easing=androidx.compose.animation.core.LinearOutSlowInEasing))}
   }
   if(engine.rendered&&engine.tuneSerial==fadeSerial)retained.clear()
  }
 }
 // 台标卡兜底的计时：换台后先给旧画面一段可信时间，过了这段还没出画就盖卡。
 // 不把 rendered 放进 key —— 出画时让卡跟着 revealOpacity 一起淡出，而不是
 // 在 rendered 的那一帧硬切消失（硬切会看到「卡 → 新画面」跳一下）。
 LaunchedEffect(engine.tuneSerial,keepFrame,priorPictureAtTune){
  val serial=engine.tuneSerial
  cardFallback=false
  if(!keepFrame||engine.rendered)return@LaunchedEffect
  val trustMs=tuneCardTrustMs(priorPictureAtTune,engine.retainedDecoderReleased)
  if(trustMs>0)delay(trustMs)
  // 计时期间出画（或已经切到下一跳）就不要盖了。
  if(!engine.rendered&&engine.tuneSerial==serial)cardFallback=true
 }
 val digitCapacity=remember(app.channels.revision,app.channels.displayRevision,app.prefs.hideUnavailableRoutes){channelDigitCapacity(app.channels.displayChannels.maxOfOrNull{it.number}?:0)}
 val browserController=remember{BrowserController()}
 val root=remember{FocusRequester()};val actionFocus=remember{FocusRequester()}
 var bars by remember{mutableStateOf(true)};var actionsVisible by remember{mutableStateOf(false)};var side by remember{mutableStateOf(false)}
 var actionFocused by remember{mutableStateOf(false)};var group by remember(engine.current.id,engine.current.group){mutableStateOf<String?>(engine.current.group.takeIf{it.isNotBlank()})}
 var actionFocusPending by remember{mutableStateOf(false)}
 var dialog by remember{mutableStateOf("")};var notice by remember{mutableStateOf("")};var digits by remember{mutableStateOf("")}
 var hudTick by remember{mutableLongStateOf(System.currentTimeMillis())};var deadline by remember{mutableLongStateOf(System.currentTimeMillis()+InteractionStyle.infoMillis)}
 var requestActions by remember{mutableIntStateOf(0)};var sideGeneration by remember{mutableIntStateOf(0)};var digitGeneration by remember{mutableIntStateOf(0)}
 var exitNoticeEpoch by remember{mutableIntStateOf(0)}
 var seekFeedback by remember{mutableStateOf<ReplaySeekFeedback?>(null)}
 var seekEpoch by remember{mutableIntStateOf(0)}
 var bottomPanelHeight by remember{mutableIntStateOf(0)}
 val touchDragOrigin = remember(engine.current.id, engine.replay?.start) { longArrayOf(0L) }
 fun seek(delta:Long,multiplier:Int=1,chain:Boolean=false){
  val replay=engine.replay?:return
  val duration=engine.player.duration.takeIf{it>0}?:((replay.stop-replay.start).coerceAtLeast(1))
  val previous=seekFeedback
  val position=if(chain&&previous!=null&&(previous.delta>0)==(delta>0))previous.target else engine.player.currentPosition
  val target=replaySeekTarget(position,delta,duration)
  val effective=target-position
  if(effective==0L){notice=if(delta<0)"已到节目开头"else"已到节目结尾";return}
  val accumulated=if(previous!=null&&(previous.delta>0)==(delta>0))previous.delta+effective else effective
  engine.seekReplay(target);seekFeedback=ReplaySeekFeedback(target,duration,accumulated,multiplier);seekEpoch++
  if(!actionsVisible){bars=false;side=false;runCatching{root.requestFocus()}}
 }
 val replayHold=remember(engine.current.id,engine.replay?.start){longArrayOf(0L,0L,0L)}
 fun seekStep(direction:Int,repeated:Boolean){
  val now=android.os.SystemClock.elapsedRealtime()
  if(!repeated||replayHold[0]!=direction.toLong()){
   replayHold[0]=direction.toLong();replayHold[1]=now;replayHold[2]=now
   seek(direction*REPLAY_SEEK_STEP_MS,1)
   return
  }
  if(now-replayHold[2]<REPLAY_SEEK_HOLD_INTERVAL_MS)return
  val multiplier=replayHoldMultiplier(now-replayHold[1])
  replayHold[2]=now
  seek(direction*REPLAY_SEEK_STEP_MS*multiplier,multiplier,true)
 }
 LaunchedEffect(seekEpoch){if(seekFeedback!=null){delay(2200);seekFeedback=null}}
 LaunchedEffect(engine.current.id,engine.replay?.start){seekFeedback=null}

 val exitGate=remember{ExitConfirmation()}
 var selectedProgram by remember{mutableStateOf<com.nexttv.core.data.Program?>(null)}
 var consumeOkUp by remember{mutableStateOf(false)}
 var longOk by remember{mutableStateOf(false)}
 // Single OK toggles pause immediately; a second OK inside the window reverses the
 // toggle and opens the channel list, so double-click leaves playback as it was.
 var okTapAt by remember{mutableLongStateOf(0L)}
 /**
  * Deferred single-press pause for replay.
  *
  * The old handler paused on the first OK and un-paused on the second, so a
  * double-click "open the channel list" showed a pause/resume flicker first.
  * Now the first press only arms this job for one double-tap window: a second
  * press cancels it and opens the side panel with the picture never touched.
  */
 var pauseJob by remember{mutableStateOf<Job?>(null)}
 fun cancelPendingDigits(){digits="";digitGeneration++}
 fun showBars(focus:Boolean=false,deferActionFocus:Boolean=false){cancelPendingDigits();side=false;bars=true;actionsVisible=focus;if(focus){consumeOkUp=false;longOk=false;okTapAt=0L;if(deferActionFocus){actionFocusPending=true}else{actionFocusPending=false;requestActions++}}else actionFocusPending=false;deadline=System.currentTimeMillis()+if(focus)InteractionStyle.actionsMillis else InteractionStyle.infoMillis}
 fun hideBars(){bars=false;actionsVisible=false;actionFocused=false;actionFocusPending=false;runCatching{root.requestFocus()}}
 /**
  * 长按换台时把信息栏「续命」：每一次换台键都算一次交互，5 s 计时从最后一个键
  * 重新开始。此前按键分支完全不碰 bars/deadline，长按超过 5 s 信息栏整块消失，
  * 循环滚动的频道就只剩黑屏可看。这里只延长同一个信息栏的寿命（内容本来就是
  * zapTarget），不新增第二块卡片，因此不会出现两块 UI 交替。
  */
 fun holdInformation(){if(actionsVisible)return;bars=true;deadline=System.currentTimeMillis()+InteractionStyle.infoMillis}
 fun openSide(){cancelPendingDigits();browserController.move=null;browserController.pending=0;bars=false;actionsVisible=false;actionFocused=false;actionFocusPending=false;group=engine.current.groupName;sideGeneration++;side=true}
 fun perform(action:String){cancelPendingDigits();when(action){
  "选台"->openSide()
  "线路"->dialog="线路选择"
  "解码"->dialog="解码选择"
  "详情"->{
   bars=false;actionsVisible=false;actionFocused=false;notice="";seekFeedback=null
   dialog="播放详情"
  }
  "音轨"->if(engine.audioChoices().isEmpty())notice="暂无可选音轨"else dialog="音轨选择"
  "画幅"->dialog="画幅"
  "主页"->(onHome?:onClose)(engine.current)
  "播放暂停"->{notice=if(engine.player.togglePlaybackIntent())"继续播放"else""}
  "收藏"->{notice=if(app.prefs.toggleFavorite(engine.current))"已添加收藏"else"已取消收藏"}
  "返回直播"->{engine.returnLive();hideBars()}
 };deadline=System.currentTimeMillis()+InteractionStyle.actionsMillis}
 fun dismissOverlays(){cancelPendingDigits();pauseJob?.cancel();pauseJob=null;browserController.move=null;browserController.pending=0;dialog="";side=false;bars=false;actionsVisible=false;digits="";notice="";actionFocused=false;actionFocusPending=false;exitGate.reset();runCatching{root.requestFocus()}}
 fun back(){
  // BACK is routed from both the root preview and BackHandler. Do not debounce
  // it with a wall-clock "fast repeat" window: that dropped the second press
  // inside the exit-confirmation window and made the prompt feel unresponsive.
  // Overlay dismissal and exit confirmation are idempotent, so duplicate dispatch
  // is safe.
  if(side&&browserController.back?.invoke()==true)return
  if(dialog.isNotBlank()||side||bars||digits.isNotBlank()){dismissOverlays();return}
  if(engine.error.isNotBlank()&&app.prefs.startLive&&onHome!=null){exitGate.reset();notice="";onHome(engine.current);return}
  if(engine.replay!=null){engine.returnLive();hideBars();notice="已返回直播";return}
  val now=android.os.SystemClock.elapsedRealtime()
  if(exitGate.press(now)){exitGate.reset();notice="";onClose(engine.current)}
  else{exitNoticeEpoch++;notice=EXIT_NOTICE}
 }
 var foregroundUi by remember{mutableStateOf(true)};var remainingDeadline by remember{mutableLongStateOf(0)}
 val lifecycle=LocalLifecycleOwner.current.lifecycle
 DisposableEffect(lifecycle){val observer=LifecycleEventObserver{_,event->when(event){Lifecycle.Event.ON_PAUSE->{cancelPendingDigits();remainingDeadline=(deadline-System.currentTimeMillis()).coerceAtLeast(0);foregroundUi=false;engine.setForeground(false)};Lifecycle.Event.ON_RESUME->{if(!foregroundUi)deadline=System.currentTimeMillis()+remainingDeadline;foregroundUi=true;engine.setForeground(true)};else->Unit}};lifecycle.addObserver(observer);onDispose{lifecycle.removeObserver(observer);engine.release()}}
 LaunchedEffect(Unit){root.requestFocus();var lastMinute=System.currentTimeMillis()/60000;var lastClockMode=app.prefs.playerClockMode
  while(true){
   if(!foregroundUi){delay(500);continue}
   val now=System.currentTimeMillis()
   val mode=app.prefs.playerClockMode
   val minute=now/60000
   if(mode!=lastClockMode){lastClockMode=mode;hudTick=now}
   if(mode==PLAYER_CLOCK_ALWAYS){if(minute!=lastMinute)hudTick=now}
   else if(mode==PLAYER_CLOCK_HOURLY||mode==PLAYER_CLOCK_HALF_HOURLY)hudTick=now
   lastMinute=minute
   if(bars&&now>=deadline&&dialog.isBlank())hideBars()
   // 这个协程只负责「OSD 自动收起」和「常显时钟的刷新时机」，不再写任何被
   // composition 读取的状态。以前它每 250 ms 写一次 tick、tick 又作为参数传给
   // PlayerBottomBar，等于把整个播放页（台标卡、提示层、侧栏判断…）按 4 Hz 重组。
   // 现在时钟由 PlayerBottomBar 自持，重组范围收敛到那条底栏。
   delay(if(bars||actionsVisible)250 else 1000)
  }
 }
 LaunchedEffect(engine.tuneSerial){cancelPendingDigits();if(!side&&!actionsVisible&&dialog.isBlank()&&notice!=EXIT_NOTICE){bars=true;actionsVisible=false;deadline=System.currentTimeMillis()+InteractionStyle.infoMillis}}
 LaunchedEffect(requestActions){if(requestActions>0){delay(60);runCatching{actionFocus.requestFocus()}}}
 LaunchedEffect(notice,exitNoticeEpoch){if(notice.isNotBlank()){delay(if(notice==EXIT_NOTICE)5000 else 1800);notice=""}}
 LaunchedEffect(digitGeneration,foregroundUi,side,actionsVisible,dialog){
  if(foregroundUi&&!side&&!actionsVisible&&dialog.isBlank()&&digits.isNotBlank()){
   val pending=digits;val generation=digitGeneration
   delay(CHANNEL_DIGIT_WAIT_MS)
   if(!foregroundUi||side||actionsVisible||dialog.isNotBlank()||generation!=digitGeneration||pending!=digits)return@LaunchedEffect
   // 号码是永久属性、允许空号：输入了不存在的号就落到最接近的台，而不是把按键吞掉。
   val c=app.channels.channelForNumber(pending.toIntOrNull()?:0);digits=""
   if(c!=null)engine.tune(c)else notice="没有该频道"
  }
 }
 val latestPlayerBack by rememberUpdatedState<()->Unit>({back()})
 // Channel +/- bypasses Compose focus so the very first press after entering
 // playback always switches, instead of only revealing the info layer.
 val latestPlayerZap by rememberUpdatedState<(Int)->Boolean> { delta ->
  if(dialog.isBlank()&&!side&&!actionsVisible){holdInformation();engine.zap(delta);true}else false
 }
 DisposableEffect(context){val activity=context as TvActivity;activity.playerBack={latestPlayerBack()};activity.playerZap={latestPlayerZap(it)};activity.playerInteraction={if(actionsVisible)deadline=System.currentTimeMillis()+InteractionStyle.actionsMillis;exitGate.reset();if(notice==EXIT_NOTICE)notice=""};onDispose{activity.playerBack=null;activity.playerZap=null;activity.playerInteraction=null}}
 KeepScreenOnWhilePlayback(engine.player,foregroundUi)
 val gestureHost = context as TvActivity
 SideEffect {
  gestureHost.replayTouchSeek = if (engine.replay != null && !side && !actionsVisible && dialog.isBlank()) {
   { steps, start, finish ->
    val replay = engine.replay
    if (replay != null) {
     if (start) touchDragOrigin[0] = engine.player.currentPosition
     val duration = engine.player.duration.takeIf { it > 0 } ?: (replay.stop - replay.start).coerceAtLeast(1)
     val origin = touchDragOrigin[0]
     val target = replaySeekTarget(origin, steps * REPLAY_SEEK_STEP_MS, duration)
     seekFeedback = ReplaySeekFeedback(target, duration, target - origin)
     seekEpoch++
     if (finish && target != origin) engine.seekReplay(target)
    }
   }
  } else null
 }
 DisposableEffect(gestureHost) { onDispose { gestureHost.replayTouchSeek = null } }
 BackHandler{back()}
 Box(Modifier.fillMaxSize().background(Color.Black).focusRequester(root).onPreviewKeyEvent { event->
  val key=TvKey(event.nativeKeyEvent)
  if(dialog.isNotBlank())return@onPreviewKeyEvent false
  // The long-press that opens quick actions must finish before any quick action
  // can receive focus, otherwise its ACTION_UP activates the first button.
  if(actionFocusPending&&key.action==InputAction.CONFIRM){
   if(key.up){actionFocusPending=false;consumeOkUp=false;longOk=false;okTapAt=0L;requestActions++}
   return@onPreviewKeyEvent true
  }
  // A focused quick action owns CONFIRM; otherwise the root's "OK opens channel list"
  // fallback would swallow every action press.
  if(actionsVisible&&key.action==InputAction.CONFIRM)return@onPreviewKeyEvent false
  if(key.up&&consumeOkUp&&key.action==InputAction.CONFIRM){consumeOkUp=false;if(!longOk){if(engine.replay==null){openSide()}else{val now=android.os.SystemClock.uptimeMillis();if(now-okTapAt<=OK_DOUBLE_TAP_MILLIS){okTapAt=0L;pauseJob?.cancel();pauseJob=null;notice="";openSide()}else{okTapAt=now;pauseJob?.cancel();pauseJob=scope.launch{delay(OK_DOUBLE_TAP_MILLIS);if(!side&&dialog.isBlank()&&engine.replay!=null)notice=if(engine.player.togglePlaybackIntent())"继续播放"else"";pauseJob=null}}}};longOk=false;return@onPreviewKeyEvent true}
  // 换台键抬起 = 这一串连按结束，立刻落台。长按期间的状态只由 DOWN 推进：
  // 遥控器按住时会一直发 DOWN(repeatCount++)，UP 只有松手那一次。
  if(!key.down&&(key.vertical||key.action==InputAction.NEXT_CHANNEL||key.action==InputAction.PREVIOUS_CHANNEL)){engine.zapKeyUp();return@onPreviewKeyEvent true}
  if(!key.down){if(key.action==InputAction.LEFT||key.action==InputAction.RIGHT||key.action==InputAction.SEEK_FORWARD||key.action==InputAction.SEEK_BACKWARD)replayHold[0]=0;return@onPreviewKeyEvent false}
  if(key.down&&key.action!=InputAction.CONFIRM)okTapAt=0L
  if(key.action==InputAction.BACK){back();return@onPreviewKeyEvent true}
  if(key.action==InputAction.MENU){showBars(true);return@onPreviewKeyEvent true}
  if(key.action==InputAction.INFO){if(!bars)showBars(false);return@onPreviewKeyEvent true}
  if(consumeOkUp&&key.action==InputAction.CONFIRM){if(key.repeated&&!longOk){longOk=true;okTapAt=0L;showBars(true,deferActionFocus=true)};return@onPreviewKeyEvent true}
  if(side){
  val horizontal=key.horizontal
  val resumed=(horizontal!=null||key.vertical)&&InteractionStyle.keyboardAfterPointer&&browserController.resumeVisible?.invoke()==true
  if(horizontal!=null){if(resumed)browserController.pending=horizontal else browserController.navigate(horizontal);return@onPreviewKeyEvent true}
  return@onPreviewKeyEvent resumed
 }
  if(actionFocused){deadline=System.currentTimeMillis()+InteractionStyle.actionsMillis;return@onPreviewKeyEvent false}
  if(key.space&&engine.replay!=null){if(!key.repeated)notice=if(engine.player.togglePlaybackIntent())"继续播放"else"";return@onPreviewKeyEvent true}
  if(key.digit==null)cancelPendingDigits()
  when(key.action){
   InputAction.UP,InputAction.PREVIOUS_CHANNEL->{holdInformation();engine.zap(-1);true}
   InputAction.DOWN,InputAction.NEXT_CHANNEL->{holdInformation();engine.zap(1);true}
   InputAction.LEFT,InputAction.RIGHT->{val direction=key.horizontal!!;if(engine.replay!=null){seekStep((if ((context as TvActivity).pointerNavigation) -direction else direction),key.repeated)}else if(engine.switchRoute(direction))notice=engine.routeLabel;true}
   InputAction.CONFIRM->{consumeOkUp=true;longOk=false;true}
   InputAction.PLAY_PAUSE->{notice=if(engine.player.togglePlaybackIntent())"继续播放"else"";true}
   InputAction.SEEK_FORWARD->{if(engine.replay!=null)seekStep(1,key.repeated);true}
   InputAction.SEEK_BACKWARD->{if(engine.replay!=null)seekStep(-1,key.repeated);true}
   else->{val digit=key.digit;if(digit!=null){if(!key.repeated){digits=appendChannelDigit(digits,digit,digitCapacity);digitGeneration++};true}else false}
  }
 }.focusable()){
  // 4K HLG 换出：双槽交接（Phase 1～2）。旧层只 showRetained、绝不把新 player
  // bind 上去；新 player 只绑另一槽，首帧后再 setMediaOverlay 揭示。
  // 模拟器 / 软解走单槽 TextureView，不启用 dual。
  // keepSurfaceHandoff is false for UHD→UHD (outgoing decoder released for the
  // single hardware codec); dual overlay would only cover the incoming paint with black.
  // 4K→4K 就地复用：旧画面还留在同一块 surface/合成层里，绝对不能盖石墨卡，
  // 否则用户看到的是「正在连接」，而不是上一台 4K。
  // 只有「上一台是 4K 且这一台也是 4K」才就地复用同一块 surface。
 // 必须用 targetUhd 而不是 engine.uhd：后者是上一次解码尺寸，换出 4K 之后仍是 true，
 // 会让 4K→1080/720 也跳过 prepareLayer（resetVideoSize），把 4K 的 holder 尺寸
 // 带进下一台，起播 1–3 帧几何/缓冲错位（观感就是频闪/花屏）。
 // 4K HDR ↔ 4K HDR 曾经是「盖过渡卡、不保帧」的唯一一档。电视实测（相邻
 // CCTV4K ↔ CCTV8K，上下键）12/12 全部保帧成功：先 pause+release 旧解码器、
 // 旧层只 showRetained() 冻结最后一帧、新解码器绑另一层，单解码器 + 双图层
 // 就够了。所以过渡卡全面停用，这一档也走双槽保帧。
 // 保留 cardTune 这个变量名（恒 false）是为了让下游几处判据（位图兜底、
 // inPlaceReuse、coverNeedsCard）保持原结构，将来要回退只改 needsTuneCard 即可。
 val cardTune=needsTuneCard(
   engine.targetUhd,
   engine.outgoingUhd,
   engine.previousHdrTransfer,
   engine.targetHdrHint,
  )
  // MT5879 只有一个 UHD 视频面：UHD→UHD 时开双槽，新 4K 解码器能 start、能
  // configure、能拿到输出格式，却 30 s 一帧都不出（2026-12-05 10:23 实测）。
  // 双槽只给「跨分辨率类 / 跨 HDR 格式」的换台：这两类会破坏旧帧 buffer
  // （holder 尺寸重置 / 面板 dataspace 切换清层），需要两块 layer 隔开解码与保帧。
  // 同为 SDR 的 720p↔1080p 走单槽 + pause 即可保帧：省一层解码器、少一次 Z 序
  // 交接，起播更快。这是 IPTV 播放器的行业惯用法，也是用户实测口径。
  // 双槽交接现在对所有换台默认开启（`debug.nexttv.dualsdr=0` 可退回旧规则做 A/B）。
  //
  // 原因是实测：单槽路径靠「旧 player pause 后最后一帧留在 Surface buffer 上」，
  // 但 attach 新 player 时必须先 clearVideoSurfaceView 把旧生产者断开，SurfaceFlinger
  // 随即丢弃最后一帧；下一轮换台开头 flushRetained() 又会 release 掉屏上那台的
  // player，同样丢帧。两条路都让「保帧」只值 0.2–0.3 s，而新台首帧要 1–2 s，
  // 中间就是用户说的「所有层级换台都黑 1 秒」。
  //
  // 双槽则不同：旧台留在自己那块 layer 上、player 只 pause 不 release，生产者
  // 一直连着，最后一帧就一直被合成。代价是多一块 SurfaceView 和一次 Z 序交接，
  // 但这是唯一能真正保住画面的做法。
  // 双槽默认**全面停用**，所有换台统一走单槽。
  //
  // 双槽的理论优势（旧台留在自己那块 layer 上继续合成）在 TCL MT5879 上做不到可靠：
  //  - GONE 的空闲层复用时拿不到输出面，新解码器一帧都不吐，屏上锁死在上一台；
  //  - 常热 VISIBLE 的空闲层是 OPAQUE 黑块，直接把另一块盖成纯黑（visibleRegion 整屏）；
  //  - alpha=0 被 HWC 忽略，translation 移出屏又等价 GONE；
  //  - 层序调整（removeView/addView）会重建 Surface，新 Surface 层反而跑到最上面。
  // 而单槽 + keepBuffer 本来就够用：同一块 Surface 不清生产者，旧帧留在 buffer 里等
  // 新台首帧，没有层序、没有重建 —— 720/1080 档实测能一直保住上一台画面。
  // 需要时 `debug.nexttv.dualsdr=1` 可重新打开双槽做实验。
  // 注：needsDualHandoff() 保留下来只供单测锁行为，不再参与实际决策。
  // 涉及 4K 的换台默认开双槽（跨分辨率清 buffer / 需隔开解码与保帧）。
  // 4K HLG↔HLG 走 cardTune，此处 dual 为 false。debug.nexttv.dualsdr=0 可全局关掉双槽。
  val allowDual=sysPropInt("debug.nexttv.dualsdr",1)!=0
  val needsDual=allowDual&&needsDualHandoff(
   engine.targetUhd,
   engine.outgoingUhd,
   engine.previousHdrTransfer,
   engine.targetHdrHint,
  )
  val dualHandoff=keepFrame&&!emulator&&engine.keepSurfaceHandoff&&!cardTune&&needsDual
  androidx.compose.runtime.SideEffect{android.util.Log.w("NextTVSwitch","card-state keep=$keepFrame emu=$emulator dual=$dualHandoff prevHdr=${engine.previousHdrTransfer} rendered=${engine.rendered} cancel=${engine.deferCancelled} bmp=${retained.bitmap!=null} prevSurf=$previousSurface prior=$priorPictureAtTune surfFrame=${engine.surfaceHasFrame}")}
  PlaybackVideoFrame(engine.aspect,engine.videoAspect){
   // True hardware UHD only: never pin Surface on emulator or when software is
   // chosen/active. Emulator uses TextureView so frames actually composite.
   val wantSoftware=engine.selectedDecoderId=="software"||engine.softwareVideoDecoder
   PlaybackVideoSurface(
    engine.player,engine.aspect,engine.videoAspect,retained,
    generation=engine.tuneSerial,
    playerGeneration=engine.playerSerial,
    keepFrame=keepFrame,rendered=engine.rendered,
    // 首帧之前也要按 targetUhd 选 SurfaceView：等 uhd 变 true 再换 host 是在
    // 起播瞬间把 TextureView 换成 SurfaceView，几何/缓冲都要重建，观感就是
    // 第一下花屏或频闪。targetUhd 来自线路记录/频道名，换台时就有值。
    videoWidth=engine.videoWidth.takeIf{it>0}?:engine.targetVideoWidth,
    videoHeight=engine.videoHeight.takeIf{it>0}?:engine.targetVideoHeight,
    forceSurface=(engine.uhd||engine.targetUhd)&&!emulator&&!wantSoftware,
    preferTexture=emulator,
    dualHandoff=dualHandoff,
    // 4K 首帧实测 6.2 s（18 MB 分片）；看门狗两段各 7 s，且第二段不再撤旧层。
    watchdogMs=sysPropInt("debug.nexttv.watchdog",when{
     engine.uhd||engine.targetUhd||engine.targetHdrHint>0 -> 7_000
     // 4K 之后进 1080/720：实测首帧 2.1–2.6 s。
     engine.previousHdrTransfer==androidx.media3.common.C.COLOR_TRANSFER_HLG||engine.previousHdrTransfer==androidx.media3.common.C.COLOR_TRANSFER_ST2084 -> 3_500
     // 普清换台现在也走双槽：实测首帧 1.0–2.0 s，冷缓存或网关排队时会到 2.5 s。
     else -> 2_800
    }).toLong(),
    // 就地复用是 4K HDR↔HDR 过渡卡时代的产物（卡盖着时复用同一块 surface 起播）。
    // 卡停用后这一档改走双槽，必须显式关掉，否则会跳过 prepareLayer 让 4K 的
    // holder 尺寸带进下一台。cardTune 恒 false，这里写死 false 与之保持一致。
    inPlaceReuse=false,
    onPreviousFrame={previousSurface=it},
    onHandoffTimeout={gen->engine.handoffTimedOut(gen)},
   )
   // 双槽交接时，上一台的画面是「真的还在一层 SurfaceView 上」，不需要也不该再叠位图：
   // 位图是 PixelCopy 抓的，在部分机型上带 alpha（手机实测只有 ~8% 不透明度），
   // 叠在可用的旧画面之上等于给整屏压了一层黑 —— 这就是「所有分辨率一起闪黑」。
   // 只有当旧层没交出画面时才用位图兜底。
   // 换台那一刻旧层是否有帧，以 beforeRetune 抓的 priorPictureAtTune 为准：
   // previousSurface 是异步回调，bind 之后才置 true，中间那一帧会误判成
   // 「没有保留画面」而叠上带 alpha 的位图 —— 用户看到的就是「先闪黑、再出保留帧」。
   // 单槽路径：新 player attach 到同一层时 clearVideoSurfaceView 会把旧帧 buffer
   // 清掉，位图是唯一兜底。所以单槽（!dualHandoff）时即使 priorPictureAtTune=true
   // （换台那刻旧层有帧）也必须叠位图 —— 旧层马上就没了。
   // 双槽路径保留原判据：旧层 showRetained 真的还在屏，叠带 alpha 的位图反而压黑。
   // 位图必须属于**这一次换台**：以前只看 bitmap!=null，一次抓拍成功后就一直留着，
   // 后续某跳没抓到（onScreenPicture=false 时根本不抓）就会把好几台之前的画面
   // 当作兜底图盖上去 —— 用户看到的「保留画面其实是别的频道」有一部分就是它。
   retained.bitmap?.takeIf{keepFrame&&!cardTune&&retained.usableFor(engine.tuneSerial)&&(!dualHandoff||!priorPictureAtTune)}?.let{frame->androidx.compose.foundation.Image(frame.asImageBitmap(),null,Modifier.fillMaxSize().graphicsLayer{alpha=frameOpacity.value}.background(Color.Black),contentScale=playbackContentScale(engine.aspect))}
  }
  // 4K 切出：旧层是硬件视频层，交出去就是黑的，位图也拷不出来（PixelCopy 返回纯黑）。
  // 1080/720 偶现闪黑是另一条：保留帧抓拍超时被信掉后，兜底画的是纯黑 Box。
  //
  // 台标卡只在「这一刻真的一张画面都没有」时出现，且对所有档位一视同仁
  // （720 / 1080 / 4K 都用同一张卡兜底，不再只给 4K）。
  //
  // 判据不能只看 `dualHandoff`：双槽只说明「打算把旧帧留在保留层上」，不代表
  // 那一帧还在。换台那一刻旧层本来就没帧（失败的落台、冷启动）时，双槽照样
  // 成立，但屏上什么都没有 —— 以前 `|| dualHandoff` 把这种情形也当成「有画面」，
  // 卡被抑制，用户看到的就是纯黑。
  // 现在按「换台那一刻到底有没有帧」算：priorPictureAtTune + 保留层仍在
  // （双槽刚 bind、previousSurface 还没回调的那一两帧也算在屏）。单槽保帧
  // （debug.nexttv.dualsdr=0 的 A/B 档）由 keepSurfaceHandoff 覆盖。
  // 「有没有上一台画面」只认两件有身份的事实：
  //  1. 位图确实抓自**这一次**换台（usableFor(tuneSerial)）；
  //  2. 画面层按 frameGen 校验过「这一层屏上的帧就是观众刚才在看的那一代」
  //     之后回报的 previousSurface。
  // 以前这里还 OR 了 dualHandoff / keepSurfaceHandoff —— 那是「打算保留」的意图，
  // 不是事实。旧帧早就不在（换台失败、被跳台打断、层被回收）时它们仍是 true，
  // 于是卡被抑制、屏上只剩一块陈旧层里别的频道的画面。
  // 但「那一层有帧」不等于「那一帧还在屏上」：4K↔4K 必须先 pause+release 旧解码器
  // （MT5879 只有一个 UHD 硬解块），生产者一断，SurfaceFlinger 在 0.2–0.3 s 内就把
  // 最后那个 buffer 丢掉。此时 previousSurface 仍是 true，卡被抑制 —— 用户看到的是
  // 「CCTV17→CCTV16(4K)→CCTV15(4K)」中间那段纯黑（实测 screencap mean=0.0、无卡）。
  // 所以解码器已释放的换台一律认为「没有可显示的上台画面」，立刻交给台标卡。
  val hasRetainedPicture=retained.usableFor(engine.tuneSerial)||(previousSurface&&!engine.retainedDecoderReleased)
  val coverNeedsCard=cardTune||cardFallback||videoTransitionNeedsCard(keepFrame,hasRetainedPicture,engine.surfaceHasFrame)
  if(coverNeedsCard){
   val cardAlpha=if(cardTune&&!engine.rendered)1f else if(app.prefs.reduceMotion)(if(engine.rendered)0f else 1f) else revealOpacity.value
   if(cardAlpha>0.01f)TuneCard(engine.current,cardAlpha,subtitle=engine.cardSubtitle())
  }
  Box(Modifier.fillMaxSize().pointerInput(Unit){awaitPointerEventScope{var secondaryHeld=false;while(true){val event=awaitPointerEvent(PointerEventPass.Initial);if(event.type==PointerEventType.Press&&event.buttons.isSecondaryPressed){secondaryHeld=true;showBars(true)};if(secondaryHeld){event.changes.forEach{it.consume()};if(event.type==PointerEventType.Release)secondaryHeld=false};if(actionsVisible&&(event.type==PointerEventType.Press||event.type==PointerEventType.Scroll))deadline=System.currentTimeMillis()+InteractionStyle.actionsMillis}}}.pointerInput(side,bars){detectTapGestures(onLongPress={showBars(true)},onTap={if(side||actionsVisible)dismissOverlays()else openSide()})})
  if(engine.loading&&!engine.waitingForNetwork&&!dualHandoff&&!cardTune&&!coverNeedsCard&&!(engine.quietRecovery&&(engine.surfaceHasFrame||retained.bitmap!=null||previousSurface))&&engine.error.isBlank())Column(Modifier.align(Alignment.Center).padding(horizontal=36.dp,vertical=24.dp),horizontalAlignment=Alignment.CenterHorizontally){if(app.prefs.reduceMotion)AppText("◌",fontSize=InteractionStyle.title,color=androidx.compose.ui.graphics.Color.White)else TvLoadingRing(Modifier.size(42.dp));AppText("正在连接…",shadow=androidx.compose.ui.graphics.Shadow(Color.Black,androidx.compose.ui.geometry.Offset(0f,1f),4f),fontSize=InteractionStyle.body,color=androidx.compose.ui.graphics.Color.White,modifier=Modifier.padding(top=12.dp))}
  // Never leave a bare black screen: a network outage or a placeholder error
  // must always explain itself and say what happens next.
  val panelText=engine.error.ifBlank{ if(engine.waitingForNetwork)"网络已断开，正在等待网络恢复…" else "" }
  if(panelText.isNotBlank()){
   val errorTitle=playbackErrorTitle(panelText)
   Column(Modifier.align(Alignment.Center).widthIn(max=620.dp).readingSurface(RoundedCornerShape(InteractionStyle.panelRadius)).padding(horizontal=28.dp,vertical=22.dp),horizontalAlignment=Alignment.CenterHorizontally){
    AppText(errorTitle,textAlign=androidx.compose.ui.text.style.TextAlign.Center,color=NextTvStyle.Error,fontSize=InteractionStyle.body)
    if(engine.waitingForNetwork){
     AppText("请检查网线或 Wi-Fi，恢复后会自动继续播放",Modifier.padding(top=10.dp),textAlign=androidx.compose.ui.text.style.TextAlign.Center,color=NextTvStyle.Muted,fontSize=InteractionStyle.captionSmall)
     AppText("返回键回首页",Modifier.padding(top=4.dp),textAlign=androidx.compose.ui.text.style.TextAlign.Center,color=NextTvStyle.Muted.copy(alpha=.7f),fontSize=InteractionStyle.captionSmall)
    }
   }
  }
  if(bars&&dialog!="播放详情"){
  Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().height((LocalConfiguration.current.screenHeightDp*.42f).dp).playerScrim())
  PlayerBottomBar(engine,actionsVisible,actionFocus,onActionFocus={actionFocused=it;if(it){consumeOkUp=false;longOk=false;actionFocusPending=false}},onAction={perform(it)},modifier=Modifier.align(Alignment.BottomCenter).onSizeChanged{bottomPanelHeight=it.height})
 }
  val clockMode=app.prefs.playerClockMode
  // A clock the viewer explicitly turned on is not an action overlay: information
  // panels (side rail, dialogs, channel digits) must not make it disappear.
  if(engine.error.isBlank()&&engine.ready&&playerClockVisible(clockMode,hudTick))PlayerPersistentHud(hudTick,Modifier.align(Alignment.TopEnd).padding(top=18.dp,end=26.dp))
  if(side)key(engine.current.sourceId,sideGeneration){ChannelSidePanel(engine.current,group,sideGeneration,onGroup={group=it},onSelect={if(it.id!=engine.current.id)engine.tune(it);side=false;root.requestFocus()},controller=browserController,onCloseAll={dismissOverlays()},playingReplay=engine.replay!=null,playingPaused=engine.ready&&!engine.player.playWhenReady,onProgram={c,p->if(engine.playReplay(c,p)){side=false;root.requestFocus()}else if(System.currentTimeMillis() in p.start until p.stop){engine.tune(c);side=false;root.requestFocus()}else if(p.desc.isNotBlank()){selectedProgram=p;dialog="节目详情"}else notice=if(p.start>System.currentTimeMillis())"节目尚未开始"else"该节目暂不支持回放"},modifier=Modifier.align(Alignment.CenterStart))}
  if(!actionsVisible)seekFeedback?.let{ReplaySeekOverlay(it,Modifier.align(Alignment.BottomCenter))}
  if(digits.isNotBlank())AppText(
   digits,modifier=Modifier.align(Alignment.Center),color=Color.White,fontSize=InteractionStyle.displayLarge,
   fontWeight=FontWeight.Bold,shadow=androidx.compose.ui.graphics.Shadow(Color.Black,androidx.compose.ui.geometry.Offset(0f,1f),4f))
  // 暂停必须常显，且必须与「继续播放」是同一块胶囊：
  //   原来暂停只发一条 1.8 s 的 notice（"已暂停"），通知一过屏幕就只剩一张静止画面、
  //   没有任何提示，回放里这与「卡住了」无法区分（实测连拍三张 md5 一致）。
  //   现在不再另造小胶囊，直接把这块 notice 胶囊常驻化——渲染参数与下面 notice 分支
  //   逐项相同（body 字阶 / 18·12 内边距 / 12% 底部偏移），高度与「继续播放」一致。
  if(engine.paused&&engine.rendered&&engine.error.isBlank()&&!bars&&!side&&dialog.isBlank()&&notice.isBlank()&&digits.isBlank()){
   AppText(PAUSE_PILL_TEXT,textAlign=androidx.compose.ui.text.style.TextAlign.Center,color=NextTvStyle.Text,fontSize=InteractionStyle.body,modifier=Modifier.align(Alignment.BottomCenter).padding(bottom=LocalConfiguration.current.screenHeightDp.dp*.12f).readingSurface(RoundedCornerShape(InteractionStyle.radius)).padding(horizontal=18.dp,vertical=12.dp))
  }
  if(notice==EXIT_NOTICE)ExitNotice(notice)
  else if(notice.isNotBlank())AppText(notice,textAlign=androidx.compose.ui.text.style.TextAlign.Center,color=NextTvStyle.Text,fontSize=InteractionStyle.body,modifier=Modifier.align(Alignment.BottomCenter).padding(bottom=if(bars)with(LocalDensity.current){bottomPanelHeight.toDp()}+12.dp else LocalConfiguration.current.screenHeightDp.dp*.12f).readingSurface(RoundedCornerShape(InteractionStyle.radius)).padding(horizontal=18.dp,vertical=12.dp))
 }
 when(dialog){
  "节目详情"->TvDialog(selectedProgram?.title?:"节目信息",{dismissOverlays()}){
   val p=selectedProgram
   Column(Modifier.weight(1f,false).appVerticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(10.dp)){
    AppText(p?.let{Ui.hhmm(it.start)+"—"+Ui.hhmm(it.stop)}.orEmpty(),color=NextTvStyle.Muted,fontSize=InteractionStyle.caption)
    AppText(p?.desc?.ifBlank{"暂无节目简介"}.orEmpty(),color=NextTvStyle.Text,fontSize=InteractionStyle.body)
    AppText(if(p!=null&&p.start>System.currentTimeMillis())"节目尚未开始"else "该节目暂无可用回放",color=NextTvStyle.Muted,fontSize=InteractionStyle.caption)
   }
  }
  "播放详情"->PlaybackDetailsDialog(engine,onDismiss={dismissOverlays()})
  "解码选择"->ChoiceDialog("解码方式",listOf(ChoiceOption("auto","自动",engine.decoderAutomaticDescription))+engine.decoderChoices().map{ChoiceOption(it.id,it.label,it.detail,it.enabled)},engine.selectedDecoderId,onDismiss={dismissOverlays()},uniformRows=true){id->val changed=engine.selectDecoder(id);dismissOverlays();if(changed)showBars(false)}
  "线路选择"->RouteChoiceDialog(engine,onDismiss={dismissOverlays()}){id->val changed=engine.chooseRoute(id.toInt());dismissOverlays();if(changed){showBars(false);notice=engine.routeLabel}}
  "音轨选择"->{val tracks=engine.audioChoices();ChoiceDialog("音轨选择",listOf(ChoiceOption("auto","自动","自动选择可用音轨"))+tracks.map{ChoiceOption(it.id,it.label,it.detail,it.supported)},if(engine.automaticAudio)"auto"else tracks.firstOrNull{it.selected}?.id,onDismiss={dismissOverlays()},uniformRows=true){id->if(id=="auto")engine.selectAutomaticAudio()else tracks.firstOrNull{it.id==id}?.let{engine.selectAudio(it.group,it.index)};dismissOverlays()}}
  "画幅"->ChoiceDialog("画幅模式",listOf(
   ChoiceOption("0","原始"),
   ChoiceOption("2","填充"),
   ChoiceOption("1","裁剪"),
   ChoiceOption("3","4:3"),
   ChoiceOption("4","16:9"),
   ChoiceOption("5","2.35:1")
  ),engine.aspect.toString(),onDismiss={dismissOverlays()},uniformRows=true,adaptiveRows=true){id->
   engine.chooseAspect(id.toInt());dismissOverlays();showBars(false);notice=aspectName(engine.aspect)
  }
 }
}

@Composable private fun PlayerBottomBar(engine:PlaybackSession,actionsVisible:Boolean,action:FocusRequester,onActionFocus:(Boolean)->Unit,onAction:(String)->Unit,modifier:Modifier=Modifier){
 val app=App.get()
 // 底栏自持时钟：hh:mm 说明文字与直播进度条只需要秒级刷新，之前由播放页按 250 ms
 // 传进来，代价是整个播放页跟着重组。拖动/操作行可见时（actionsVisible）才回到
 // 250 ms —— 回放的进度条此时可能正在被连续拖动。
 var clockNow by remember{mutableLongStateOf(System.currentTimeMillis())}
 LaunchedEffect(actionsVisible){
  while(true){delay(if(actionsVisible)250L else 1_000L);clockNow=System.currentTimeMillis()}
 }
 // A held key outruns the decoder: show the channel the viewer has stepped onto
 // (zapTarget) instead of the one still on screen, so the OSD tracks the key.
 val zapPreview=engine.zapTarget
 val c=zapPreview?:engine.current;val pair=app.epg.nowNext(c)
 val current=if(zapPreview!=null)pair.first else engine.replay?:pair.first
 val next=if(engine.replay!=null&&zapPreview==null)null else pair.second
 val scale=LocalDensity.current.fontScale
 val replaySeek=remember{FocusRequester()}
 val replayInput=remember(engine.replay?.start){ReplayTimelineInput()}
 val replayActionReturn=remember(engine.replay?.start){arrayOf(action)}
 val identityHeight=64.dp*scale
 val textMeasurer=androidx.compose.ui.text.rememberTextMeasurer()
 val badgeStyle=androidx.tv.material3.LocalTextStyle.current.copy(fontSize=InteractionStyle.micro,fontWeight=FontWeight.Bold,fontFamily=androidx.compose.ui.text.font.FontFamily.SansSerif,lineHeight=InteractionStyle.micro*1.4f)
 val routeDigits=remember(app.channels.revision){app.channels.channels.maxOfOrNull{it.playbackRoutes.size}?.toString()?.length?:1}
 val density=LocalDensity.current
 val facts=playbackIdentityFacts(engine.visibleRouteCount,engine.visibleRouteIndex,engine.player.videoFormat?.height?:0,engine.player.audioFormat?.channelCount?:0,engine.bytesPerSecond.takeIf{it>0||engine.player.videoFormat!=null||engine.player.audioFormat!=null})
 val factWidths=remember(textMeasurer,badgeStyle,density,routeDigits,facts){
  val samples=listOf(listOf("8".repeat(routeDigits)+"/"+"8".repeat(routeDigits)),listOf("1080P","1440P","4K"),listOf("立体声","单声道","5.1","7.1","6声道"),listOf("888.8 MB/s","8888 KB/s","88.8 GB/s"))
  samples.map{sample->with(density){sample.maxOf{textMeasurer.measure(it,badgeStyle).size.width}.toDp()}+13.dp}
 }
 val timelineDuration=engine.player.duration.takeIf{it>0}?:current?.let{it.stop-it.start}?:0L
 BoxWithConstraints(modifier.fillMaxWidth()){
  val panelWidth=maxWidth*playerPanelFraction(maxWidth.value)
  val bottomInset = (maxHeight * .035f).coerceIn(14.dp, 26.dp)
  val infoPadding = (maxHeight * .017f).coerceIn(9.dp, 12.dp)
  Column(Modifier.align(Alignment.BottomCenter).width(panelWidth).padding(bottom=bottomInset).replayTimelineInput(replayInput,engine.replay!=null&&actionsVisible).onFocusChanged{onActionFocus(it.hasFocus)}.focusGroup().padding(horizontal=0.dp).padding(top=infoPadding,bottom=if(actionsVisible)9.dp else infoPadding)){
   BoxWithConstraints(Modifier.fillMaxWidth()){
    val gap=17.dp
    val logoWidth=68.dp*scale
    val identityWidth=factWidths.fold(0.dp){sum,v->sum+v}+9.dp+logoWidth+8.dp
    val clockWidth=132.dp*scale
    val programmeWidth=maxWidth-identityWidth-clockWidth-gap*2
    val identity:@Composable (Modifier)->Unit={m->
     Row(m.height(identityHeight),verticalAlignment=Alignment.CenterVertically){
      PlayerLogo(c,Modifier.width(logoWidth).height(36.dp*scale))
      Column(Modifier.weight(1f).height(identityHeight).padding(start=8.dp),verticalArrangement=Arrangement.Center){
       AppText(Ui.displayName(c.name),Modifier.fillMaxWidth().height(27.dp*scale),fontSize=InteractionStyle.subheading,fontWeight=FontWeight.SemiBold,color=NextTvStyle.MediaText,maxLines=1,overflow=TextOverflow.Ellipsis,lineHeight=InteractionStyle.subheading*1.2f)
       Row(Modifier.padding(top=3.dp*scale).height(20.dp*scale),horizontalArrangement=Arrangement.spacedBy(4.dp),verticalAlignment=Alignment.CenterVertically){
        val descriptions=listOf("${engine.routeLabel}，共 ${engine.visibleRouteCount} 条","分辨率 ${facts[1]}","声道 ${facts[2]}","接收速率 ${facts[3]}")
        facts.forEachIndexed{i,value->Box(Modifier.width(factWidths[i]).fillMaxHeight().semantics(mergeDescendants=true){contentDescription=descriptions[i]},contentAlignment=Alignment.CenterStart){InfoBadge(value,tone=when{i==1&&(value.contains("4K")||value.contains("8K"))->BadgeTone.Warm;i==1->BadgeTone.Cool;i==2&&(engine.player.audioFormat?.channelCount?:0)>2->BadgeTone.Cool;else->BadgeTone.Neutral},modifier=Modifier.fillMaxWidth(),horizontalPadding=if(i==3)0.dp else 6.dp,bordered=i<3,onMedia=true)}}
       }
      }
     }
    }
    val programme:@Composable (Modifier)->Unit={m->
     Column(m){
      AppText(current?.title?:"暂无节目信息",Modifier.fillMaxWidth().height(27.dp*scale),fontSize=InteractionStyle.heading,fontWeight=FontWeight.SemiBold,color=NextTvStyle.MediaText,maxLines=1,overflow=TextOverflow.Ellipsis,lineHeight=InteractionStyle.heading*1.1f)
      Row(Modifier.fillMaxWidth().padding(top=3.dp*scale).height(20.dp*scale),verticalAlignment=Alignment.CenterVertically){
       if(current!=null){val liveNow=engine.replay==null&&!(engine.ready&&!engine.player.playWhenReady)
       InfoBadge(if(engine.ready&&!engine.player.playWhenReady)"已暂停"else if(engine.replay!=null)"回放中"else"直播中",tone=if(liveNow)BadgeTone.Live else BadgeTone.Neutral,onMedia=true);AppText("${Ui.hhmm(current.start)}–${Ui.hhmm(current.stop)}"+(next?.let{" · 接下来 ${Ui.hhmm(it.start)} ${it.title}"}?:""),Modifier.weight(1f).padding(start=7.dp),fontSize=InteractionStyle.captionSmall,color=NextTvStyle.MediaMuted,maxLines=1,overflow=TextOverflow.Ellipsis)}
      }
      val progress=if(engine.replay!=null)playbackFraction(engine.player.currentPosition,timelineDuration)else programmeProgress(current,clockNow)
      if(engine.replay!=null)ReplayTimeline(engine.player.currentPosition,timelineDuration,actionsVisible,replaySeek,replayInput,returnToAction={runCatching{replayActionReturn[0].requestFocus()}},onSeek={engine.seekReplay(it)},modifier=Modifier.fillMaxWidth().padding(top=5.dp).height(3.dp))
      else Box(Modifier.fillMaxWidth().padding(top=5.dp).height(3.dp).background(if(current==null)Color.Transparent else NextTvStyle.MediaTrack,androidx.compose.foundation.shape.CircleShape)){if(current!=null)Box(Modifier.fillMaxWidth(progress).fillMaxHeight().background(NextTvStyle.MediaFill,androidx.compose.foundation.shape.CircleShape))}
     }
    }
    val clock:@Composable (Modifier)->Unit={m->Column(m.height(identityHeight),horizontalAlignment=Alignment.End,verticalArrangement=Arrangement.Center){
      AppText(Ui.hhmm(clockNow),Modifier.fillMaxWidth(),fontSize=InteractionStyle.clock,fontWeight=FontWeight.SemiBold,color=NextTvStyle.MediaText,maxLines=1,textAlign=androidx.compose.ui.text.style.TextAlign.End,lineHeight=InteractionStyle.clock)
      AppText("${Ui.weekday(clockNow)} ${Ui.monthDay(clockNow)}",Modifier.fillMaxWidth().padding(top=2.dp*scale),fontSize=InteractionStyle.captionSmall,fontWeight=FontWeight.Medium,color=NextTvStyle.MediaMuted,maxLines=1,textAlign=androidx.compose.ui.text.style.TextAlign.End)
    }}
    if(programmeWidth<200.dp*scale)Column(Modifier.fillMaxWidth(),verticalArrangement=Arrangement.spacedBy(9.dp)){
     Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){identity(Modifier.weight(1f));clock(Modifier.width(clockWidth).padding(start=8.dp))}
     programme(Modifier.fillMaxWidth())
    }else Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(gap),verticalAlignment=Alignment.Top){identity(Modifier.width(identityWidth));programme(Modifier.weight(1f));clock(Modifier.width(clockWidth))}
   }
   if(actionsVisible){
    val activity=LocalActivity.current as TvActivity
    DisposableEffect(activity){onDispose{activity.quickActionsPointerRegion=null}}
    Box(Modifier.fillMaxWidth().padding(top=7.dp).height(1.dp).background(NextTvStyle.MediaLine,androidx.compose.foundation.shape.CircleShape))
    Row(Modifier.fillMaxWidth()
     .onGloballyPositioned{activity.quickActionsPointerRegion=it.boundsInWindow()}
     .horizontalScroll(rememberScrollState(),flingBehavior=appFlingBehavior()).padding(vertical=4.dp),horizontalArrangement=Arrangement.spacedBy(7.dp)){
     val actions=buildList{if(engine.replay!=null){add("返回直播")}else if(engine.visibleRouteCount>1)add("线路");add("音轨");add("画幅");add("收藏");add("解码");add("详情");add("主页")}
     val playing=engine.player.playWhenReady
     val favorite=app.prefs.isFavorite(c)
     actions.forEachIndexed{i,id->key(id){
      val label=when(id){"解码"->"解码方式";"线路"->engine.routeLabel;"播放暂停"->if(playing)"暂停"else"继续播放";"收藏"->if(favorite)"取消收藏"else"添加收藏";"画幅"->"画幅";"返回直播"->"返回直播";else->id}
      val description=when(id){"解码"->"解码方式";"线路"->"当前 ${engine.routeLabel}，共 ${engine.visibleRouteCount} 条";"播放暂停"->if(playing)"暂停播放"else"继续播放";"收藏"->if(favorite)"取消收藏"else"添加收藏";"画幅"->"当前${aspectSummary(engine.aspect)}，点按设置";"返回直播"->"返回直播";else->id}
      val buttonRequest=if(i==0)action else remember(id){FocusRequester()}
      QuickActionButton(label,description,Modifier.focusRequester(buttonRequest).focusEdges(up=engine.replay==null,down=true,left=i==0,right=i==actions.lastIndex).focusProperties{up=if(engine.replay!=null)replaySeek else FocusRequester.Cancel;down=FocusRequester.Cancel;if(i==0)left=FocusRequester.Cancel;if(i==actions.lastIndex)right=FocusRequester.Cancel},onFocus={onActionFocus(true);replayActionReturn[0]=buttonRequest},onClick={onAction(id)})
     }}
    }
   }
  }
 }
}

@Composable internal fun QuickActionButton(label:String,description:String,modifier:Modifier,onFocus:()->Unit,onClick:()->Unit){
 // Alpha.90 layout: natural text width plus a 7dp gap. The whole-row pointer
 // guard in TvActivity still keeps edge taps from falling through to the video.
 TvSurface(modifier.widthIn(min=58.dp).heightIn(min=34.dp).semantics(mergeDescendants=true){contentDescription=description},kind="playerAction",onFocus=onFocus,onClick=onClick){
  val focused=LocalSurfaceFocused.current
  Box(Modifier.align(Alignment.Center).padding(horizontal=10.dp),contentAlignment=Alignment.Center){
   AppText(label,fontSize=InteractionStyle.caption,fontWeight=FontWeight.Medium,color=if(focused)Color.White else NextTvStyle.MediaMuted,maxLines=1,overflow=TextOverflow.Clip,textAlign=androidx.compose.ui.text.style.TextAlign.Center)
  }
 }
}

/** Optional wall clock on the media layer; visibility is controlled by the Time display menu. */
@Composable internal fun PlayerPersistentHud(now:Long,modifier:Modifier){
 AppText(
  Ui.hhmm(now),
  modifier.semantics{contentDescription="当前时间 ${Ui.hhmm(now)}"},
  fontSize=InteractionStyle.clock,
  fontWeight=FontWeight.SemiBold,
  color=NextTvStyle.MediaText,
  maxLines=1,
  lineHeight=InteractionStyle.clock*1.05f,
 )
}

internal enum class BadgeTone{Neutral,Warm,Cool,Live}

@Composable internal fun InfoBadge(value:String,modifier:Modifier=Modifier,tone:BadgeTone=BadgeTone.Neutral,fontSize:androidx.compose.ui.unit.TextUnit=InteractionStyle.micro,horizontalPadding:Dp=6.dp,bordered:Boolean=true,onMedia:Boolean=false){
 val shape=RoundedCornerShape(InteractionStyle.badgeRadius)
 val fill=when{tone==BadgeTone.Warm->NextTvStyle.SpecWarmFill;tone==BadgeTone.Cool->NextTvStyle.SpecCoolFill;tone==BadgeTone.Live->NextTvStyle.AccentBadge;onMedia->NextTvStyle.MediaChipFill;else->NextTvStyle.SpecNeutralFill}
 val stroke=when{tone==BadgeTone.Warm->NextTvStyle.SpecWarmStroke;tone==BadgeTone.Cool->NextTvStyle.SpecCoolStroke;tone==BadgeTone.Live->NextTvStyle.AccentText.copy(alpha=.45f);onMedia->NextTvStyle.MediaChipStroke;else->NextTvStyle.SpecNeutralStroke}
 val ink=when{tone==BadgeTone.Warm->NextTvStyle.SpecWarmText;tone==BadgeTone.Cool->NextTvStyle.SpecCoolText;tone==BadgeTone.Live->NextTvStyle.Live;onMedia->NextTvStyle.MediaText.copy(alpha=.82f);else->NextTvStyle.Muted}
 val height=19.dp*LocalDensity.current.fontScale
 if(tone==BadgeTone.Live)Row(modifier.height(height).padding(horizontal=horizontalPadding),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(5.dp)){
  Box(Modifier.size(5.dp).background(NextTvStyle.Live,RoundedCornerShape(50)))
  AppText(value,fontSize=fontSize,fontWeight=FontWeight.Bold,color=NextTvStyle.Live,maxLines=1)
 }else Box(modifier.height(height).then(if(bordered)Modifier.background(fill,shape).border(.75.dp,stroke,shape)else Modifier).padding(horizontal=horizontalPadding),contentAlignment=Alignment.Center){
  AppText(value,fontSize=fontSize,fontWeight=FontWeight.Bold,color=if(bordered)ink else if(onMedia)NextTvStyle.MediaMuted else NextTvStyle.Muted,maxLines=1)
 }
}
