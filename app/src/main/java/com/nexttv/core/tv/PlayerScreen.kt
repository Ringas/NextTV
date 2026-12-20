// SPDX-License-Identifier: GPL-3.0-only
// Next TV — player controls (Compose for TV).
@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class,androidx.tv.material3.ExperimentalTvMaterial3Api::class, androidx.compose.ui.ExperimentalComposeUiApi::class)
@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
package com.nexttv.core.tv

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.input.pointer.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.focus.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.*
import androidx.compose.ui.platform.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.*
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.tv.material3.Text
import com.nexttv.core.App
import com.nexttv.core.data.Channel
import com.nexttv.core.ui.Ui
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first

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
internal fun aspectSummary(mode:Int)=aspectName(mode)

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
