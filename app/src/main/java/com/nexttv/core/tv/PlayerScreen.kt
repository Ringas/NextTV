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
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.focus.*
import androidx.compose.ui.graphics.Color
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
import com.nexttv.core.ui.programmeCaption
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import kotlin.math.roundToInt

private const val EXIT_NOTICE="再按一次退出播放"
// 出画面后信息栏再停留的时长。
private const val INFO_AFTER_FIRST_FRAME_MS=5000L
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
 // 换台直接切到新台，不再保留上一画面：旧画面快照叠加与「保留画面」开关已移除。
 val keepFrame=false
 val emulator=remember{LaunchPolicy.isEmulator()}
 // A launch straight into playback must not keep the splash cover waiting for
 // the first frame: show the player shell and its connecting/error card at once.
 if(onLaunchReady!=null)SideEffect(onLaunchReady)
 androidx.activity.compose.ReportDrawnWhen{engine.rendered}
val digitCapacity=remember(app.channels.revision,app.channels.displayRevision){channelDigitCapacity(app.channels.displayChannels.maxOfOrNull{it.number}?:0)}
 val browserController=remember{BrowserController()}
 val root=remember{FocusRequester()};val actionFocus=remember{FocusRequester()}
 var bars by remember{mutableStateOf(true)};var actionsVisible by remember{mutableStateOf(false)};var side by remember{mutableStateOf(false)}
 var actionFocused by remember{mutableStateOf(false)}
 // 侧边栏分组只是“下次打开时停在哪”的记忆，不该是页面级 State：分组列长按移动时
 // 每换一组都重组整个播放页，会直接拖慢焦点跟手速度。
 val groupRef=remember(engine.current.id,engine.current.group){arrayOf<String?>(engine.current.group.takeIf{it.isNotBlank()})}
 var actionFocusPending by remember{mutableStateOf(false)}
 var dialog by remember{mutableStateOf("")};var notice by remember{mutableStateOf("")};var digits by remember{mutableStateOf("")}
 var tick by remember{mutableLongStateOf(System.currentTimeMillis())};var hudTick by remember{mutableLongStateOf(System.currentTimeMillis())};var deadline by remember{mutableLongStateOf(System.currentTimeMillis()+InteractionStyle.infoMillis)}
 // 切台到出画面之前信息栏不隐藏：等首帧（或失败）出现后再给 5 秒。
 var infoHold by remember{mutableStateOf(false)}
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
 // 回放里单击 OK 要等双击窗口结束才真正切换暂停，避免“双击呼出侧边栏”时
 // 第一下先弹出「已暂停/继续播放」提示。双击只负责呼出侧边栏，不碰播放状态。
 var okTapAt by remember{mutableLongStateOf(0L)}
 var okTapJob by remember{mutableStateOf<Job?>(null)}
 var zapHeld by remember{mutableStateOf(false)}
 fun cancelOkTap(){okTapJob?.cancel();okTapJob=null;okTapAt=0L}
 fun toggleReplayTapNotice(){notice=if(engine.player.togglePlaybackIntent())"继续播放"else"已暂停"}
 fun flushOkTap(){
  val job=okTapJob?:return
  okTapJob=null;job.cancel();okTapAt=0L
  if(engine.replay!=null&&!side&&!actionsVisible&&dialog.isBlank())toggleReplayTapNotice()
 }
 fun cancelPendingDigits(){digits="";digitGeneration++}
 fun showBars(focus:Boolean=false,deferActionFocus:Boolean=false){cancelPendingDigits();cancelOkTap();zapHeld=false;side=false;bars=true;infoHold=false;actionsVisible=focus;if(focus){consumeOkUp=false;longOk=false;if(deferActionFocus){actionFocusPending=true}else{actionFocusPending=false;requestActions++}}else actionFocusPending=false;deadline=System.currentTimeMillis()+if(focus)InteractionStyle.actionsMillis else InteractionStyle.infoMillis}
 fun hideBars(){bars=false;infoHold=false;actionsVisible=false;actionFocused=false;actionFocusPending=false;runCatching{root.requestFocus()}}
 fun openSide(){cancelPendingDigits();cancelOkTap();zapHeld=false;browserController.move=null;browserController.pending=0;bars=false;infoHold=false;actionsVisible=false;actionFocused=false;actionFocusPending=false;groupRef[0]=engine.current.groupName;sideGeneration++;side=true}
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
  "播放暂停"->{notice=if(engine.player.togglePlaybackIntent())"继续播放"else"已暂停"}
  "收藏"->{notice=if(app.prefs.toggleFavorite(engine.current))"已添加收藏"else"已取消收藏"}
  "返回直播"->{engine.returnLive();hideBars()}
 };deadline=System.currentTimeMillis()+InteractionStyle.actionsMillis}
 fun dismissOverlays(){cancelPendingDigits();cancelOkTap();zapHeld=false;browserController.move=null;browserController.pending=0;dialog="";side=false;bars=false;infoHold=false;actionsVisible=false;digits="";notice="";actionFocused=false;actionFocusPending=false;exitGate.reset();runCatching{root.requestFocus()}}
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
 LaunchedEffect(Unit){root.requestFocus();var lastMinute=System.currentTimeMillis()/60000;var lastClockMode=app.prefs.playerClockMode;var wasPreviewing=false
  while(true){
   if(!foregroundUi){delay(500);continue}
   val now=System.currentTimeMillis();tick=now
   val mode=app.prefs.playerClockMode
   val minute=now/60000
   if(mode!=lastClockMode){lastClockMode=mode;hudTick=now}
   if(mode==PLAYER_CLOCK_ALWAYS){if(minute!=lastMinute)hudTick=now}
   else if(mode==PLAYER_CLOCK_HOURLY||mode==PLAYER_CLOCK_HALF_HOURLY)hudTick=now
   lastMinute=minute
   // A227：长按滚台（A118）期间「还没落台」，谈不上出画——栏必须挂着；松手落台后
   // 再按「出画 + 5 秒」的通用规则收起来。出画前一直显示。
   val previewing=engine.zapPreview!=null
   if(wasPreviewing&&!previewing){infoHold=true;deadline=Long.MAX_VALUE}
   when(InfoBarAutoHidePolicy.phase(previewing,infoHold,engine.rendered,engine.error.isNotBlank())){
    InfoBarPhase.PREVIEWING->{
     // 首按也当一次「叫出信息栏」：按住时右下的台名/编号在滚，但栏本身得先显形。
     if(!wasPreviewing&&!side&&!actionsVisible&&dialog.isBlank()){bars=true;actionsVisible=false}
     deadline=Long.MAX_VALUE
    }
    InfoBarPhase.WAITING_FIRST_FRAME->deadline=Long.MAX_VALUE
    InfoBarPhase.COUNTDOWN->{
     if(infoHold){infoHold=false;deadline=now+INFO_AFTER_FIRST_FRAME_MS} else if(bars&&tick>=deadline&&dialog.isBlank())hideBars()
    }
   }
   wasPreviewing=previewing
   // Progress needs 4 Hz only while controls are visible; idle HUD is minute/1 Hz.
   delay(if(bars||actionsVisible)250 else 1000)
  }
 }
 LaunchedEffect(engine.tuneSerial){cancelPendingDigits();cancelOkTap();zapHeld=false;if(!side&&!actionsVisible&&dialog.isBlank()&&notice!=EXIT_NOTICE){bars=true;actionsVisible=false;infoHold=true;deadline=Long.MAX_VALUE}}
 LaunchedEffect(requestActions){if(requestActions>0){delay(60);runCatching{actionFocus.requestFocus()}}}
 LaunchedEffect(notice,exitNoticeEpoch){if(notice.isNotBlank()){delay(if(notice==EXIT_NOTICE)5000 else 1800);notice=""}}
 LaunchedEffect(digitGeneration,foregroundUi,side,actionsVisible,dialog){
  if(foregroundUi&&!side&&!actionsVisible&&dialog.isBlank()&&digits.isNotBlank()){
   val pending=digits;val generation=digitGeneration
   delay(CHANNEL_DIGIT_WAIT_MS)
   if(!foregroundUi||side||actionsVisible||dialog.isNotBlank()||generation!=digitGeneration||pending!=digits)return@LaunchedEffect
   // 号码是永久属性、允许空号：输入了不存在的号就落到最接近的台，而不是把按键吞掉。
   val c=app.channels.channelForNumber(pending.toIntOrNull()?:0);digits=""
   if(c!=null)engine.tune(c)else notice="未找到该频道"
  }
 }
 val latestPlayerBack by rememberUpdatedState<()->Unit>({back()})
 // Channel +/- bypasses Compose focus so the very first press after entering
 // playback always switches, instead of only revealing the info layer.
 val latestPlayerZap by rememberUpdatedState<(Int)->Boolean> { delta ->
  if(dialog.isBlank()&&!side&&!actionsVisible){engine.zap(delta);true}else false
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
  if(key.up&&consumeOkUp&&key.action==InputAction.CONFIRM){consumeOkUp=false;if(!longOk){if(engine.replay==null){openSide()}else{val pending=okTapJob;if(pending!=null&&pending.isActive){cancelOkTap();notice="";openSide()}else{okTapAt=android.os.SystemClock.uptimeMillis();okTapJob=scope.launch{delay(350);okTapJob=null;okTapAt=0L;if(engine.replay!=null&&!side&&!actionsVisible&&dialog.isBlank())toggleReplayTapNotice()}}}};longOk=false;return@onPreviewKeyEvent true}
  // A118：换台键按住/连按期间只滚信息栏；长按松手立即落台，快速点按等静默窗口结束再落台。
  if(!key.down&&zapDirection(key.action)!=null){if(zapHeld)engine.zapCommitNow()else engine.zapCommit();return@onPreviewKeyEvent true}
  if(!key.down){if(key.action==InputAction.LEFT||key.action==InputAction.RIGHT||key.action==InputAction.SEEK_FORWARD||key.action==InputAction.SEEK_BACKWARD)replayHold[0]=0;return@onPreviewKeyEvent false}
  if(key.down&&key.action!=InputAction.CONFIRM){flushOkTap();okTapAt=0L}
  if(key.action==InputAction.BACK){back();return@onPreviewKeyEvent true}
  if(key.action==InputAction.MENU){showBars(true);return@onPreviewKeyEvent true}
  if(key.action==InputAction.INFO){if(!bars)showBars(false);return@onPreviewKeyEvent true}
  if(consumeOkUp&&key.action==InputAction.CONFIRM){if(key.repeated&&!longOk){longOk=true;cancelOkTap();showBars(true,deferActionFocus=true)};return@onPreviewKeyEvent true}
  if(side){
  val horizontal=key.horizontal
  val resumed=(horizontal!=null||key.vertical)&&InteractionStyle.keyboardAfterPointer&&browserController.resumeVisible?.invoke()==true
  if(horizontal!=null){if(resumed)browserController.pending=horizontal else browserController.navigate(horizontal);return@onPreviewKeyEvent true}
  return@onPreviewKeyEvent resumed
 }
  if(actionFocused){deadline=System.currentTimeMillis()+InteractionStyle.actionsMillis;return@onPreviewKeyEvent false}
  if(key.space&&engine.replay!=null){if(!key.repeated)notice=if(engine.player.togglePlaybackIntent())"继续播放"else"已暂停";return@onPreviewKeyEvent true}
  if(key.digit==null)cancelPendingDigits()
  when(key.action){
   InputAction.UP,InputAction.PREVIOUS_CHANNEL->{zapHeld=key.repeated;engine.zapScroll(-1);true}
   InputAction.DOWN,InputAction.NEXT_CHANNEL->{zapHeld=key.repeated;engine.zapScroll(1);true}
   InputAction.LEFT,InputAction.RIGHT->{val direction=key.horizontal!!;if(engine.replay!=null){seekStep((if ((context as TvActivity).pointerNavigation) -direction else direction),key.repeated)}else if(engine.switchRoute(direction))notice=engine.routeLabel;true}
   InputAction.CONFIRM->{consumeOkUp=true;longOk=false;true}
   InputAction.PLAY_PAUSE->{notice=if(engine.player.togglePlaybackIntent())"继续播放"else"已暂停";true}
   InputAction.SEEK_FORWARD->{if(engine.replay!=null)seekStep(1,key.repeated);true}
   InputAction.SEEK_BACKWARD->{if(engine.replay!=null)seekStep(-1,key.repeated);true}
   else->{val digit=key.digit;if(digit!=null){if(!key.repeated){digits=appendChannelDigit(digits,digit,digitCapacity);digitGeneration++};true}else false}
  }
 }.focusable()){
  // A103：视频层三档自愈的桥——会话判断"塌了"，真正的重建动作留在持有
  // SurfaceView 的这一层，全程不拉流、不重建播放器。
  val videoPlaneBridge=remember(engine){VideoPlaneBridge()}
  DisposableEffect(engine,videoPlaneBridge){engine.videoPlaneRecovery={tier->videoPlaneBridge.recoverPlane(tier)};engine.videoPlaneProbeBlank={done->videoPlaneBridge.probeVideoBlank(done)};onDispose{engine.videoPlaneRecovery=null;engine.videoPlaneProbeBlank=null}}
  // A103 P1：4K 的 50fps 素材把显示模式对到 50Hz；离开播放页恢复默认。
  // A215：判定改用「这条线路是/曾是超高清」的粘性信号（videoPinSize），不再跟
  // engine.uhd 走。uhd 在换线路、原地重试时会瞬间回落 false，跟着它切模式就等于
  // 在 4K 流重绑 surface 的同一刻把窗口从 50Hz 切回 60Hz——那一帧的显示模式切换会
  // 让 SurfaceView 重建成黑/花屏一瞬，而且 4K 频道换线时会来回抖。只有换台到真正
  // 1080p 的台（uhdPin 被清、prePin 为空）才恢复默认。
  val playerActivity=context as? TvActivity
  val uhdDisplay=engine.uhd||engine.videoPinSize!=null
  val videoFrameRate=engine.videoFrameRate
  LaunchedEffect(uhdDisplay,videoFrameRate,playerActivity){DisplayModeAligner.align(playerActivity,uhdDisplay,videoFrameRate)}
  DisposableEffect(playerActivity){onDispose{DisplayModeAligner.align(playerActivity,false)}}
  PlaybackVideoFrame(engine.aspect,engine.videoAspect){
   // True hardware UHD only: never pin Surface on emulator or when software is
   // chosen/active. Emulator uses TextureView so frames actually composite.
   // A227：判据从 `engine.uhd` 换成 `videoPinSize != null`。`uhd` 要等
   // onVideoSizeChanged 才为真，那时解码器早已按 1080p 绑好 Surface——4K 的
   // 钉尺寸必须发生在 attach 之前才有效，否则就是本轮日志里那条
   // `pinned=none → 首帧 → pin learned → configure`（闪一下 + 开局掉帧）。
   val wantSoftware=engine.selectedDecoderId=="software"||engine.softwareVideoDecoder
   PlaybackVideoSurface(
    engine.player,engine.aspect,engine.videoAspect,
    generation=engine.tuneSerial,rendered=engine.rendered,
    videoWidth=engine.videoWidth,videoHeight=engine.videoHeight,
    videoFrameRate=videoFrameRate,
    forceSurface=engine.videoPinSize!=null&&!emulator&&!wantSoftware,
    preferTexture=emulator,
    pinSize=engine.videoPinSize,
    bridge=videoPlaneBridge,
   )
  }
  Box(Modifier.fillMaxSize().pointerInput(Unit){awaitPointerEventScope{var secondaryHeld=false;while(true){val event=awaitPointerEvent(PointerEventPass.Initial);if(event.type==PointerEventType.Press&&event.buttons.isSecondaryPressed){secondaryHeld=true;showBars(true)};if(secondaryHeld){event.changes.forEach{it.consume()};if(event.type==PointerEventType.Release)secondaryHeld=false};if(actionsVisible&&(event.type==PointerEventType.Press||event.type==PointerEventType.Scroll))deadline=System.currentTimeMillis()+InteractionStyle.actionsMillis}}}.pointerInput(side,bars){detectTapGestures(onLongPress={showBars(true)},onTap={if(side||actionsVisible)dismissOverlays()else openSide()})})
  // 只认 engine.loading：以前还挂着 `ready&&!rendered`，等于明明已经就绪、只等
  // 第一帧上屏，转圈还继续盖着。直播 HLS 上 READY 通常早于首帧几十到两百毫秒，
  // 这段时间画面其实马上就来，转圈反而让人以为还在连。收掉后最多黑一小段。
  if(engine.loading&&!(engine.quietRecovery&&engine.surfaceHasFrame)&&engine.error.isBlank())Column(Modifier.align(Alignment.Center).widthIn(max=620.dp).padding(horizontal=28.dp,vertical=22.dp),horizontalAlignment=Alignment.CenterHorizontally){if(app.prefs.reduceMotion)AppText("◌",fontSize=InteractionStyle.title,color=NextTvStyle.MediaText)else TvLoadingRing(Modifier.size(42.dp));AppText("正在连接…",fontSize=InteractionStyle.body,color=NextTvStyle.MediaText,modifier=Modifier.padding(top=12.dp))}
  if(engine.error.isNotBlank()){
   val errorTitle=playbackErrorTitle(engine.error)
   Column(Modifier.align(Alignment.Center).widthIn(max=620.dp).readingSurface(RoundedCornerShape(InteractionStyle.panelRadius)).padding(horizontal=28.dp,vertical=22.dp),horizontalAlignment=Alignment.CenterHorizontally){
    AppText(errorTitle,textAlign=androidx.compose.ui.text.style.TextAlign.Center,color=NextTvStyle.Error,fontSize=InteractionStyle.body)
   }
  }
  if(bars&&dialog!="播放详情"){
  Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().height((LocalConfiguration.current.screenHeightDp*.42f).dp).playerScrim())
  PlayerBottomBar(engine,tick,actionsVisible,actionFocus,onActionFocus={actionFocused=it;if(it){consumeOkUp=false;longOk=false;actionFocusPending=false}},onAction={perform(it)},modifier=Modifier.align(Alignment.BottomCenter).onSizeChanged{bottomPanelHeight=it.height})
 }
  val clockMode=app.prefs.playerClockMode
  // A clock the viewer explicitly turned on is not an action overlay: information
  // panels (side rail, dialogs, channel digits) must not make it disappear.
  if(engine.error.isBlank())engine.uhdNote?.let{note->PlayerCenterNotice(note,Modifier.align(Alignment.Center).padding(horizontal=36.dp))}
  // A122：自动跳台的说明用常规提示卡；跳到的那台一出画就撤下。
  if(engine.error.isBlank())engine.autoHopNote?.let{note->PlayerCenterNotice(note,Modifier.align(Alignment.Center).padding(horizontal=36.dp))}
  if(engine.error.isBlank()&&engine.ready&&playerClockVisible(clockMode,hudTick))PlayerPersistentHud(hudTick,Modifier.align(Alignment.TopEnd).padding(top=18.dp,end=26.dp))
  if(side)key(engine.current.sourceId,sideGeneration){ChannelSidePanel(engine.current,groupRef[0],sideGeneration,onGroup={groupRef[0]=it},onSelect={if(it.id!=engine.current.id)engine.tune(it);side=false;root.requestFocus()},controller=browserController,onCloseAll={dismissOverlays()},playingReplay=engine.replay!=null,playingPaused=engine.ready&&!engine.player.playWhenReady,onProgram={c,p->if(engine.playReplay(c,p)){side=false;root.requestFocus()}else if(System.currentTimeMillis() in p.start until p.stop){engine.tune(c);side=false;root.requestFocus()}else if(p.desc.isNotBlank()){selectedProgram=p;dialog="节目详情"}else notice=if(p.start>System.currentTimeMillis())"节目尚未开始"else"该节目暂不支持回放"},modifier=Modifier.align(Alignment.CenterStart))}
  if(!actionsVisible)seekFeedback?.let{ReplaySeekOverlay(it,Modifier.align(Alignment.BottomCenter))}
  if(digits.isNotBlank())AppText(
   digits,modifier=Modifier.align(Alignment.Center),color=NextTvStyle.MediaText,fontSize=InteractionStyle.displayLarge,
   fontWeight=FontWeight.Bold,shadow=androidx.compose.ui.graphics.Shadow(Color.Black,androidx.compose.ui.geometry.Offset(0f,1f),4f))
  if(notice==EXIT_NOTICE)ExitNotice(notice)
  else if(notice.isNotBlank())AppText(notice,textAlign=androidx.compose.ui.text.style.TextAlign.Center,color=NextTvStyle.Text,fontSize=InteractionStyle.body,modifier=Modifier.align(Alignment.BottomCenter).padding(bottom=if(bars)with(LocalDensity.current){bottomPanelHeight.toDp()}+12.dp else LocalConfiguration.current.screenHeightDp.dp*.12f).readingSurface(RoundedCornerShape(InteractionStyle.radius)).padding(horizontal=18.dp,vertical=12.dp))
 }
 when(dialog){
  "节目详情"->TvDialog(selectedProgram?.title?:"节目信息",{dismissOverlays()}){
   val p=selectedProgram
   Column(Modifier.weight(1f,false).appVerticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(10.dp)){
    AppText(p?.let{Ui.hhmm(it.start)+"—"+Ui.hhmm(it.stop)}.orEmpty(),color=NextTvStyle.Muted,fontSize=InteractionStyle.caption)
    AppText(p?.desc?.ifBlank{"暂无节目简介"}.orEmpty(),color=NextTvStyle.Text,fontSize=InteractionStyle.body)
    val upcoming=p!=null&&p.start>System.currentTimeMillis()
    AppText(if(upcoming)"节目尚未开始"else "该节目暂无可用回放",color=if(upcoming)NextTvStyle.AccentText else NextTvStyle.Muted,fontSize=InteractionStyle.caption)
   }
  }
  "播放详情"->PlaybackDetailsDialog(engine,onDismiss={dismissOverlays()})
  // A115：去掉「自动」。观众在这一层只关心一件事——这台现在到底在用哪个解码器，
  // 所以焦点直接落在实际在用的那一项（软/硬），不再从一句「自动」开始猜。
  "解码选择"->ChoiceDialog("解码方式",engine.decoderChoices().map{ChoiceOption(it.id,it.label,it.detail,it.enabled)},engine.actualDecoderId,onDismiss={dismissOverlays()},uniformRows=true){id->val changed=engine.selectDecoder(id);dismissOverlays();if(changed)showBars(false)}
  "线路选择"->RouteChoiceDialog(engine,onDismiss={dismissOverlays()}){id->val changed=engine.chooseRoute(id.toInt());dismissOverlays();if(changed){showBars(false);notice=engine.routeLabel}}
  // A115：音轨同样去掉「自动」，焦点落在当前真正在播的那条；没有可用音轨时
  // 退到第一条设备支持的，免得焦点落在「暂不支持」上。
  "音轨选择"->{val tracks=engine.audioChoices();ChoiceDialog("音轨选择",tracks.map{ChoiceOption(it.id,it.label,it.detail,it.supported)},tracks.firstOrNull{it.selected}?.id?:tracks.firstOrNull{it.supported}?.id,onDismiss={dismissOverlays()},uniformRows=true){id->tracks.firstOrNull{it.id==id}?.let{engine.selectAudio(it.group,it.index)};dismissOverlays()}}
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

@Composable private fun PlayerCenterNotice(text:String,modifier:Modifier=Modifier){
 AppText(text,textAlign=androidx.compose.ui.text.style.TextAlign.Center,color=NextTvStyle.Text,fontSize=InteractionStyle.body,modifier=modifier.widthIn(max=620.dp).readingSurface(RoundedCornerShape(InteractionStyle.panelRadius)).padding(horizontal=24.dp,vertical=14.dp))
}

@Composable private fun PlayerBottomBar(engine:PlaybackSession,now:Long,actionsVisible:Boolean,action:FocusRequester,onActionFocus:(Boolean)->Unit,onAction:(String)->Unit,modifier:Modifier=Modifier){
 val app=App.get();val c=engine.current;val pair=app.epg.nowNext(c);val current=engine.replay?:pair.first
 // A118：连按滚动期间只在信息栏滚目标台的编号+台名，播放器不动（第一下已经在起播，不撤）。
 val preview=engine.zapPreview
 // 回放时主标题就是回放的那档节目，副标题不预报「接下来」（回放期间说直播的下一个节目只会让人误解）。
 val caption=if(engine.replay!=null)com.nexttv.core.ui.ProgrammeCaption(current?.title?:com.nexttv.core.ui.ProgrammeCaption.EMPTY.title,null)else programmeCaption(app.epg.programsFor(c),System.currentTimeMillis())
 val scale=InteractionStyle.uiScale
 val replaySeek=remember{FocusRequester()}
 val replayInput=remember(engine.replay?.start){ReplayTimelineInput()}
 val replayActionReturn=remember(engine.replay?.start){arrayOf(action)}
 val textMeasurer=androidx.compose.ui.text.rememberTextMeasurer()
 val badgeStyle=androidx.tv.material3.LocalTextStyle.current.copy(fontSize=InteractionStyle.micro,fontWeight=FontWeight.Bold,fontFamily=MiSansFamily,lineHeight=InteractionStyle.micro*1.4f)
 val routeDigits=remember(app.channels.revision){app.channels.channels.maxOfOrNull{it.playbackRoutes.size}?.toString()?.length?:1}
 val density=LocalDensity.current
 val facts=playbackIdentityFacts(engine.visibleRouteCount,engine.routeBadgeIndex,engine.player.videoFormat?.height?:0,engine.player.audioFormat?.channelCount?:0,engine.bytesPerSecond.takeIf{it>0||engine.player.videoFormat!=null||engine.player.audioFormat!=null})
 // 徽标内边距必须按字号缩放，而且要从量到的文字宽度里实实在在算出去：
 // 之前写死 +13.dp，而内部 horizontalPadding 是 6.dp*scale，130% 字号下
 // 内边距 15.6.dp 已经吃掉了那 13.dp，「2/2」这种数字更宽的串就被裁掉一位，
 // 「1/2」因为数字 1 窄一点反而刚好塞得下——这就是同一行徽标有的能显示、
 // 有的显示不全的原因。
 val badgePad=6.dp*scale
 val factWidths=remember(textMeasurer,badgeStyle,density,routeDigits,facts,badgePad){
  // 每格宽度取「可能出现的最大值」和「此刻真实字符串」里较宽的那个。只按样本量
  // 不够：样本用数字 8 排，「线路 4/12」「5.1」「888.8 KB/s」都可能更宽；量宽时
  // 若字体与渲染不一致（MiSans 的数字比系统无衬线略宽），就会把「1/2」裁成「1/」。
  val samples=listOf(listOf("8".repeat(routeDigits)+"/"+"8".repeat(routeDigits)),listOf("1080P","1440P","4K"),listOf("立体声","单声道","5.1","7.1","6声道"),listOf("888.8 MB/s","8888 KB/s","88.8 GB/s"))
  samples.mapIndexed{i,sample->
   val widest=with(density){
    val sampleWidth=sample.maxOf{textMeasurer.measure(it,badgeStyle).size.width}
    val actualWidth=textMeasurer.measure(facts[i],badgeStyle).size.width
    maxOf(sampleWidth,actualWidth).toDp()
   }
   widest+badgePad*2+4.dp
  }
 }
 val timelineDuration=engine.player.duration.takeIf{it>0}?:current?.let{it.stop-it.start}?:0L
 BoxWithConstraints(modifier.fillMaxWidth()){
  val panelWidth=maxWidth*playerPanelFraction(maxWidth.value)
  val bottomInset = (maxHeight * .035f).coerceIn(14.dp, 26.dp)
  val infoPadding = (maxHeight * .017f).coerceIn(9.dp, 12.dp)
  Column(Modifier.align(Alignment.BottomCenter).width(panelWidth).padding(bottom=bottomInset).replayTimelineInput(replayInput,engine.replay!=null&&actionsVisible).onFocusChanged{onActionFocus(it.hasFocus)}.focusGroup().padding(horizontal=0.dp).padding(top=infoPadding,bottom=if(actionsVisible)9.dp else infoPadding)){
   BoxWithConstraints(Modifier.fillMaxWidth()){
    val gap=17.dp
    val uiScale=scale.coerceIn(1f,1.3f)
    val logoMetrics=remember(maxWidth.value,scale){infoLogoSize(maxWidth.value,scale)}
    val baseLogoWidth=logoMetrics.width.dp
    val baseLogoHeight=logoMetrics.height.dp
    // 四个徽标之间有 3 个 4 dp 的间距，起始还有 8 dp 的 padding。以前只留了
    // 9 dp，字号一大、每个徽标都变宽，间距就把最右边那颗挤出去，「立体声」
    // 被压成省略号。这里把间距如实算进去。
    val badgeGap=4.dp
    val logoTextGap=10.dp*uiScale
    val fixedIdentityWidth=factWidths.fold(0.dp){sum,v->sum+v}+badgeGap*3+8.dp+logoTextGap
    val clockWidth=132.dp*scale
    val minProgrammeWidth=200.dp*scale
    val minLogoWidth=48.dp*uiScale
    val availableLogoWidth=maxWidth-fixedIdentityWidth-clockWidth-gap*2-minProgrammeWidth
    val logoWidth=if(availableLogoWidth>=minLogoWidth)minOf(baseLogoWidth,availableLogoWidth)else baseLogoWidth
    val logoRatio=if(baseLogoWidth>0.dp)(logoWidth/baseLogoWidth).coerceIn(0f,1f)else 1f
    val logoHeight=baseLogoHeight*logoRatio
    val identityWidth=fixedIdentityWidth+logoWidth
    val programmeWidth=maxWidth-identityWidth-clockWidth-gap*2
    val identityHeight=64.dp*scale
    val identity:@Composable (Modifier)->Unit={m->
     Row(m.height(identityHeight),verticalAlignment=Alignment.CenterVertically){
      PlayerLogo(preview?:c,Modifier.width(logoWidth).height(logoHeight),alignment=Alignment.CenterStart)
      Column(Modifier.weight(1f).height(identityHeight).padding(start=logoTextGap),verticalArrangement=Arrangement.Center){
       AppText(Ui.displayName((preview?:c).name),Modifier.fillMaxWidth().height(30.dp*scale),fontSize=InteractionStyle.subheading*1.15f,fontWeight=FontWeight.SemiBold,color=NextTvStyle.MediaText,maxLines=1,overflow=TextOverflow.Ellipsis,lineHeight=InteractionStyle.subheading*1.15f*1.2f)
       Row(Modifier.padding(top=3.dp*scale).height(20.dp*scale),horizontalArrangement=Arrangement.spacedBy(4.dp),verticalAlignment=Alignment.CenterVertically){
        val descriptions=listOf("${engine.routeLabel}，共 ${engine.visibleRouteCount} 条","分辨率 ${facts[1]}","声道 ${facts[2]}","接收速率 ${facts[3]}")
        facts.forEachIndexed{i,value->Box(Modifier.width(factWidths[i]).fillMaxHeight().semantics(mergeDescendants=true){contentDescription=descriptions[i]},contentAlignment=Alignment.CenterStart){InfoBadge(value,tone=when{i==1&&(value.contains("4K")||value.contains("8K"))->BadgeTone.Warm;i==1->BadgeTone.Cool;i==2&&(engine.player.audioFormat?.channelCount?:0)>2->BadgeTone.Cool;else->BadgeTone.Neutral},modifier=Modifier.fillMaxWidth(),horizontalPadding=if(i==3)0.dp else badgePad,bordered=i<3,onMedia=true)}}
       }
      }
     }
    }
    val programme:@Composable (Modifier)->Unit={m->
     Column(m){
      // A128/A129：主标题只说现在，副标题说接下来；副标题里当前时间段与接下来之间用「·」区分。
      AppText(caption.title,Modifier.fillMaxWidth().height(27.dp*scale),fontSize=InteractionStyle.heading,fontWeight=FontWeight.SemiBold,color=NextTvStyle.MediaText,maxLines=1,overflow=TextOverflow.Ellipsis,lineHeight=InteractionStyle.heading*1.1f)
      Row(Modifier.fillMaxWidth().padding(top=3.dp*scale).height(20.dp*scale),verticalAlignment=Alignment.CenterVertically){
       if(current!=null){val liveNow=engine.replay==null&&!(engine.ready&&!engine.player.playWhenReady)
       InfoBadge(if(engine.ready&&!engine.player.playWhenReady)"已暂停"else if(engine.replay!=null)"回放中"else"直播中",tone=if(liveNow)BadgeTone.Live else BadgeTone.Neutral,onMedia=true);AppText("${Ui.hhmm(current.start)}–${Ui.hhmm(current.stop)}",Modifier.padding(start=7.dp),fontSize=InteractionStyle.captionSmall,color=NextTvStyle.MediaMuted,maxLines=1)}
       if(caption.hasNext){
        if(current!=null)AppText("·",Modifier.padding(start=7.dp),fontSize=InteractionStyle.captionSmall,color=NextTvStyle.MediaMuted,maxLines=1)
        AppText(caption.next.orEmpty(),Modifier.weight(1f).padding(start=7.dp),fontSize=InteractionStyle.captionSmall,color=NextTvStyle.MediaMuted,maxLines=1,overflow=TextOverflow.Ellipsis)
       }
      }
      val progress=if(engine.replay!=null)playbackFraction(engine.player.currentPosition,timelineDuration)else programmeProgress(current,now)
      if(engine.replay!=null)ReplayTimeline(engine.player.currentPosition,timelineDuration,actionsVisible,replaySeek,replayInput,returnToAction={runCatching{replayActionReturn[0].requestFocus()}},onSeek={engine.seekReplay(it)},modifier=Modifier.fillMaxWidth().padding(top=5.dp).height(3.dp))
      // A124：轨和进度要等这一轮真的出画再出现。以前只要节目单算得出 percentage 就先
 // 画一条走起来的进度条，观众看到「进度在跑、画面还是黑的」，像是卡住了。
 else Box(Modifier.fillMaxWidth().padding(top=5.dp).height(3.dp).background(if(current==null||!engine.rendered)Color.Transparent else NextTvStyle.MediaTrack,androidx.compose.foundation.shape.CircleShape)){if(current!=null&&engine.rendered)Box(Modifier.fillMaxWidth(progress).fillMaxHeight().background(NextTvStyle.MediaFill,androidx.compose.foundation.shape.CircleShape))}
     }
    }
    val clock:@Composable (Modifier)->Unit={m->Column(m.height(identityHeight),horizontalAlignment=Alignment.End,verticalArrangement=Arrangement.Center){
      AppText(Ui.hhmm(now),Modifier.fillMaxWidth(),fontSize=InteractionStyle.clock,fontWeight=FontWeight.SemiBold,color=NextTvStyle.MediaText,maxLines=1,textAlign=androidx.compose.ui.text.style.TextAlign.End,lineHeight=InteractionStyle.clock)
      AppText("${Ui.weekday(now)} ${Ui.monthDay(now)}",Modifier.fillMaxWidth().padding(top=2.dp*scale),fontSize=InteractionStyle.captionSmall,fontWeight=FontWeight.Medium,color=NextTvStyle.MediaMuted,maxLines=1,textAlign=androidx.compose.ui.text.style.TextAlign.End)
    }}
    if(programmeWidth<200.dp*scale)Column(Modifier.fillMaxWidth(),verticalArrangement=Arrangement.spacedBy(9.dp)){
     Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){identity(Modifier.weight(1f));clock(Modifier.width(clockWidth).padding(start=8.dp))}
     programme(Modifier.fillMaxWidth())
    }else Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(gap),verticalAlignment=Alignment.Top){identity(Modifier.width(identityWidth));programme(Modifier.weight(1f));clock(Modifier.width(clockWidth))}
   }
   if(actionsVisible){
    val activity=LocalActivity.current as TvActivity
    DisposableEffect(activity){onDispose{activity.quickActionsPointerRegion=null}}
    Box(Modifier.fillMaxWidth().padding(top=4.dp).height(1.dp).background(NextTvStyle.MediaLine,androidx.compose.foundation.shape.CircleShape))
    Row(Modifier.fillMaxWidth()
     .onGloballyPositioned{activity.quickActionsPointerRegion=it.boundsInWindow()}
     .horizontalScroll(rememberScrollState(),flingBehavior=appFlingBehavior()).padding(vertical=4.dp),horizontalArrangement=Arrangement.spacedBy(7.dp)){
     val actions=buildList{if(engine.replay!=null){add("返回直播")}else if(engine.visibleRouteCount>1)add("线路");add("音轨");add("画幅");add("收藏");add("解码");add("详情");add("主页")}
     val playing=engine.player.playWhenReady
     val favorite=app.prefs.isFavorite(c)
     actions.forEachIndexed{i,id->key(id){
      val label=when(id){"解码"->"解码方式";"线路"->engine.routeLabel;"播放暂停"->if(playing)"暂停"else"继续播放";"收藏"->if(favorite)"取消收藏"else"添加收藏";"画幅"->"画幅";"返回直播"->"返回直播";else->id}
      val description=when(id){"解码"->"解码方式";"线路"->"当前 ${engine.routeLabel}，共 ${engine.visibleRouteCount} 条";"播放暂停"->if(playing)"暂停播放"else"继续播放";"收藏"->if(favorite)"取消收藏"else"添加收藏";"画幅"->"当前${aspectSummary(engine.aspect)}，按 OK 更改";"返回直播"->"返回直播";else->id}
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
   AppText(label,fontSize=InteractionStyle.caption,fontWeight=FontWeight.Medium,color=if(focused)NextTvStyle.MediaText else NextTvStyle.MediaMuted,maxLines=1,overflow=TextOverflow.Clip,textAlign=androidx.compose.ui.text.style.TextAlign.Center)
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
 val fill=when{tone==BadgeTone.Warm->if(onMedia)NextTvStyle.MediaWarmFill else NextTvStyle.SpecWarmFill;tone==BadgeTone.Cool->if(onMedia)NextTvStyle.MediaCoolFill else NextTvStyle.SpecCoolFill;tone==BadgeTone.Live->NextTvStyle.AccentBadge;onMedia->NextTvStyle.MediaChipFill;else->NextTvStyle.SpecNeutralFill}
 val stroke=when{tone==BadgeTone.Warm->if(onMedia)NextTvStyle.MediaWarmStroke else NextTvStyle.SpecWarmStroke;tone==BadgeTone.Cool->if(onMedia)NextTvStyle.MediaCoolStroke else NextTvStyle.SpecCoolStroke;tone==BadgeTone.Live->NextTvStyle.AccentText.copy(alpha=.45f);onMedia->NextTvStyle.MediaChipStroke;else->NextTvStyle.SpecNeutralStroke}
 val ink=when{tone==BadgeTone.Warm->if(onMedia)NextTvStyle.MediaWarmText else NextTvStyle.SpecWarmText;tone==BadgeTone.Cool->if(onMedia)NextTvStyle.MediaCoolText else NextTvStyle.SpecCoolText;tone==BadgeTone.Live->if(onMedia)NextTvStyle.MediaLive else NextTvStyle.Live;onMedia->NextTvStyle.MediaText.copy(alpha=.82f);else->NextTvStyle.Muted}
 val height=19.dp*InteractionStyle.uiScale
 if(tone==BadgeTone.Live)Row(modifier.height(height).padding(horizontal=horizontalPadding),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(5.dp)){
  Box(Modifier.size(5.dp).background(ink,RoundedCornerShape(50)))
  AppText(value,fontSize=fontSize,fontWeight=FontWeight.Bold,color=ink,maxLines=1,overflow=androidx.compose.ui.text.style.TextOverflow.Visible)
 }else Box(modifier.height(height).then(if(bordered)Modifier.background(fill,shape).border(.75.dp,stroke,shape)else Modifier).padding(horizontal=horizontalPadding),contentAlignment=Alignment.Center){
  AppText(value,fontSize=fontSize,fontWeight=FontWeight.Bold,color=if(bordered)ink else if(onMedia)NextTvStyle.MediaMuted else NextTvStyle.Muted,maxLines=1,overflow=androidx.compose.ui.text.style.TextOverflow.Visible)
 }
}

/**
 * A118：这几个按键是「按住连续切台」的入口。
 *
 * 换成 [PlaybackSession.zapScroll] 之后语义变成：按下（含重复）只滚信息栏的
 * 台名与编号，松手（ACTION_UP）才调 [PlaybackSession.zapCommit] 真正落台，
 * 所以按住一路滚到目标台时中间不会闪台。返回 null 表示不是换台键。
 */
private fun zapDirection(action:InputAction?):Int?=when(action){
 InputAction.UP,InputAction.PREVIOUS_CHANNEL->-1
 InputAction.DOWN,InputAction.NEXT_CHANNEL->1
 else->null
}
