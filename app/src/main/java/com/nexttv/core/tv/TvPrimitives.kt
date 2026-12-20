@file:OptIn(androidx.tv.material3.ExperimentalTvMaterial3Api::class, androidx.compose.foundation.layout.ExperimentalLayoutApi::class, androidx.compose.ui.ExperimentalComposeUiApi::class, androidx.compose.foundation.ExperimentalFoundationApi::class)
package com.nexttv.core.tv

import android.view.Gravity

import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.paneTitle

import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.relocation.*
import androidx.compose.ui.layout.onSizeChanged
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.ui.input.pointer.*
import androidx.compose.ui.input.key.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.Job
import androidx.compose.foundation.interaction.*
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick as semanticsOnClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.heading
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.*
import androidx.compose.ui.focus.*
import androidx.compose.ui.input.key.*
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.graphics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.*
import androidx.compose.ui.window.Dialog
import androidx.tv.material3.*

object NextTvStyle {
 // Shared reactive semantic colours: the theme switches without recreating playback.
 private val light get()=com.nexttv.core.App.get().prefs.lightTheme
 val IsLight get()=light
 private fun tone(dark:Long,pale:Long)=Color(if(light)pale else dark)
 // Nocturne: one near-black canvas, two graphite surface levels and an ivory interaction ink.
 // Channel cards carry artwork colour; page canvas and chrome stay monochrome.
 val Background get()=tone(0xFF0A0C10,0xFFF4F5F7)
 // The home canvas is the app canvas; keep them the same source so they cannot drift.
 val Home get()=Background
 val Text get()=tone(0xFFF4F6F8,0xFF101318)
 val Muted get()=tone(0xFF98A1AE,0xFF5F6875)
 val AccentText get()=tone(0xFFB9D0FF,0xFF1D4F9E)
 val MediaBadge get()=tone(0xD9161A20,0xE6FFFFFF)
 val QrInk=Color(0xFF1D2633)
 val Disabled get()=tone(0xFF7C8694,0xFF667085)
 val Accent get()=tone(0xFF7FA8FF,0xFF2F5FBD)
 val Stroke get()=tone(0xFF2A303A,0xFFD7DDE5)
 val Focus get()=tone(0x24F4EFE6,0x24101318)
 val Selected get()=tone(0xFF222831,0xFFEAF0F7)
 val RowSelected get()=tone(0x17F3EFE6,0x1A101318)
 val SettingFocus get()=tone(0x12F3EFE6,0x0C101318)
 // 焦点环与选中指示同用交互墨,不再单独引入色相。
 val FocusRing get()=InteractionInk
 val DangerFocusFill get()=tone(0x2EFF8A80,0x1FA32B22)
 val Surface get()=tone(0xFF1B2028,0xFFFFFFFF)
 val Button get()=tone(0xFF222831,0xFFEEF1F5)
 val Pressed get()=tone(0xFF2A303A,0xFFDDE3EA)
 val DisabledSurface get()=tone(0xFF15181E,0xFFEDF1F6)
 val Divider get()=tone(0xFF232832,0xFFDCE3EC)
 val Badge get()=tone(0xFF252B34,0xFFE9EFF7)
 val ChannelNumber get()=tone(0xFF20252D,0xFFDDE7F2)
 val AccentBadge get()=tone(0xFF1B2B44,0xFFE3EDFF)
 val PlayerInfoBorder get()=tone(0x26FFFFFF,0xFFD7DDE5)
 val PlayerProgressTrack get()=tone(0x33FFFFFF,0xFFD7DDE5)
 val PlayerProgressFill get()=tone(0xFFF3EFE6,0xFF24364D)
 val SpecNeutralFill get()=tone(0x14FFFFFF,0x121B2A3A)
 val SpecNeutralStroke get()=tone(0x26FFFFFF,0x2B1B2A3A)
 // 播放详情底板：深色保持半透明白，浅色换成浅灰卡面与可见描边，避免白底上看不见分区。
 val DetailCardFill get()=tone(0x0FFFFFFF,0xFFF7F8FA)
 val DetailCardStroke get()=tone(0x1AFFFFFF,0xFFDCE3EC)
 val DetailTrack get()=tone(0x14FFFFFF,0xFFE4E9F0)
 val PhasePrepare get()=tone(0xFFF0D9A8,0xFFC9862B)
 val PhasePull get()=tone(0xFF7FA8FF,0xFF3B6FC4)
 val PhaseFrame get()=tone(0xFFB9D0FF,0xFF3C7FA8)
 val SpecWarmFill get()=tone(0x1FFFF4D6,0xFFFFF1DF)
 val SpecWarmStroke get()=tone(0x4DFFCF80,0xFFE2A45D)
 val SpecWarmText get()=tone(0xFFF0D9A8,0xFF8A4B00)
 val SpecCoolFill get()=tone(0x1FA9C4FF,0xFFE6F2FF)
 val SpecCoolStroke get()=tone(0x4DA9C4FF,0xFF7EA9D8)
 val SpecCoolText get()=tone(0xFFB9D0FF,0xFF0B4F9E)
 val LatencyGood get()=tone(0xFF86D7A2,0xFF1D7A45)
 val LatencyFair get()=tone(0xFFF0C36A,0xFF946200)
 val LatencySlow get()=tone(0xFFFF8A80,0xFFB33A30)
 val Error get()=tone(0xFFFF8A80,0xFFA32B22)
 // 交互墨:焦点环/选中指示/激活文字的统一墨色,暗主题为象牙、亮主题为石墨。
 val InteractionInk get()=tone(0xFFF3EFE6,0xFF20242B)
 val Live get()=tone(0xFFFF5F57,0xFFC63A35)
 val TabActive get()=InteractionInk
 val OnTabActive get()=tone(0xFF0A0C10,0xFFF7F8FA)
 val Scrim get()=tone(0x99000000,0x52000000)
 val DialogShadowAmbient get()=tone(0x59000000,0x1F000000)
 val DialogShadowSpot get()=tone(0x73000000,0x2E000000)
 val DialogShadowElevation get()=if(light)10.dp else 18.dp
 // Player chrome sits on a cinematic black scrim in both themes, so it never follows theme ink.
 val MediaText=Color(0xFFF4F6F8)
 val MediaMuted=Color(0xB8FFFFFF)
 val MediaLine=Color(0x3DFFFFFF)
 val MediaTrack=Color(0x47FFFFFF)
 val MediaFill=Color(0xFFF3EFE6)
 val MediaFocus=Color(0x24FFFFFF)
 val MediaPressed=Color(0x38FFFFFF)
 val MediaChipFill=Color(0x1FFFFFFF)
 val MediaChipStroke=Color(0x47FFFFFF)
 // 视频上的 tone 徽记与加载层：以暗色主题在视频上的观感冻结，任何主题都不翻转。
 val MediaAccent=Color(0xFF7FA8FF)
 val MediaLive=Color(0xFFFF5F57)
 val MediaWarmFill=Color(0x1FFFF4D6)
 val MediaWarmStroke=Color(0x4DFFCF80)
 val MediaWarmText=Color(0xFFF0D9A8)
 val MediaCoolFill=Color(0x1FA9C4FF)
 val MediaCoolStroke=Color(0x4DA9C4FF)
 val MediaCoolText=Color(0xFFB9D0FF)
 // Flat surfaces share one graphite fill and one hairline; no glass tokens remain.
 val Panel get()=tone(0xFF14171D,0xFFFFFFFF)
 val Decelerate=Easing {1f-(1f-it)*(1f-it)}
 val CardEase=Easing {((kotlin.math.cos((it+1)*Math.PI)/2)+.5).toFloat()}
}
internal val LocalSurfaceFocused=compositionLocalOf{false}

/** Native Compose focus/click/long-click with the shared TV theme and input-mode visuals. */
@Composable fun TvSurface(modifier:Modifier=Modifier,kind:String="button",selected:Boolean=false,onFocus:(()->Unit)?=null,onLongClick:(()->Unit)?=null,longClickLabel:String?=null,enabled:Boolean=true,focusReturn:FocusRequester?=null,focusRing:Boolean=true,describe:String?=null,onClick:()->Unit,content:@Composable BoxScope.()->Unit) {
 // A supplied return target is already attached by the caller; do not duplicate its node.
 val ownFocus=focusReturn?:remember{FocusRequester()}
 val modalController=LocalModalController.current
 val inModal=LocalInWindowModal.current
 fun rememberReturnTarget(){if(!inModal)modalController?.lastBackgroundFocus=ownFocus}
 var focused by remember{mutableStateOf(false)}
 val scope=rememberCoroutineScope()
 var holdJob by remember{mutableStateOf<Job?>(null)}
 var holding by remember{mutableStateOf(false)}
 var longFired by remember{mutableStateOf(false)}
 val longAction by rememberUpdatedState(onLongClick?.let{action->{rememberReturnTarget();action()}})
 val shortAction by rememberUpdatedState<()->Unit>({rememberReturnTarget();onClick()})
 val holdMillis=androidx.compose.ui.platform.LocalViewConfiguration.current.longPressTimeoutMillis
 val card=kind=="card"||kind=="list"
 val liftable=kind=="card"
 // Every selectable surface shares immediate local feedback. Top navigation retains its spring.
 val visibleFocus=focused&&!InteractionStyle.pointer&&enabled
 val interactions=remember{MutableInteractionSource()}
 val hovered by interactions.collectIsHoveredAsState()
 val pressed by interactions.collectIsPressedAsState()
 val radius=when(kind){"setting","side"->InteractionStyle.sideRadius;"card","list","source"->InteractionStyle.cardRadius;"nav"->InteractionStyle.badgeRadius;"quick","playerAction","playerRow","channelRow"->InteractionStyle.badgeRadius;"primary","button","action","chip","danger","category"->InteractionStyle.controlRadius;"categoryRow"->InteractionStyle.badgeRadius;"text","date"->InteractionStyle.badgeRadius;else->InteractionStyle.radius}
 val background=when{
  kind=="nav"||kind=="category"->Color.Transparent
  kind=="primary"->if(pressed)NextTvStyle.InteractionInk.copy(alpha=.86f)else NextTvStyle.InteractionInk
  kind=="playerAction"&&pressed->NextTvStyle.MediaPressed
  kind=="playerAction"&&(visibleFocus||(hovered&&InteractionStyle.pointer))->NextTvStyle.MediaFocus
  kind=="playerAction"->Color.Transparent
  kind=="date"->Color.Transparent
  kind=="text"&&(visibleFocus||(hovered&&InteractionStyle.pointer))->NextTvStyle.Focus
  kind=="text"->Color.Transparent
  kind=="card"&&visibleFocus->Color.Transparent
  kind=="categoryRow"&&(visibleFocus||(hovered&&InteractionStyle.pointer))->NextTvStyle.Focus
  kind=="categoryRow"&&selected->NextTvStyle.RowSelected
  kind=="categoryRow"->Color.Transparent
  (kind=="channelRow"||kind=="playerRow")&&(visibleFocus||selected)->NextTvStyle.RowSelected
  kind=="setting"&&visibleFocus->NextTvStyle.SettingFocus
  !enabled->NextTvStyle.DisabledSurface
  kind=="danger"&&(visibleFocus||selected||(hovered&&InteractionStyle.pointer))->NextTvStyle.DangerFocusFill
  kind=="danger"->Color.Transparent
  pressed->NextTvStyle.Pressed
  kind=="setting"&&selected->NextTvStyle.TabActive
  visibleFocus||(hovered&&InteractionStyle.pointer)->NextTvStyle.Focus
  selected->if(kind=="playerRow")NextTvStyle.RowSelected else NextTvStyle.Selected
  kind=="source"->NextTvStyle.Surface
  kind=="quick"->NextTvStyle.SpecNeutralFill
  card||kind=="setting"||kind=="side"||kind=="playerRow"||kind=="choice"->Color.Transparent
  else->NextTvStyle.Button
 }
 val foreground=when{
  !enabled->NextTvStyle.Disabled
  kind=="primary"->NextTvStyle.OnTabActive
  kind=="danger"->NextTvStyle.Error
  kind=="category"->if(selected)NextTvStyle.InteractionInk else NextTvStyle.Muted
  kind=="categoryRow"->if(selected||visibleFocus)NextTvStyle.InteractionInk else NextTvStyle.Muted
  kind=="date"->if(visibleFocus||selected)NextTvStyle.InteractionInk else NextTvStyle.Muted
  kind=="text"->if(visibleFocus||selected)NextTvStyle.InteractionInk else NextTvStyle.Text
  kind=="playerAction"->if(visibleFocus)Color.White else NextTvStyle.MediaMuted
  kind=="setting"&&selected->NextTvStyle.OnTabActive
  kind=="nav"->if(selected||visibleFocus)NextTvStyle.Text else NextTvStyle.Muted
  kind=="quick"->NextTvStyle.Text
  else->NextTvStyle.Text
 }
 val reduced=com.nexttv.core.App.get().prefs.reduceMotion
 // Blur must clear on the first rendered frame: fading the departing control
 // paints several stale highlights during remote key repeat. Only arrival eases in.
 val emphasis=animateFloatAsState(if(visibleFocus)1f else 0f,if(reduced||!visibleFocus)snap()else tween(60,easing=LinearOutSlowInEasing),label="focus-material")
 val lift=animateFloatAsState(if(liftable&&visibleFocus&&!reduced)InteractionStyle.focusLift else 1f,if(reduced||!visibleFocus)snap()else tween(InteractionStyle.focusMillis,easing=FastOutSlowInEasing),label="focus-lift")
 val shape=RoundedCornerShape(radius)
 Box(modifier.onPreviewKeyEvent{event->
   val key=event.nativeKeyEvent
   if(!enabled)false
   else if(TvInput.action(key.keyCode)==InputAction.MENU&&longAction!=null){
    if(key.action==android.view.KeyEvent.ACTION_DOWN&&key.repeatCount==0)longAction?.invoke();true
   }else if(TvInput.confirm(key.keyCode)&&(holding||focused&&longAction!=null)){
    if(key.action==android.view.KeyEvent.ACTION_DOWN){if(!holding&&key.repeatCount==0){holding=true;longFired=false;holdJob=scope.launch{delay(holdMillis);longFired=true;longAction?.invoke()}}}
    else if(key.action==android.view.KeyEvent.ACTION_UP){val invoke=holding&&!longFired&&!key.isCanceled;holding=false;holdJob?.cancel();if(invoke)shortAction()}
    true
   }else false
  }.pointerInput(onLongClick!=null,enabled){
   if(onLongClick!=null&&enabled)awaitPointerEventScope{
    var secondary=false
    while(true){val event=awaitPointerEvent(PointerEventPass.Initial)
     if(event.type==PointerEventType.Press&&event.buttons.isSecondaryPressed){secondary=true;longAction?.invoke()}
     if(secondary){event.changes.forEach{it.consume()};if(event.type==PointerEventType.Release)secondary=false}
    }
   }
  }.semantics{if(kind=="nav"||kind=="side"||kind=="playerRow"||kind=="channelRow"||kind=="category"||kind=="categoryRow"||selected)this.selected=selected}.then(if(focusReturn==null)Modifier.focusRequester(ownFocus)else Modifier).focusProperties{canFocus=enabled}.onFocusChanged{focused=it.isFocused;if(!it.hasFocus){holdJob?.cancel();holding=false};if(it.isFocused){rememberReturnTarget();if(FocusAudit.frame!=null)FocusAudit.generation++;onFocus?.invoke()}}
  .then(
   when{
    liftable->Modifier.graphicsLayer{scaleX=lift.value;scaleY=lift.value}
    kind=="card"||kind=="list"->Modifier
    else->Modifier.graphicsLayer()
   }
  ).drawWithContent{
   drawContent()
   if(visibleFocus)FocusAudit.frame?.invoke(FocusAudit.generation,android.os.SystemClock.uptimeMillis())
  }.drawWithCache{
   val outline=shape.createOutline(size,layoutDirection,this)
   val line=when(kind){"button","action","chip","danger","source"->NextTvStyle.PlayerInfoBorder;"choice"->if(selected)NextTvStyle.PlayerInfoBorder else Color.Transparent;else->Color.Transparent}
   val ring=(focusRing&&visibleFocus&&(kind=="card"||kind=="primary"||kind=="button"||kind=="action"||kind=="chip"))||(kind=="danger"&&(visibleFocus||selected))
   val ringColor=if(kind=="danger")NextTvStyle.Error else NextTvStyle.FocusRing
   onDrawBehind{
    val paintedFill=if(visibleFocus)background.copy(alpha=background.alpha*(.8f+.2f*emphasis.value))else background
    drawOutline(outline,paintedFill)
    val bar=2.dp.toPx()
    val barHeight=(size.height-bar*4).coerceAtLeast(1f)
    when{
     ring->drawOutline(outline,ringColor.copy(alpha=.92f),style=androidx.compose.ui.graphics.drawscope.Stroke(width=InteractionStyle.focusRing.toPx()))
     kind=="category"&&selected->drawRoundRect(NextTvStyle.InteractionInk.copy(alpha=.9f),topLeft=androidx.compose.ui.geometry.Offset(0f,bar*2),size=androidx.compose.ui.geometry.Size(bar,barHeight),cornerRadius=androidx.compose.ui.geometry.CornerRadius(bar/2))
     kind=="categoryRow"&&selected->drawRoundRect(NextTvStyle.InteractionInk.copy(alpha=.9f),topLeft=androidx.compose.ui.geometry.Offset(0f,bar*2),size=androidx.compose.ui.geometry.Size(bar,barHeight),cornerRadius=androidx.compose.ui.geometry.CornerRadius(bar/2))
     kind=="channelRow"&&(selected||visibleFocus)->drawRoundRect(NextTvStyle.InteractionInk.copy(alpha=.9f),topLeft=androidx.compose.ui.geometry.Offset(0f,bar*2),size=androidx.compose.ui.geometry.Size(bar,barHeight),cornerRadius=androidx.compose.ui.geometry.CornerRadius(bar/2))
     kind=="setting"&&visibleFocus->drawRoundRect(NextTvStyle.InteractionInk.copy(alpha=.9f),topLeft=androidx.compose.ui.geometry.Offset(0f,bar*2),size=androidx.compose.ui.geometry.Size(bar,barHeight),cornerRadius=androidx.compose.ui.geometry.CornerRadius(bar/2))
     line.alpha>0f->drawOutline(outline,line,style=androidx.compose.ui.graphics.drawscope.Stroke(width=.75.dp.toPx()))
    }
   }
  }
  .then(if(describe!=null)Modifier.clearAndSetSemantics{contentDescription=describe;role=androidx.compose.ui.semantics.Role.Button;semanticsOnClick(label=describe){shortAction();true}} else Modifier)
  .hoverable(interactions,enabled=enabled)
  .combinedClickable(enabled=enabled,role=if(kind=="nav")androidx.compose.ui.semantics.Role.Tab else if(kind=="choice")null else androidx.compose.ui.semantics.Role.Button,interactionSource=interactions,indication=null,onClick={shortAction()},onLongClick=onLongClick?.let{{longAction?.invoke()}},onLongClickLabel=longClickLabel?:if(onLongClick!=null)"更多操作"else null)){
  CompositionLocalProvider(LocalContentColor provides foreground,LocalAppForeground provides foreground,LocalSurfaceFocused provides visibleFocus){content()}
 }

}
@Composable fun TvButton(label:String,modifier:Modifier=Modifier,selected:Boolean=false,kind:String="text",enabled:Boolean=true,onFocus:(()->Unit)?=null,focusReturn:FocusRequester?=null,horizontalPadding:Dp?=null,maxLines:Int=1,fontSize:TextUnit=InteractionStyle.body,onClick:()->Unit){
 val bare=kind=="text"||kind=="danger"
 TvSurface(modifier.widthIn(min=if(bare)0.dp else if(kind=="chip")64.dp else 80.dp).heightIn(min=if(bare)32.dp else if(kind=="chip"||kind=="action")36.dp else 44.dp),kind,selected,onFocus,enabled=enabled,focusReturn=focusReturn,onClick=onClick){
  Box(Modifier.align(Alignment.Center).padding(horizontal=horizontalPadding?:if(bare)8.dp else if(kind=="chip")16.dp else 18.dp,vertical=if(bare)3.dp else if(kind=="action")5.dp else 9.dp),contentAlignment=Alignment.Center){AppText(label,textAlign=androidx.compose.ui.text.style.TextAlign.Center,fontSize=fontSize,maxLines=maxLines,overflow=androidx.compose.ui.text.style.TextOverflow.Ellipsis)}
 }
}
/**
 * Pin a Compose Dialog to a full-screen, centered window. On some TV window
 * managers (notably TCL Android 11) the dialog decor comes back as a
 * WRAP_CONTENT/top-aligned window after a player or IME transition, so the
 * card sits against the top edge. A restart only hides the symptom; fixing
 * the window gravity removes it. Always rewrite both gravity and layout —
 * some vendors reset only one of the two.
 */
private fun pinDialogWindow(window: android.view.Window?) {
 if (window == null) return
 window.setGravity(Gravity.CENTER)
 window.setLayout(
  android.view.ViewGroup.LayoutParams.MATCH_PARENT,
  android.view.ViewGroup.LayoutParams.MATCH_PARENT,
 )
 val attrs = window.attributes
 attrs.gravity = Gravity.CENTER
 attrs.width = android.view.ViewGroup.LayoutParams.MATCH_PARENT
 attrs.height = android.view.ViewGroup.LayoutParams.MATCH_PARENT
 // Clear any leftover vertical bias some TV shells stash in y.
 attrs.y = 0
 window.attributes = attrs
}

/**
 * Re-pin whenever the dialog decor is attached or relaid out. A single
 * SideEffect is not enough: TCL can reset gravity after the first layout pass
 * (player surface focus change, IME, or system UI visibility).
 * Returns a cleanup lambda for DisposableEffect.
 */
private fun installDialogWindowPin(view: android.view.View, window: android.view.Window?): () -> Unit {
 if (window == null) return {}
 pinDialogWindow(window)
 val layoutListener = android.view.ViewTreeObserver.OnGlobalLayoutListener {
  pinDialogWindow(window)
 }
 val attachListener = object : android.view.View.OnAttachStateChangeListener {
  override fun onViewAttachedToWindow(v: android.view.View) {
   pinDialogWindow(window)
   v.viewTreeObserver.addOnGlobalLayoutListener(layoutListener)
  }
  override fun onViewDetachedFromWindow(v: android.view.View) {
   v.viewTreeObserver.removeOnGlobalLayoutListener(layoutListener)
  }
 }
 view.addOnAttachStateChangeListener(attachListener)
 if (view.isAttachedToWindow) {
  pinDialogWindow(window)
  view.viewTreeObserver.addOnGlobalLayoutListener(layoutListener)
 }
 return {
  view.removeOnAttachStateChangeListener(attachListener)
  runCatching { view.viewTreeObserver.removeOnGlobalLayoutListener(layoutListener) }
 }
}

private class DialogWindowSession{var disposed=false}

internal val LocalStableDialogHost=staticCompositionLocalOf{false}

/** A full-window anchor keeps every sheet centered while its actual contour changes size.
 * Only taps outside the card dismiss it; blank space inside a sheet remains inert. */
@Composable private fun CenteredDialogContent(onDismiss:()->Unit,alignment:Alignment=Alignment.Center,content:@Composable ()->Unit){
 val latestDismiss by rememberUpdatedState(onDismiss)
 val bounds=remember{arrayOfNulls<androidx.compose.ui.geometry.Rect>(1)}
 Box(Modifier.fillMaxSize().pointerInput(Unit){detectTapGestures{point->
  if(com.nexttv.BuildConfig.DEBUG)android.util.Log.d("NextTVModal","outsideTap=$point bounds=${bounds[0]}");if(bounds[0]?.contains(point)==false)latestDismiss()
 }},contentAlignment=alignment){
  Box(Modifier.onGloballyPositioned{bounds[0]=it.boundsInRoot()}){content()}
 }
}

@Composable internal fun StableDialogHost(onDismiss:()->Unit,transitionKey:Any?=null,content:@Composable ()->Unit){
 val session=remember{DialogWindowSession()}
 val activity=androidx.activity.compose.LocalActivity.current as? TvActivity
 val latestDismiss by rememberUpdatedState(onDismiss)
 DisposableEffect(Unit){onDispose{session.disposed=true}}
 val render:@Composable ()->Unit={
  val modalController=LocalModalController.current
  val hostView=LocalView.current
  val hostWindow=(hostView.parent as? DialogWindowProvider)?.window
  DisposableEffect(hostView, hostWindow) {
   val cleanup = installDialogWindowPin(hostView, hostWindow)
   onDispose(cleanup)
  }
  LaunchedEffect(transitionKey){withFrameNanos{};modalController?.focusDefault?.invoke()}
  val reduced=com.nexttv.core.App.get().prefs.reduceMotion
  val reveal = remember(transitionKey) { Animatable(if (reduced) 1f else .86f) }
  LaunchedEffect(transitionKey, reduced) {
   if (reduced) reveal.snapTo(1f) else reveal.animateTo(1f, tween(120, easing = LinearOutSlowInEasing))
  }
  CenteredDialogContent({if(session.disposed)activity?.continueBackAfterDialog()else latestDismiss()}){
   Box(Modifier.graphicsLayer { alpha = reveal.value }
    .dialogSurface(RoundedCornerShape(InteractionStyle.panelRadius))) {
    CompositionLocalProvider(LocalStableDialogHost provides true) { content() }
   }
  }
 }
 if(LocalModalController.current!=null)AppModalContent(render)
 else Dialog(onDismissRequest={if(session.disposed)activity?.continueBackAfterDialog()else latestDismiss()},properties=androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth=false)){Box(Modifier.fillMaxSize().background(NextTvStyle.Scrim)){render()}}

}

@Composable fun TvDialog(title:String,onDismiss:()->Unit,onKeyboardDismiss:(()->Unit)?=null,width:Dp=520.dp,onKeyboardNavigate:((Int)->Boolean)?=null,keyboardSession:Int=0,denseLayout:Boolean=keyboardSession>0,titleScale:Float=1f,titleTrailing:(@Composable RowScope.()->Unit)?=null,bottomPadding:Dp?=null,maxHeight:Dp=480.dp,content:@Composable ColumnScope.()->Unit){
 val embedded=LocalStableDialogHost.current
 // 弹窗尺寸跟随真实字号:界面字号已折进 density(文字与布局同步缩放),这里只补系统字号,
 // 不叠加排版视口倍率,否则默认字号下弹窗也会整体放大一圈。
 val fontScale=LocalBaseFontScale.current.coerceAtLeast(1f)
 val inWindow=LocalInWindowModal.current||LocalModalController.current!=null
 val session=remember{DialogWindowSession()}
 DisposableEffect(Unit){onDispose{session.disposed=true}}
 var dismissing by remember{mutableStateOf(false)}
 val hostActivity=androidx.activity.compose.LocalActivity.current as? TvActivity
 val latestOnDismiss by rememberUpdatedState(onDismiss)
 val latestBackDismiss by rememberUpdatedState<()->Unit>({
  // A closing native window can still receive the next physical Back. Route that
  // press to the now-current page instead of dismissing the old sheet twice.
  if(dismissing||session.disposed)hostActivity?.continueBackAfterDialog()
  else{dismissing=true;latestOnDismiss()}
 })
 val body:@Composable ()->Unit={
  val keyboard=LocalSoftwareKeyboardController.current
  val focusManager=androidx.compose.ui.platform.LocalFocusManager.current
  val dense=denseLayout
  val imeVisible=WindowInsets.isImeVisible
  var imeHiding by remember{mutableStateOf(false)}
  val view=LocalView.current
  val dialogWindow=(view.parent as? DialogWindowProvider)?.window
  val latestDismiss by rememberUpdatedState(latestBackDismiss)
  val latestKeyboardNavigate by rememberUpdatedState(onKeyboardNavigate)
  SideEffect{dialogWindow?.setWindowAnimations(0)}
  DisposableEffect(view, dialogWindow) {
   val cleanup = installDialogWindowPin(view, dialogWindow)
   onDispose(cleanup)
  }
  var dismissAfterIme by remember{mutableStateOf(false)}
  var imeSettled by remember{mutableStateOf(false)}
  LaunchedEffect(keyboardSession){imeHiding=false;dismissAfterIme=false;imeSettled=false}
  LaunchedEffect(imeHiding){if(imeHiding){
   withTimeoutOrNull(1200){while(ViewCompat.getRootWindowInsets(dialogWindow?.decorView?:view)?.isVisible(WindowInsetsCompat.Type.ime())==true)withFrameNanos{}}
   withFrameNanos{};withFrameNanos{}
   imeSettled=true
   onKeyboardDismiss?.invoke()
   if(dismissAfterIme)latestDismiss()
  }}
  fun hideInput(){imeSettled=false;imeHiding=true;view.context.getSystemService(android.view.inputmethod.InputMethodManager::class.java)?.hideSoftInputFromWindow(dialogWindow?.decorView?.windowToken?:view.windowToken,0)}
  val handleKey by rememberUpdatedState<(android.view.KeyEvent)->Boolean>({event->
   if(com.nexttv.BuildConfig.DEBUG)android.util.Log.d("NextTVIme","key=${event.keyCode} action=${event.action} ime=$imeVisible hiding=$imeHiding window=${dialogWindow!=null}")
   if(event.action==android.view.KeyEvent.ACTION_DOWN&&dialogWindow==null&&!inWindow)InteractionStyle.keyboard(event.keyCode)
   if(event.keyCode==android.view.KeyEvent.KEYCODE_BACK||event.keyCode==android.view.KeyEvent.KEYCODE_ESCAPE){
    if(event.action==android.view.KeyEvent.ACTION_DOWN&&event.repeatCount==0){
     val visible=ViewCompat.getRootWindowInsets(dialogWindow?.decorView?:view)?.isVisible(WindowInsetsCompat.Type.ime())?:imeVisible
     if(imeHiding){if(imeSettled)latestDismiss()else dismissAfterIme=true}else if(visible){hideInput()}else if(keyboardSession>0){keyboard?.hide();onKeyboardDismiss?.invoke()}else latestDismiss()
    }
    true
   }else false
  })
  val modalOwner=remember{Any()}
  DisposableEffect(hostActivity,inWindow){
   if(inWindow)hostActivity?.bindModalKeys(modalOwner){event->
    (event.action==android.view.KeyEvent.ACTION_DOWN&&InteractionStyle.keyboardAfterPointer&&TvInput.vertical(event.keyCode)&&latestKeyboardNavigate?.invoke(event.keyCode)==true)||handleKey(event)
   }
   onDispose{if(inWindow)hostActivity?.unbindModalKeys(modalOwner)}
  }
  DisposableEffect(dialogWindow){
   val window=dialogWindow;val original=window?.callback
   val callback=if(window!=null&&original!=null)object:android.view.Window.Callback by original{
    override fun dispatchKeyEvent(event:android.view.KeyEvent):Boolean {if(event.action==android.view.KeyEvent.ACTION_DOWN)InteractionStyle.keyboard(event.keyCode);if(onKeyboardDismiss==null&&event.action==android.view.KeyEvent.ACTION_DOWN&&event.keyCode !in listOf(android.view.KeyEvent.KEYCODE_BACK,android.view.KeyEvent.KEYCODE_ESCAPE))imeHiding=false;return (event.action==android.view.KeyEvent.ACTION_DOWN&&InteractionStyle.keyboardAfterPointer&&TvInput.vertical(event.keyCode)&&latestKeyboardNavigate?.invoke(event.keyCode)==true)||handleKey(event)||original.dispatchKeyEvent(event)}
    override fun dispatchTouchEvent(event:android.view.MotionEvent):Boolean{if(event.actionMasked==android.view.MotionEvent.ACTION_DOWN){InteractionStyle.pointerInput();if(onKeyboardDismiss==null)imeHiding=false};return original.dispatchTouchEvent(event)}
    override fun dispatchGenericMotionEvent(event:android.view.MotionEvent):Boolean{if(event.actionMasked==android.view.MotionEvent.ACTION_SCROLL||event.actionMasked==android.view.MotionEvent.ACTION_HOVER_MOVE)InteractionStyle.pointerInput();return original.dispatchGenericMotionEvent(event)}
   }else null
   if(callback!=null)window?.callback=callback
   onDispose{if(window!=null&&window.callback===callback&&original!=null)window.callback=original}
  }
  androidx.activity.compose.BackHandler{if(imeHiding){if(imeSettled)latestDismiss()else dismissAfterIme=true}else if(imeVisible){hideInput()}else latestDismiss()}
  // 弹窗里的选项列表通常只有几行：用最小可见滚动，避免全局"第二行锚点"在上下移动焦点时
  // 把整列选项反复推来推去，看起来像列表/备选项在抖。
  MotionFocusVisibility(com.nexttv.core.App.get().prefs.reduceMotion){
   val screenConfig=androidx.compose.ui.platform.LocalConfiguration.current
   val outerPad=(if(dense)12f else 22f)*fontScale
   val gap=(if(dense)6f else 10f)*fontScale
   val availableHeight=(screenConfig.screenHeightDp.dp-(if(dense)8.dp else 48.dp)).coerceAtLeast(120.dp)
   val dialogMaxHeight=minOf(availableHeight,maxHeight*fontScale)
   val dialogMaxWidth=(screenConfig.screenWidthDp.dp-48.dp).coerceAtLeast(240.dp)
   Column(Modifier.semantics{isTraversalGroup=true;paneTitle=title}.onPreInterceptKeyBeforeSoftKeyboard{handleKey(it.nativeKeyEvent)}.onPreviewKeyEvent{handleKey(it.nativeKeyEvent)}.width(minOf(width*fontScale,dialogMaxWidth)).heightIn(max=dialogMaxHeight).then(if(embedded)Modifier else Modifier.dialogSurface(RoundedCornerShape(InteractionStyle.panelRadius))).padding(start=outerPad.dp,top=outerPad.dp,end=outerPad.dp,bottom=bottomPadding?:outerPad.dp),verticalArrangement=Arrangement.spacedBy(gap.dp)){
    if(title.isNotBlank())Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.Top){
     AppText(title,Modifier.weight(1f).semantics{heading()},color=NextTvStyle.Text,fontSize=InteractionStyle.heading*titleScale,fontWeight=FontWeight.Bold,maxLines=2,overflow=androidx.compose.ui.text.style.TextOverflow.Ellipsis)
     titleTrailing?.invoke(this)
    }
    content()
   }
  }
 }
 val align=if(denseLayout)Alignment.TopCenter else Alignment.Center
 if(embedded)body()else if(LocalModalController.current!=null)AppModalContent{CenteredDialogContent({latestBackDismiss()},alignment=align){body()}}else Dialog(onDismissRequest={if(session.disposed||dismissing)hostActivity?.continueBackAfterDialog()else{dismissing=true;latestOnDismiss()}},properties=androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth=false,dismissOnClickOutside=true,dismissOnBackPress=true)){Box(Modifier.fillMaxSize().background(NextTvStyle.Scrim)){CenteredDialogContent({latestBackDismiss()},alignment=align){body()}}}
}
