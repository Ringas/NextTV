package com.nexttv.core.tv

import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.focus.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.*
import androidx.compose.ui.input.pointer.*
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.*
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import androidx.tv.material3.Text
import com.nexttv.core.App
import com.nexttv.core.data.playbackFraction
import com.nexttv.core.data.programmeProgress
import com.nexttv.core.ui.Ui
import com.nexttv.core.ui.programmeCaption
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first

@Composable internal fun PlayerCenterNotice(text:String,modifier:Modifier=Modifier){
 AppText(text,textAlign=androidx.compose.ui.text.style.TextAlign.Center,color=NextTvStyle.Text,fontSize=InteractionStyle.body,modifier=modifier.widthIn(max=620.dp).readingSurface(RoundedCornerShape(InteractionStyle.panelRadius)).padding(horizontal=24.dp,vertical=14.dp))
}

@Composable internal fun PlayerBottomBar(engine:PlaybackSession,now:Long,actionsVisible:Boolean,action:FocusRequester,onActionFocus:(Boolean)->Unit,onAction:(String)->Unit,modifier:Modifier=Modifier){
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
internal fun zapDirection(action:InputAction?):Int?=when(action){
 InputAction.UP,InputAction.PREVIOUS_CHANNEL->-1
 InputAction.DOWN,InputAction.NEXT_CHANNEL->1
 else->null
}
