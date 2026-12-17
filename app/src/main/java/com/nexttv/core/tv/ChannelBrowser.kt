// SPDX-License-Identifier: GPL-3.0-only
@file:OptIn(androidx.tv.material3.ExperimentalTvMaterial3Api::class,androidx.compose.ui.ExperimentalComposeUiApi::class,androidx.compose.foundation.ExperimentalFoundationApi::class)
package com.nexttv.core.tv

import android.view.KeyEvent as K
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.stateDescription
import com.nexttv.R
import androidx.compose.ui.focus.*
import androidx.compose.ui.input.key.*
import androidx.compose.ui.unit.*
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.text.style.TextOverflow
import androidx.tv.material3.Text
import com.nexttv.core.App
import com.nexttv.core.data.Channel
import com.nexttv.core.data.ChannelRepository
import com.nexttv.core.data.Program
import com.nexttv.core.data.programmeProgress
import com.nexttv.core.data.replayAddress
import com.nexttv.core.ui.Ui
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first

/**
 * LazyColumn row identity. A playlist may declare the same channel twice (identical
 * stableChannelId, different address, sometimes a different group) and that is legal
 * data — but a Lazy list key must be unique or the whole screen dies with
 * "Key ... was already used". Identity plus position is the only key that is always
 * unique; lookups by channel id keep working through the `requests` map.
 */
private fun channelRowKey(channel:Channel,index:Int)=channel.id+"@"+index

@Stable internal class BrowserController{var pending by mutableIntStateOf(0);var move:((Int)->Unit)?=null;var resumeVisible:(()->Boolean)?=null;var back:(()->Boolean)?=null
 fun navigate(delta:Int){val action=move;if(action==null)pending=delta else action(delta)}}

/** Same header rhythm in every browser column, including enlarged system fonts. */
@Composable private fun BrowserHeading(text:String,centered:Boolean=false,inset:Dp=12.dp){
 val scale=androidx.compose.ui.platform.LocalDensity.current.fontScale
 Column(Modifier.fillMaxWidth().padding(start=if(centered)0.dp else inset,bottom=8.dp)){
  AppText(text,Modifier.fillMaxWidth().semantics{heading()}.heightIn(min=24.dp*scale).wrapContentHeight(Alignment.CenterVertically),fontSize=if(centered)InteractionStyle.caption else InteractionStyle.body,fontWeight=androidx.compose.ui.text.font.FontWeight.SemiBold,color=if(centered)NextTvStyle.Muted else NextTvStyle.Text,maxLines=if(centered)1 else 2,overflow=TextOverflow.Ellipsis,textAlign=if(centered)androidx.compose.ui.text.style.TextAlign.Center else androidx.compose.ui.text.style.TextAlign.Start)
  if(!centered)Box(Modifier.fillMaxWidth().padding(top=7.dp).height(.75.dp).background(NextTvStyle.PlayerInfoBorder))
 }
}

/** Programme status: live is a red dot and plain text; replay is quiet secondary text. */
@Composable private fun BrowserBadge(text:String,accent:Boolean){
 if(accent){
  Row(Modifier.height(19.dp*androidx.compose.ui.platform.LocalDensity.current.fontScale).padding(horizontal=2.dp),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(5.dp)){
   Box(Modifier.size(5.dp).background(NextTvStyle.Live,RoundedCornerShape(50)))
   AppText(if(text=="直播中")"直播" else text,fontSize=InteractionStyle.micro,fontWeight=androidx.compose.ui.text.font.FontWeight.Bold,color=NextTvStyle.Live,maxLines=1)
  }
 }else{
  AppText(text,Modifier.padding(horizontal=2.dp),fontSize=InteractionStyle.micro,fontWeight=androidx.compose.ui.text.font.FontWeight.Medium,color=NextTvStyle.Muted.copy(alpha=.82f),maxLines=1)
 }
}

/** Right-edge hint kept compact but with enough leading to stay legible on the TV rail. */
@Composable internal fun BrowserEdgeHint(width:Dp,modifier:Modifier=Modifier){
 Box(modifier.width(width).fillMaxHeight().padding(vertical=4.dp),contentAlignment=Alignment.Center){
  AppText(
   "向右查看节目单".toCharArray().joinToString("\n"),
   fontSize=InteractionStyle.captionSmall,
   lineHeight=InteractionStyle.captionSmall*1.5f,
   letterSpacing=0.sp,
   color=NextTvStyle.Text.copy(alpha=.8f),
   textAlign=androidx.compose.ui.text.style.TextAlign.Center,
   maxLines=9,
   overflow=TextOverflow.Clip,
  )
 }
}

/** One rail, channel stack on top and the programme stack underneath. */
@Composable internal fun ProgrammeSideSheet(width:Dp,candidate:Channel,channels:List<Channel>,showLogos:Boolean,list:LazyListState,requests:MutableMap<String,FocusRequester>,programs:List<Program>,epgList:LazyListState,epgRequests:MutableMap<Long,FocusRequester>,days:List<Int>,dateList:LazyListState,dateRequests:Map<Int,FocusRequester>,epgDay:Int,now:Long,region:BrowserRegion,onChannelFocus:(Channel)->Unit,onChannelClick:(Channel)->Unit,onProgramFocus:(Program)->Unit,onProgramClick:(Channel,Program)->Unit,onDate:(Int)->Unit,onDateFocus:(Int)->Unit,enabled:Boolean=true){
 val scale=androidx.compose.ui.platform.LocalDensity.current.fontScale
 val uiScale=scale.coerceAtLeast(1f)
 val density=androidx.compose.ui.platform.LocalDensity.current
 val screenWidth=androidx.compose.ui.platform.LocalConfiguration.current.screenWidthDp.toFloat()
 val listLogo=remember(screenWidth,width,scale){listLogoSize(screenWidth,width.value,scale)}
 val logoWidth=listLogo.width.dp
 val logoHeight=listLogo.height.dp
 // 固定显示 3 行频道：行高与台标匹配，3 行加 2 处 2dp 间距与 2dp 底部内边距。
 val channelRowHeight=maxOf(44f*uiScale,listLogo.height+4f).dp
 val candidateListHeight=channelRowHeight*3+6.dp
 // The rail is only a few rows tall. Keep focused rows minimally visible instead
 // of applying the global second-row anchor, which makes entry and navigation
 // appear to bounce vertically.
 val reducedMotion=com.nexttv.core.App.get().prefs.reduceMotion
 MotionFocusVisibility(reducedMotion){
 Box(Modifier.width(width).fillMaxHeight().playerSidebarSurface{with(density){width.toPx()}}){
  Column(Modifier.fillMaxSize().padding(horizontal=12.dp,vertical=12.dp)){
   Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
    AppText("频道与节目单",fontSize=InteractionStyle.heading,fontWeight=androidx.compose.ui.text.font.FontWeight.SemiBold,maxLines=1)
   }
   Spacer(Modifier.height(8.dp))
   LazyColumn(flingBehavior=appFlingBehavior(),state=list,modifier=Modifier.fillMaxWidth().height(candidateListHeight).continuousWheel(list),contentPadding=PaddingValues(bottom=2.dp),verticalArrangement=Arrangement.spacedBy(2.dp)){
    itemsIndexed(channels,key={i,it->channelRowKey(it,i)}){index,c->
     val rowKey=channelRowKey(c,index)
     val request=remember(rowKey){FocusRequester()}
     DisposableEffect(rowKey){requests[rowKey]=request;onDispose{if(requests[rowKey]===request)requests.remove(rowKey)}}
     TvSurface(Modifier.fillMaxWidth().height(channelRowHeight).focusRequester(request).focusEdges(up=index==0,down=index==channels.lastIndex).focusProperties{canFocus=enabled&&region==BrowserRegion.CHANNELS;if(index==0)up=FocusRequester.Cancel;if(index==channels.lastIndex)down=FocusRequester.Cancel},kind="categoryRow",selected=c.id==candidate.id&&!InteractionStyle.pointer,onFocus={onChannelFocus(c)},onClick={onChannelClick(c)}){
      Row(Modifier.fillMaxWidth().fillMaxHeight().padding(horizontal=10.dp,vertical=2.dp),verticalAlignment=Alignment.CenterVertically){
       val slot=Modifier.width(logoWidth).height(logoHeight)
       val numberText=c.number.toString().padStart(3,'0')
       if(showLogos)PlayerLogo(c,slot,fallback=numberText)
       else Box(slot,contentAlignment=Alignment.Center){if(numberText.isNotBlank())AppText(numberText,fontSize=InteractionStyle.captionSmall,color=NextTvStyle.Muted,maxLines=1,fontFeatureSettings="tnum")}
       AppText(Ui.displayName(c.name),Modifier.weight(1f).padding(start=8.dp),fontSize=InteractionStyle.body,color=NextTvStyle.Text,maxLines=1,overflow=TextOverflow.Ellipsis)
      }
     }
    }
   }
   Box(Modifier.fillMaxWidth().padding(top=10.dp,bottom=10.dp).height(.5.dp).background(NextTvStyle.Divider))
   Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
    AppText("节目单",fontSize=InteractionStyle.heading,fontWeight=androidx.compose.ui.text.font.FontWeight.SemiBold,maxLines=1)
    Spacer(Modifier.weight(1f))
    LazyRow(flingBehavior=appFlingBehavior(),state=dateList,modifier=Modifier.continuousWheel(dateList),horizontalArrangement=Arrangement.spacedBy(8.dp),contentPadding=PaddingValues(start=4.dp,end=2.dp)){
     items(days,key={it}){day->
      val date=remember(day,now){java.util.Calendar.getInstance().apply{timeInMillis=now;add(java.util.Calendar.DAY_OF_YEAR,day)}.time}
      val label=when(day){0->"今天 "+java.text.SimpleDateFormat("EEE",java.util.Locale.SIMPLIFIED_CHINESE).format(date);1->"明天 "+java.text.SimpleDateFormat("EEE",java.util.Locale.SIMPLIFIED_CHINESE).format(date);else->java.text.SimpleDateFormat("EEE MM-dd",java.util.Locale.SIMPLIFIED_CHINESE).format(date)}
      TvSurface(Modifier.focusRequester(dateRequests.getValue(day)).focusEdges(left=day==days.firstOrNull(),right=day==days.lastOrNull()).focusProperties{canFocus=enabled&&region==BrowserRegion.DATES;if(day==days.firstOrNull())left=FocusRequester.Cancel;if(day==days.lastOrNull())right=FocusRequester.Cancel}.semantics{stateDescription=if(day==epgDay)"已选择"else""},kind="date",selected=false,focusRing=false,onFocus={onDateFocus(day)},onClick={onDate(day)}){
       Box(Modifier.padding(horizontal=2.dp,vertical=3.dp)){
        AppText(label,fontSize=InteractionStyle.captionSmall,color=if(day==epgDay)NextTvStyle.Text else NextTvStyle.Muted,maxLines=1)
        if(day==epgDay)Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(top=4.dp).height(1.5.dp).background(NextTvStyle.Ivory))
       }
      }
     }
    }
   }
   Spacer(Modifier.height(4.dp))
   if(programs.isEmpty())Box(Modifier.fillMaxWidth().weight(1f),contentAlignment=Alignment.Center){AppText("暂无节目单",fontSize=InteractionStyle.body,color=NextTvStyle.Muted,textAlign=androidx.compose.ui.text.style.TextAlign.Center)}
   else LazyColumn(flingBehavior=appFlingBehavior(),state=epgList,modifier=Modifier.fillMaxWidth().weight(1f).continuousWheel(epgList),contentPadding=PaddingValues(bottom=4.dp),verticalArrangement=Arrangement.spacedBy(2.dp)){
    itemsIndexed(programs,key={i,it->"${it.channelKey}:${it.start}:${it.stop}:$i"}){index,p->
     val request=remember(p.start){FocusRequester()}
     DisposableEffect(p.start,request){epgRequests[p.start]=request;onDispose{if(epgRequests[p.start]===request)epgRequests.remove(p.start)}}
     val live=now in p.start until p.stop
     val replay=p.stop<=now&&candidate.playbackRoutes.any{replayAddress(it,p,now)!=null}
     TvSurface(Modifier.fillMaxWidth().heightIn(min=34.dp*scale).focusRequester(request).focusEdges(up=index==0,down=index==programs.lastIndex).focusProperties{canFocus=enabled&&region==BrowserRegion.PROGRAMMES;if(index==0)up=FocusRequester.Cancel;if(index==programs.lastIndex)down=FocusRequester.Cancel},kind="playerRow",onFocus={onProgramFocus(p)},onClick={onProgramClick(candidate,p)}){
      Row(Modifier.fillMaxWidth().padding(horizontal=8.dp,vertical=6.dp),verticalAlignment=Alignment.CenterVertically){
       AppText(Ui.hhmm(p.start),Modifier.width(44.dp*scale),fontSize=InteractionStyle.captionSmall,color=NextTvStyle.Muted,maxLines=1,fontFeatureSettings="tnum")
       AppText(p.title,Modifier.weight(1f).padding(start=8.dp,end=6.dp),fontSize=InteractionStyle.body,color=NextTvStyle.Text,maxLines=1,overflow=TextOverflow.Ellipsis)
       if(live)BrowserBadge("直播中",true)else if(replay)BrowserBadge("回放",false)
      }
     }
    }
   }
   Box(Modifier.fillMaxWidth().padding(top=6.dp,bottom=6.dp).height(.5.dp).background(NextTvStyle.Divider))
   AppText("左右切换日期 · 上下选择节目 · OK 播放 · 返回键回频道",fontSize=11.sp,color=NextTvStyle.Muted,maxLines=2)
  }
 }
 }
}

/** Move once when the target is clipped, then let the mounted item take focus. */
private suspend fun LazyListState.revealFocusRow(index: Int, animated: Boolean = false) {
 val layout = layoutInfo
 val item = layout.visibleItemsInfo.firstOrNull { it.index == index }
 val start = layout.viewportStartOffset + layout.beforeContentPadding
 val end = layout.viewportEndOffset - layout.afterContentPadding
 when {
  // 目标行完全不在可见区：先把它带到视口内，再按下一帧的真实位置微调。
  // 旧实现直接跳 (index-1)，会平白多滚一行，观感上就是"列表猛一抖"。
  item == null -> {
   if (animated) animateScrollToItem(index) else scrollToItem(index)
   withFrameNanos {}
   val settled = layoutInfo.visibleItemsInfo.firstOrNull { it.index == index } ?: return
   val viewStart = layoutInfo.viewportStartOffset + layoutInfo.beforeContentPadding
   val viewEnd = layoutInfo.viewportEndOffset - layoutInfo.afterContentPadding
   val delta = when {
    settled.offset < viewStart -> (settled.offset - viewStart).toFloat()
    settled.offset + settled.size > viewEnd -> (settled.offset + settled.size - viewEnd).toFloat()
    else -> 0f
   }
   if (delta != 0f) {
    if (animated) animateScrollBy(delta, tween(180, easing = FastOutSlowInEasing)) else scrollBy(delta)
   }
  }
  item.offset < start -> {
   val delta = (item.offset - start).toFloat()
   if (animated) animateScrollBy(delta, tween(180, easing = FastOutSlowInEasing)) else scrollBy(delta)
  }
  item.offset + item.size > end -> {
   val delta = (item.offset + item.size - end).toFloat()
   if (animated) animateScrollBy(delta, tween(180, easing = FastOutSlowInEasing)) else scrollBy(delta)
  }
 }
}

/** GROUPS ↔ CHANNELS ↔ EPG. Stable channel column and list state; never mount all three. */
@Composable internal fun ChannelSidePanel(current:Channel,group:String?,generation:Int,onGroup:(String?)->Unit,onSelect:(Channel)->Unit,onProgram:(Channel,Program)->Unit,controller:BrowserController,onCloseAll:()->Unit,playingReplay:Boolean=false,playingPaused:Boolean=false,modifier:Modifier){
 val app=App.get();val scope=rememberCoroutineScope();val hostView=androidx.compose.ui.platform.LocalView.current
 val reducedMotion=app.prefs.reduceMotion
 var epgDay by remember{mutableIntStateOf(0)}
 var now by remember{mutableLongStateOf(System.currentTimeMillis())}
 LaunchedEffect(Unit){while(true){delay(15000);now=System.currentTimeMillis()}}
 var activeGroup by remember{mutableStateOf(group)}
 // Navigation owns the active region; delayed focus events from the outgoing column must not steal it.
 var navigation by remember{mutableStateOf(BrowserNavigation())}
 val sourceId=current.sourceId
 val sourceChannels=remember(sourceId,app.channels.revision,app.channels.displayRevision){app.channels.displayChannels.filter{it.sourceId==sourceId}}
 val categories=remember(sourceId,app.channels.revision,app.channels.displayRevision){listOf<String?>(null)+sourceChannels.map{it.groupName}.distinct()}
 var groupFocus by remember{mutableIntStateOf(categories.indexOf(group).coerceAtLeast(0))}
 val groupList=rememberLazyListState((categories.indexOf(group)-1).coerceAtLeast(0))
 val channels=remember(sourceId,activeGroup,app.channels.revision,app.channels.displayRevision){
  if(activeGroup==null)sourceChannels
  else sourceChannels.filter{it.groupName==activeGroup}
 }
 val latestChannels by rememberUpdatedState(channels)
 val list=rememberLazyListState((channels.indexOfFirst{it.id==current.id}.coerceAtLeast(0)-2).coerceAtLeast(0))
 LaunchedEffect(app.channels.revision,app.channels.displayRevision){if(sourceChannels.isEmpty())onCloseAll()else if(activeGroup!=null&&activeGroup !in categories){activeGroup=null;onGroup(null)}}
 // 候选台状态不在组合期直接读取：主频道列表长按移动时只让选中行重组，
 // 不再每次换行都把整块侧栏与节目单的 remember 全部重算。
 val candidateIdState=remember{mutableStateOf(current.id)}
 fun candidateFor(id:String):Channel=latestChannels.firstOrNull{it.id==id}?:latestChannels.firstOrNull()?:current
 val epgChannelList=remember(channels){LazyListState((channels.indexOfFirst{it.id==current.id}-2).coerceAtLeast(0))}
 val epgChannelRequests=remember(channels){mutableStateMapOf<String,FocusRequester>()}
 val requests=remember{mutableStateMapOf<String,FocusRequester>()};val groupRequests=remember(categories){categories.map{FocusRequester()}}
 // 节目单只在节目单面板打开时计算：频道列长按快速移动时，每次候选台变化都去查
 // availableDays/programsForDay 会把侧边栏拖慢，表现为焦点框不跟手。
 val epgOpen=navigation.pane==BrowserPane.PROGRAMMES
 val candidate=if(epgOpen)channels.firstOrNull{it.id==candidateIdState.value}?:channels.firstOrNull()?:current else current
 val days=remember(candidate.id,app.epg.revision,now,epgOpen){if(epgOpen)app.epg.availableDays(candidate)else emptyList()}
 LaunchedEffect(days,epgOpen){if(epgOpen&&epgDay !in days)epgDay=0}
 val epgPrograms=remember(candidate.id,epgDay,app.epg.revision,now,epgOpen){if(epgOpen)app.epg.programsForDay(candidate,epgDay)else emptyList()}
 val initialProgram=if(epgOpen)epgPrograms.indexOfFirst{it.stop>now}.coerceAtLeast(0)else 0
 val epgList=remember(candidate.id,epgDay,epgOpen){LazyListState(initialProgram)}
 // 只作为事件/协程里的最新值使用，不在组合期读取：否则节目单里每移动一格焦点都会
 // 让整个 ChannelSidePanel 重组一次，长按移动就会卡。
 var epgFocusStart by remember(candidate.id,epgDay){mutableStateOf<Long?>(null)}
 val latestEpgList by rememberUpdatedState(epgList)
 var dateFocus by remember(candidate.id){mutableIntStateOf(epgDay)}
 val dateList=remember(candidate.id){LazyListState(days.indexOf(epgDay).coerceAtLeast(0))}
 val dateRequests=remember(candidate.id,days){days.associateWith{FocusRequester()}}
 // Keep the selected date in view when it changed from a left/right shortcut while focus
 // stays in the programme list. When focus is on the date rail itself, focusDate() is the
 // single scroll owner; running animateScrollToItem here too fights that reveal animation
 // and makes the date rail/neighbouring rows jitter.
 LaunchedEffect(epgDay,days,navigation.pane,navigation.region){
  if(navigation.pane!=BrowserPane.PROGRAMMES)return@LaunchedEffect
  if(navigation.region==BrowserRegion.DATES)return@LaunchedEffect
  val at=days.indexOf(epgDay)
  if(at>=0){withFrameNanos{};dateList.revealFocusRow(at,animated=!reducedMotion)}
 }
 val epgRequests=remember{mutableStateMapOf<Long,FocusRequester>()}
 val browserActivity=checkNotNull(androidx.activity.compose.LocalActivity.current as? TvActivity)
 val diagnostics by rememberUpdatedState({org.json.JSONObject().put("epgDay",epgDay).put("pane",navigation.pane.wire).put("region",navigation.region.wire).put("group",activeGroup?:"").put("candidate",candidateIdState.value).put("playing",current.id).put("epgFirst",epgList.firstVisibleItemIndex).put("epgOffset",epgList.firstVisibleItemScrollOffset).put("channelFirst",list.firstVisibleItemIndex).put("channelOffset",list.firstVisibleItemScrollOffset)})
 DisposableEffect(browserActivity){browserActivity.browserDiagnostics={diagnostics()};onDispose{browserActivity.browserDiagnostics=null}}
 var focusJob by remember{mutableStateOf<Job?>(null)}
 var groupScrollJob by remember{mutableStateOf<Job?>(null)}
 fun focusChannel(id:String,closeAdjacent:Boolean=false){focusJob?.cancel();navigation=navigation.focusChannels(closeAdjacent);focusJob=scope.launch{
  withFrameNanos{}
  val choices=latestChannels
  val index=choices.indexOfFirst{it.id==id}.takeIf{it>=0}?:choices.indexOfFirst{it.id==current.id}.coerceAtLeast(0);val target=choices.getOrNull(index)?:return@launch
  candidateIdState.value=target.id
  snapshotFlow{list.layoutInfo.totalItemsCount>0}.first{it}
  list.revealFocusRow(index,animated=!reducedMotion)
  snapshotFlow{list.layoutInfo.visibleItemsInfo.any{it.index==index}&&requests.containsKey(target.id)}.first{it}
  withFrameNanos{};if(navigation.region.wire=="channels")requests[target.id]?.requestFocus()
 }}
 fun openGroups(){focusJob?.cancel();navigation=BrowserNavigation.Groups;focusJob=scope.launch{val at=categories.indexOf(activeGroup).coerceAtLeast(0);snapshotFlow{groupList.layoutInfo.totalItemsCount>0}.first{it};groupList.revealFocusRow(at);withFrameNanos{};withFrameNanos{};if(navigation.region.wire=="groups")groupRequests[at].requestFocus()}}
 fun focusEpg(preferLive:Boolean=false,entry:Boolean=false){focusJob?.cancel();navigation=BrowserNavigation.Programmes;focusJob=scope.launch{
  while(!hostView.hasWindowFocus())withFrameNanos{}
  withFrameNanos{}
  // The sheet reuses one channel list across openings. Put the selected channel
  // back under the viewport before the programme column starts moving, otherwise
  // the last channels appear to jump once their sheet is mounted.
  // 只有"从频道列进入节目单"（entry）才需要对齐上方频道列表；左右切日期时
  // 焦点在节目单里，再动一次频道列表只会表现为"上面抖一下"。
  val candidateId=candidateIdState.value
  val channelAt=latestChannels.indexOfFirst{it.id==candidateId}
  if(channelAt>=0&&entry){
   snapshotFlow{epgChannelList.layoutInfo.visibleItemsInfo.isNotEmpty()}.first{it}
   // 上方频道栏只有约两行高，滚到 channelAt-2 会把当前频道顶到第三行外。
   epgChannelList.scrollToItem(channelAt)
   snapshotFlow{epgChannelList.layoutInfo.visibleItemsInfo.any{it.index==channelAt}}.first{it}
  }
  val programs=app.epg.programsForDay(candidateFor(candidateId),epgDay)
  if(programs.isNotEmpty())snapshotFlow{latestEpgList.layoutInfo.visibleItemsInfo.isNotEmpty()}.first{it}
  val layout=latestEpgList.layoutInfo
  val visible=layout.visibleItemsInfo.filter{it.offset>=layout.viewportStartOffset+layout.beforeContentPadding&&it.offset+it.size<=layout.viewportEndOffset-layout.afterContentPadding}
  val saved=programs.indexOfFirst{it.start==epgFocusStart}
  val live=programs.indexOfFirst{System.currentTimeMillis() in it.start until it.stop}
  val index=if(preferLive)live.takeIf{it>=0}?:programs.indexOfFirst{it.stop>System.currentTimeMillis()}.coerceAtLeast(0)else if(visible.any{it.index==saved})saved else visible.firstOrNull()?.index?:latestEpgList.firstVisibleItemIndex
  if(preferLive&&programs.isNotEmpty()&&(entry||visible.none{it.index==index})){
   if(entry) latestEpgList.scrollToItem(index) else latestEpgList.revealFocusRow(index,animated=false)
   snapshotFlow{latestEpgList.layoutInfo.visibleItemsInfo.any{it.index==index}}.first{it}
   withFrameNanos{}
  }
  val target=programs.getOrNull(index.coerceIn(0,programs.lastIndex.coerceAtLeast(0)))
  if(target!=null){epgFocusStart=target.start;snapshotFlow{epgRequests[target.start]!=null}.first{it};withFrameNanos{};if(navigation.region.wire=="epg"){(epgRequests[target.start]?:epgRequests.values.firstOrNull())?.let{runCatching{it.requestFocus()}}}}else if(navigation.region.wire=="epg"){navigation=BrowserNavigation.Dates;withFrameNanos{};dateRequests[epgDay]?.requestFocus()}
 }}
 fun openEpg(){epgDay=0;navigation=BrowserNavigation.Programmes;focusEpg(preferLive=true,entry=true)}
 fun focusDate(day:Int){focusJob?.cancel();navigation=BrowserNavigation.Dates;focusJob=scope.launch{
  val at=days.indexOf(day).coerceAtLeast(0);snapshotFlow{dateList.layoutInfo.totalItemsCount>0}.first{it};dateList.revealFocusRow(at,animated=!reducedMotion);withFrameNanos{};withFrameNanos{};if(navigation.region.wire=="dates")dateRequests[day]?.requestFocus()
 }}
 fun focusDates(){focusDate(epgDay)}
 fun selectDate(delta:Int){
  if(days.size<2)return
  val at=days.indexOf(epgDay).coerceAtLeast(0);val next=(at+delta).coerceIn(0,days.lastIndex)
  if(next==at)return
  val stayOnDates=navigation.region==BrowserRegion.DATES
  epgDay=days[next];dateFocus=days[next]
  if(stayOnDates)focusDate(days[next])
  else focusEpg(preferLive=true)
 }
 fun horizontal(delta:Int){
 if(delta!=0&&navigation.pane==BrowserPane.PROGRAMMES){
  when(navigation.region){
   BrowserRegion.DATES->when{
    delta<0&&epgDay==days.firstOrNull()->focusEpg()
    delta>0&&epgDay==days.lastOrNull()->focusEpg()
    else->selectDate(delta)
   }
   // The EPG keeps focus on its programme list. Left/right switch the day
   // directly; up/down stay inside the programme list. Only BACK leaves it.
   BrowserRegion.PROGRAMMES->if(delta!=0)selectDate(delta)
   BrowserRegion.CHANNELS->if(delta<0)focusChannel(candidateIdState.value,closeAdjacent=true)else focusEpg(preferLive=true,entry=true)
   BrowserRegion.GROUPS->Unit
  }
  return
 }
 when(navigation.horizontal(delta,app.epg.programsForDay(candidateFor(candidateIdState.value),epgDay).isEmpty())){
  BrowserMove.NONE->Unit
  BrowserMove.CHANNELS->focusChannel(candidateFor(candidateIdState.value).id,closeAdjacent=true)
  BrowserMove.GROUPS->openGroups()
  BrowserMove.PROGRAMMES->if(navigation.region==BrowserRegion.CHANNELS)openEpg()else focusEpg()
  BrowserMove.DATES->focusDates()
 }}
 // All three columns and the date rail use the same viewport-based input handoff.
 fun resumeVisible():Boolean{
  val region=navigation.region
  val index:Int?;val old:Int;val request:FocusRequester?
  when(region){
   BrowserRegion.CHANNELS->{old=channels.indexOfFirst{it.id==candidateIdState.value};index=list.visibleFocusIndex(old);request=index?.let{channels.getOrNull(it)?.id?.let{requests[it]}}}
   BrowserRegion.GROUPS->{old=groupFocus;index=groupList.visibleFocusIndex(old);request=index?.let{groupRequests.getOrNull(it)}}
   BrowserRegion.PROGRAMMES->{old=epgPrograms.indexOfFirst{it.start==epgFocusStart};index=epgList.visibleFocusIndex(old);request=index?.let{epgPrograms.getOrNull(it)?.start?.let{epgRequests[it]}}}
   BrowserRegion.DATES->{old=days.indexOf(dateFocus);index=dateList.visibleFocusIndex(old);request=index?.let{days.getOrNull(it)?.let{dateRequests[it]}}}
  }
  if(index==old||request==null)return false
  focusJob?.cancel()
  return runCatching{request.requestFocus();true}.getOrDefault(false)
 }
 fun backPane():Boolean{
  focusJob?.cancel()
  if(navigation.pane==BrowserPane.PROGRAMMES){
   focusChannel(candidateIdState.value,closeAdjacent=true)
   return true
  }
  onCloseAll()
  return true
 }
 // A channel with a slow guide response opens the sheet before programmes arrive.
 // Place the live row once the data lands, without a second animated reveal.
 LaunchedEffect(candidate.id,epgDay,epgPrograms.isNotEmpty(),navigation.pane){
  if(navigation.pane==BrowserPane.PROGRAMMES&&epgFocusStart==null&&epgPrograms.isNotEmpty()&&focusJob?.isActive!=true)focusEpg(preferLive=true,entry=true)
 }
 SideEffect {
  controller.move = { horizontal(it) }
  controller.resumeVisible = { resumeVisible() }
  controller.back = { backPane() }
  browserActivity.browserGesture = { delta -> horizontal(delta) }
 }
 DisposableEffect(browserActivity){onDispose{browserActivity.browserGesture=null}}
 DisposableEffect(controller){onDispose{controller.move=null;controller.resumeVisible=null;controller.back=null}}
 LaunchedEffect(generation){if(navigation.pane.wire=="channels")focusChannel(current.id)}
 LaunchedEffect(controller.pending){if(controller.pending!=0){val delta=controller.pending;controller.pending=0;horizontal(delta)}}
 DisposableEffect(Unit){onDispose{focusJob?.cancel();groupScrollJob?.cancel()}}
 val paneFocusManager=androidx.compose.ui.platform.LocalFocusManager.current
 // 主频道列表与分组列表沿用全局“第二行锚点”；只有节目单面板内部使用最小可见滚动。
 BoxWithConstraints(modifier.fillMaxSize().padding(16.dp).onPreviewKeyEvent { e->
  if(e.nativeKeyEvent.action!=K.ACTION_DOWN)return@onPreviewKeyEvent false
  if(e.nativeKeyEvent.keyCode==K.KEYCODE_TAB){paneFocusManager.moveFocus(if(e.nativeKeyEvent.isShiftPressed)androidx.compose.ui.focus.FocusDirection.Up else androidx.compose.ui.focus.FocusDirection.Down);return@onPreviewKeyEvent true}
  if(navigation.pane==BrowserPane.PROGRAMMES){
   val action=TvInput.action(e.nativeKeyEvent.keyCode)
   if(action==InputAction.DOWN&&(navigation.region==BrowserRegion.DATES||(navigation.region==BrowserRegion.CHANNELS&&candidateIdState.value==channels.lastOrNull()?.id))){focusEpg();return@onPreviewKeyEvent true}
   if(navigation.region==BrowserRegion.PROGRAMMES&&epgPrograms.isNotEmpty()){
    if(action==InputAction.UP&&epgFocusStart==epgPrograms.first().start)return@onPreviewKeyEvent true
    if(action==InputAction.DOWN&&epgFocusStart==epgPrograms.last().start)return@onPreviewKeyEvent true
   }
  }
  val direction=TvInput.horizontal(e.nativeKeyEvent.keyCode)
  if(direction!=null){horizontal(direction);true}else false
 }){
  val showLogos=app.prefs.showChannelLogos
  val fontScale=androidx.compose.ui.platform.LocalDensity.current.fontScale
  val widths=browserWidths(maxWidth.value,fontScale=fontScale)
  val groupWidth=widths.group.dp;val channelWidth=widths.channel.dp
  val screenWidth=androidx.compose.ui.platform.LocalConfiguration.current.screenWidthDp.toFloat()
  val listLogo=remember(screenWidth,fontScale){listLogoSizeForScreen(screenWidth,fontScale)}
  val listLogoWidth=listLogo.width.dp;val listLogoHeight=listLogo.height.dp
  val hintWidth=(18.dp*androidx.compose.ui.platform.LocalDensity.current.fontScale).coerceIn(18.dp,30.dp)
  val reduced=app.prefs.reduceMotion
  val anchor=if(navigation.pane.wire=="groups")groupWidth else 0.dp
  val anchorPosition=animateFloatAsState(anchor.value,if(reduced)snap()else tween(160,easing=FastOutSlowInEasing),label="browser-anchor")
  val browserDensity=androidx.compose.ui.platform.LocalDensity.current
  val epgVisible=navigation.pane.wire=="epg"
  val panelWidth=channelWidth+when(navigation.pane.wire){"groups"->groupWidth;else->0.dp}
  val panelExtent=animateFloatAsState(panelWidth.value,if(reduced)snap()else tween(160,easing=FastOutSlowInEasing),label="browser-panel")
  Box(Modifier.width(panelWidth).fillMaxHeight().playerSidebarSurface{with(browserDensity){panelExtent.value.dp.toPx()}})
  if(navigation.pane.wire!="epg")AnimatedVisibility(visible=navigation.pane.wire=="groups",enter=fadeIn(tween(if(reduced)0 else 120)),exit=fadeOut(tween(if(reduced)0 else 100))){Column(Modifier.width(groupWidth).fillMaxHeight().padding(12.dp)){
   BrowserHeading(app.channels.sources.firstOrNull{it.id==sourceId}?.name?:"订阅",inset=0.dp)
   LazyColumn(flingBehavior=appFlingBehavior(),state=groupList,modifier=Modifier.continuousWheel(groupList),contentPadding=PaddingValues(vertical=12.dp),verticalArrangement=Arrangement.spacedBy(4.dp)){itemsIndexed(categories){i,g->TvButton(g?:"全部频道",Modifier.fillMaxWidth().focusEdges(up=i==0,down=i==categories.lastIndex).focusProperties{canFocus=navigation.region.wire=="groups";if(i==0)up=FocusRequester.Cancel;if(i==categories.lastIndex)down=FocusRequester.Cancel}.focusRequester(groupRequests[i]),selected=g==activeGroup,kind="playerRow",horizontalPadding=10.dp,maxLines=2,fontSize=InteractionStyle.body*1.125f,onFocus={if(navigation.region==BrowserRegion.GROUPS){groupFocus=i;if(activeGroup!=g){activeGroup=g;onGroup(g);candidateIdState.value=sourceChannels.firstOrNull{g==null||it.groupName==g}?.id.orEmpty();if(list.firstVisibleItemIndex!=0||list.firstVisibleItemScrollOffset!=0){groupScrollJob?.cancel();groupScrollJob=scope.launch{list.scrollToItem(0)}}}}},onClick={groupFocus=i;activeGroup=g;onGroup(g);candidateIdState.value=sourceChannels.firstOrNull{g==null||it.groupName==g}?.id.orEmpty();navigation=BrowserNavigation.Groups})}}
  }
  }
  Column(Modifier.offset{IntOffset(with(browserDensity){anchorPosition.value.dp.roundToPx()},0)}.width(channelWidth).fillMaxHeight().padding(start=12.dp,top=12.dp,end=hintWidth+2.dp,bottom=12.dp)){
   BrowserHeading(activeGroup?:if(app.channels.sources.count{it.enabled}>1)"本订阅全部频道"else"全部频道")
   BoxWithConstraints(Modifier.fillMaxWidth().weight(1f)){
    // 一屏严格 8 行：按实际列表视口反推行高，避免第 9 行露出半截。
    val channelListRowHeight=((maxHeight.value-12f-7f*4f)/8f).coerceAtLeast(maxOf(64f,listLogo.height+4f)).dp
    LazyColumn(flingBehavior=appFlingBehavior(),state=list,modifier=Modifier.fillMaxSize().continuousWheel(list),contentPadding=PaddingValues(start=12.dp,end=2.dp,top=12.dp,bottom=0.dp),verticalArrangement=Arrangement.spacedBy(4.dp)){
    itemsIndexed(channels,key={i,it->channelRowKey(it,i)}){index,c->val request=remember(c.id){FocusRequester()}
     DisposableEffect(c.id){requests[c.id]=request;onDispose{if(requests[c.id]===request)requests.remove(c.id)}}
     TvSurface(Modifier.fillMaxWidth().semantics{stateDescription=if(c.id==current.id)if(playingPaused)"已暂停"else if(playingReplay)"正在播放回放"else"正在播放直播"else if(c.id==candidateIdState.value)"正在浏览"else""}.height(channelListRowHeight).focusEdges(up=index==0,down=index==channels.lastIndex).focusProperties{canFocus=navigation.region.wire=="channels";if(index==0)up=FocusRequester.Cancel;if(index==channels.lastIndex)down=FocusRequester.Cancel}.onPreviewKeyEvent{e->if(e.nativeKeyEvent.action==android.view.KeyEvent.ACTION_DOWN&&e.nativeKeyEvent.keyCode==android.view.KeyEvent.KEYCODE_DPAD_RIGHT){candidateIdState.value=c.id;openEpg();true}else false}.focusRequester(request),kind="channelRow",selected=c.id==candidateIdState.value&&!InteractionStyle.pointer,onFocus={if(navigation.region.wire=="channels")candidateIdState.value=c.id},onClick={onSelect(c)}){
      Row(Modifier.fillMaxWidth().fillMaxHeight().padding(horizontal=8.dp,vertical=2.dp),verticalAlignment=Alignment.CenterVertically){
       if(showLogos)PlayerLogo(c,Modifier.width(listLogoWidth).height(listLogoHeight))
       Column(Modifier.weight(1f).padding(start=if(showLogos)8.dp else 0.dp)){
        Row(verticalAlignment=Alignment.CenterVertically){AppText(Ui.displayName(c.name),Modifier.weight(1f),fontSize=InteractionStyle.body,color=NextTvStyle.Text,maxLines=1,overflow=TextOverflow.Ellipsis);if(c.id==current.id)AppText(if(playingPaused)"Ⅱ"else"▶",Modifier.padding(start=6.dp).semantics{contentDescription=if(playingPaused)"已暂停"else if(playingReplay)"正在播放回放"else"正在播放"},fontSize=InteractionStyle.caption,color=NextTvStyle.AccentText)}
        val program=remember(c,app.epg.revision,now){app.epg.nowNext(c).first}
        AppText(program?.title?:"暂无节目信息",fontSize=InteractionStyle.caption,color=NextTvStyle.Muted,maxLines=1,overflow=TextOverflow.Ellipsis)
        val progress=programmeProgress(program,now)
        Box(Modifier.fillMaxWidth().padding(top=5.dp).height(3.dp).background(NextTvStyle.PlayerProgressTrack,RoundedCornerShape(2.dp))){Box(Modifier.fillMaxWidth(progress).fillMaxHeight().background(NextTvStyle.PlayerProgressFill,RoundedCornerShape(2.dp)))}
       }
      }
     }
    }
   }
   }
  }
  if(navigation.pane.wire!="epg")BrowserEdgeHint(hintWidth,Modifier.offset{IntOffset(with(browserDensity){(anchorPosition.value.dp+channelWidth-hintWidth-2.dp).roundToPx()},0)})
  AnimatedVisibility(
   visible=epgVisible,
   enter=slideInHorizontally(animationSpec=tween(if(reduced)0 else 220,easing=FastOutSlowInEasing),initialOffsetX={it})+fadeIn(tween(if(reduced)0 else 180,easing=LinearOutSlowInEasing)),
   exit=slideOutHorizontally(animationSpec=tween(if(reduced)0 else 180,easing=FastOutSlowInEasing),targetOffsetX={it})+fadeOut(tween(if(reduced)0 else 140,easing=LinearOutSlowInEasing)),
   modifier=Modifier.offset{IntOffset(with(browserDensity){anchorPosition.value.dp.roundToPx()},0)}.clipToBounds()
  ){
   ProgrammeSideSheet(
    width=channelWidth,candidate=candidate,channels=channels,showLogos=showLogos,list=epgChannelList,requests=epgChannelRequests,
    programs=epgPrograms,epgList=epgList,epgRequests=epgRequests,days=days,dateList=dateList,dateRequests=dateRequests,epgDay=epgDay,now=now,region=navigation.region,
    onChannelFocus={c->if(navigation.pane==BrowserPane.PROGRAMMES){navigation=BrowserNavigation(BrowserPane.PROGRAMMES,BrowserRegion.CHANNELS);candidateIdState.value=c.id}},
    onChannelClick=onSelect,
    onProgramFocus={p->if(navigation.pane==BrowserPane.PROGRAMMES){navigation=BrowserNavigation.Programmes;epgFocusStart=p.start}},
    onProgramClick=onProgram,
    onDate={day->if(navigation.pane==BrowserPane.PROGRAMMES){epgDay=day;dateFocus=day;navigation=BrowserNavigation.Programmes;focusEpg(preferLive=true)}},
    onDateFocus={day->if(navigation.pane==BrowserPane.PROGRAMMES){navigation=BrowserNavigation.Dates;dateFocus=day}},
    enabled=epgVisible
   )
  }
 }

 // Group selection updates candidates; wait for new LazyColumn keys instead of old focus references.
 LaunchedEffect(activeGroup){if(navigation.region.wire=="channels"&&navigation.pane.wire=="channels")focusChannel(candidateIdState.value)}
}
