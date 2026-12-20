// SPDX-License-Identifier: GPL-3.0-only
package com.nexttv.core.tv

import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.focus.*
import androidx.compose.ui.input.key.*
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.gestures.*
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.*
import com.nexttv.BuildConfig
import com.nexttv.core.App
import com.nexttv.core.data.*
import kotlinx.coroutines.*

private val settingsCategories=listOf("订阅","频道","外观","播放","高级","关于")
private const val UPDATE_SUBSCRIPTIONS = "更新订阅"
private const val START_PAGE = "开始页面"
private const val REQUEST_PARAMETERS = "请求参数"
private const val HOME_PAGE = "主页"
private const val LIVE_PAGE = "直播"
private typealias SettingsEntry = SettingsRowData

/** Category navigation and content share the application's native input/focus/material policies. */
@Composable fun SettingsScreen(navigation:SettingsNavigation,restoreTick:Int,navFocused:Boolean,onContentFocus:()->Unit,onBackToNav:()->Unit,onTopBack:()->Unit,onSources:()->Unit,onChanged:()->Unit){
 CurrentViewportScale{SettingsScreenCurrent(navigation,restoreTick,navFocused,onContentFocus,onBackToNav,onTopBack,onSources,onChanged)}
}

@Composable private fun SettingsScreenCurrent(navigation:SettingsNavigation,restoreTick:Int,navFocused:Boolean,onContentFocus:()->Unit,onBackToNav:()->Unit,onTopBack:()->Unit,onSources:()->Unit,onChanged:()->Unit){
 val app=App.get();val p=app.prefs;val scope=rememberCoroutineScope();val view=LocalView.current
 val activity=LocalActivity.current as TvActivity
 var category by remember{mutableStateOf(navigation.group.takeIf{it in settingsCategories}?:settingsCategories.first())}
 var inContent by remember{mutableStateOf(!navigation.row.startsWith("分类/"))}
 var subpage by remember{mutableStateOf("")}
 var edit by remember{mutableStateOf("")}
 var pendingRestore by remember{mutableStateOf<Job?>(null)}
 var revision by remember{mutableIntStateOf(0)}
 var cacheBytes by remember{mutableLongStateOf(-1L)}
 LaunchedEffect(Unit){cacheBytes=withContext(Dispatchers.IO){CacheStore.usage(view.context)}}
 var explanation by remember{mutableStateOf("")}
 val categories=remember{settingsCategories.associateWith{FocusRequester()}}
 val contentRequests=remember{mutableMapOf<String,FocusRequester>()}
 fun changed(){revision++;onChanged()}
 fun focusCategory(){inContent=false;runCatching{categories[category]?.requestFocus()}}
 fun dismissEdit(){if(edit.isBlank()){activity.continueBackAfterDialog();return};pendingRestore?.cancel();edit="";pendingRestore=scope.launch{while(!view.hasWindowFocus())withFrameNanos{};withFrameNanos{};runCatching{contentRequests[navigation.row]?.requestFocus()}}}
 fun back(){if(com.nexttv.BuildConfig.DEBUG)android.util.Log.d("NextTVFocusBack","settings edit=$edit content=$inContent nav=$navFocused row=${navigation.row} window=${view.hasWindowFocus()}");pendingRestore?.cancel();when{
  edit.isNotBlank()->dismissEdit()
  subpage.isNotBlank()->{focusCategory();subpage="";scope.launch{navigation.scroll.scrollTo(0);withFrameNanos{};contentRequests["$category/自动更新"]?.requestFocus()}}
  inContent->{focusCategory();scope.launch{if(p.reduceMotion)navigation.scroll.scrollTo(0)else navigation.scroll.animateScrollTo(0,androidx.compose.animation.core.tween(180))}}
  navFocused->onTopBack()
  else->onBackToNav()
 }}
 val latestBack by rememberUpdatedState<()->Unit>({back()})
 val owner=remember{Any()}
 DisposableEffect(activity){activity.bindPageBack(owner){latestBack()};onDispose{activity.unbindPageBack(owner)}}
 BackHandler{latestBack()}
 SideEffect{navigation.cancelPendingFocus={pendingRestore?.cancel()};navigation.onContentFocus=onContentFocus;navigation.onRowFocus={_,_->}}
 LaunchedEffect(navFocused){if(navFocused){pendingRestore?.cancel();category=settingsCategories.first();subpage="";inContent=false;navigation.scroll.scrollTo(0)}}
 LaunchedEffect(restoreTick){if(restoreTick>0&&!navFocused){while(!view.hasWindowFocus())withFrameNanos{};withFrameNanos{};if(inContent)navigation.focusRow()else focusCategory()}}
 @Suppress("UNUSED_VARIABLE") val read=revision
 val deviceName = remember(view.context) {
  runCatching {
   android.provider.Settings.Global.getString(view.context.contentResolver, "device_name")
  }.getOrNull()?.trim()?.takeIf { it.isNotEmpty() } ?: android.os.Build.MODEL
 }
 val resolution = rememberWindowResolution()
 // 面板能播什么，比窗口尺寸更常被问到（HLG/HDR10 黑屏、色彩发灰都先看这里）。
 // 手机面板的 mode 是竖屏原生尺寸，按当前窗口方向摆正，免得写成 1080 × 1920。
 val modeConfig = LocalConfiguration.current
 val modeLandscape = modeConfig.screenWidthDp >= modeConfig.screenHeightDp
 val displayMode = remember(view.context, modeConfig.screenWidthDp, modeConfig.screenHeightDp) {
  val mode = runCatching {
   (view.context.getSystemService(android.content.Context.DISPLAY_SERVICE) as? android.hardware.display.DisplayManager)
    ?.getDisplay(android.view.Display.DEFAULT_DISPLAY)?.mode
  }.getOrNull()
  val dims = mode?.let{
   val long=maxOf(it.physicalWidth,it.physicalHeight);val short=minOf(it.physicalWidth,it.physicalHeight)
   "${if(modeLandscape)long else short} × ${if(modeLandscape)short else long}"
  } ?: resolution
  val base = if(mode==null)resolution else "$dims @ ${mode.refreshRate.toInt()} Hz"
  dims to base
 }
 // HDR 单独一行：并进显示模式会写成“HDR HDR10 / HLG…”，且在 1080p 电视上直接换行。
 val hdrSupport = remember(view.context) {
  val hdr = displayHdrLabel(view.context)
  if(hdr=="none") "SDR" else hdr.uppercase().replace("/", " / ")
 }
 val hardware = listOf(android.os.Build.MANUFACTURER, android.os.Build.MODEL)
  .map(String::trim)
  .filter { it.isNotEmpty() && !it.equals("unknown", ignoreCase = true) }
  .distinct()
  .joinToString(" ")
 val entries=when {
  subpage=="自动更新"->listOf(
   SettingsEntry("启动时更新订阅",if(p.autoUpdateOnStart)"开启"else"关闭","启动应用时自动刷新全部已启用订阅。",{p.autoUpdateOnStart=!p.autoUpdateOnStart;changed()},false),
   SettingsEntry("自动更新节目单",if(p.autoUpdateEpg)"开启"else"关闭","播放时定期更新节目单。",{p.autoUpdateEpg=!p.autoUpdateEpg;changed()},false))
  category=="订阅"->listOf(
   SettingsEntry("管理订阅","${app.channels.sources.size} 个订阅","添加、编辑、启用或删除订阅。",onSources),
   SettingsEntry("节目单来源",if(p.epgUrl.isBlank())"订阅自带"else"自定义","使用订阅自带节目单，或指定自定义地址。",{edit="节目单来源"}),
   SettingsEntry(UPDATE_SUBSCRIPTIONS,if(app.updatingAll)"正在更新…"else"","立即刷新全部已启用订阅与节目单；失败时保留原有数据。",{app.refreshSubscriptionsAndGuide()},false),
   SettingsEntry("自动更新","","设置订阅和节目单的自动更新时机。",{focusCategory();subpage="自动更新";scope.launch{navigation.scroll.scrollTo(0);withFrameNanos{};contentRequests["$category/启动时更新订阅"]?.requestFocus()}}))
  category=="频道"->listOf(
   SettingsEntry("频道合并",mergeModeLabel(p.mergeSimilarMode),"按名称合并相近频道。",{edit="频道合并"},false),
   SettingsEntry("频道布局",if(p.gridMode)"网格"else"列表","首页频道以网格或列表显示。",{edit="频道布局"}),
   SettingsEntry("频道预览",if(p.channelPreviews)"开启"else"关闭","焦点停稳后静音预览频道；会增加网络与解码开销。",{p.channelPreviews=!p.channelPreviews;changed()},false))
  category=="外观"->listOf(
   SettingsEntry("界面主题",if(p.lightTheme)"浅色"else"深色","深色或浅色，应用于首页、设置与播放器浮层。",{edit="界面主题"}),
   SettingsEntry("界面字号","${p.uiTextScale}%","调整文字大小，界面布局随之适配。",{edit="界面字号"}),
   SettingsEntry("列表台标",if(p.showChannelLogos)"显示"else"隐藏","播放时在侧栏显示频道台标。",{p.showChannelLogos=!p.showChannelLogos;changed()},false),
   SettingsEntry("动态效果",if(p.reduceMotion)"减弱"else"标准","减弱后关闭回弹、焦点渐变与过渡动画。",{edit="动态效果"}))
  category=="播放"->listOf(
   SettingsEntry(START_PAGE,if(p.startLive)LIVE_PAGE else HOME_PAGE,"启动应用时进入首页，或直接播放上次观看的频道。",{edit=START_PAGE}),
   SettingsEntry("换台预加载",listOf("关闭","智能")[p.preloadMode],"提前准备相邻频道以加快换台；方向跟随你的换台习惯自动判断，连按扫台时只备前进方向以省源配额。会增加带宽占用，源受限时自动收敛。",{edit="换台预加载"}),
   SettingsEntry("自动换台",if(p.autoHop)"开启"else"关闭","当前频道播不出来时，按最近一次换台方向跳到附近能播的频道；关闭后停在原频道并提示原因。",{p.autoHop=!p.autoHop;changed()},false),
   SettingsEntry("时间显示",playerClockTitle(p.playerClockMode),"控制播放器右上角时钟的显示方式。",{edit="时间显示"}))
  category=="高级"->listOf(
   SettingsEntry(REQUEST_PARAMETERS,if(p.defaultReferer.isBlank()&&p.defaultUserAgent==com.nexttv.core.data.Prefs.DEFAULT_UA)"默认"else"自定义","统一设置 User-Agent 与 Referer；源或线路自带时优先使用。",{edit=REQUEST_PARAMETERS}),
   SettingsEntry("仅 HTTPS",if(p.httpsOnly)"开启"else"关闭","仅允许 HTTPS 地址；使用局域网明文源时请关闭。",{p.httpsOnly=!p.httpsOnly;changed()},false),
   SettingsEntry("清除缓存",CacheStore.format(cacheBytes),"清除频道、节目单与台标缓存，不影响订阅和设置。",{edit="清除缓存"}))
  else -> listOfNotNull(
   // 许可证跟版本同一行：单开一行会把这页顶出屏幕，而它只要能被看到就够了。
   SettingsEntry("应用版本",BuildConfig.VERSION_NAME+(if(BuildConfig.DEBUG)"（调试版）"else"")+" · GPL-3.0"),
   // 设备名称多数机器等于型号，重复时只留一行；两者不同时（比如用户改过名）才补一行。
   SettingsEntry("设备型号",hardware.ifBlank{"未知"}),
   SettingsEntry("设备名称",deviceName).takeIf{deviceName.isNotBlank()&&!hardware.contains(deviceName,true)&&!deviceName.equals(android.os.Build.MODEL,true)},
   // 架构并进系统版本：排查安装/解码问题时要的是"哪一个 ABI"，不需要单独一行。
   SettingsEntry("系统版本","Android ${android.os.Build.VERSION.RELEASE}（API ${android.os.Build.VERSION.SDK_INT}）· ${android.os.Build.SUPPORTED_ABIS.firstOrNull()?:"未知"}"),
   // 面板能播什么，比窗口尺寸更常被问到（HLG/HDR10 黑屏、色彩发灰都先看这里）。
   SettingsEntry("显示模式",displayMode.second),
   SettingsEntry("HDR 支持",hdrSupport),
   // 渲染尺寸与显示模式同值时没信息量，只在与面板模式不一致时补一行。
   SettingsEntry("渲染尺寸",resolution).takeIf{resolution.trim()!=displayMode.first},
   // 订阅总数与启用数一起给：只写启用数会让人以为订阅丢了。
   SettingsEntry("订阅与频道",run{
    val all=app.channels.sources.size;val on=app.channels.sources.count{it.enabled}
    val sources=if(on==all) "$all 个订阅" else "$on/$all 个订阅启用"
    "$sources · ${app.channels.displayChannels.size} 个频道"
   })
  )
 }
 fun enterContent(){inContent=true;scope.launch{withFrameNanos{};entries.firstOrNull{it.action!=null||category=="关于"}?.let{contentRequests["$category/${it.title}"]?.requestFocus()}}}
 val configuration=LocalConfiguration.current
 val narrow=configuration.screenWidthDp<800
 val bodyHeight=(28f*InteractionStyle.uiScale.coerceAtLeast(1f)+16f).dp
 // A bounded reading canvas keeps values beside their labels on wide televisions.
 // Short windows retain scrolling, rather than shrinking typography or focus targets.
 BoxWithConstraints(Modifier.fillMaxSize(),contentAlignment=Alignment.TopCenter){
 val canvasWidth=if(narrow)maxWidth-24.dp else (maxWidth*.84f).coerceAtMost(1000.dp)
 Row(Modifier.onPreviewKeyEvent{if(edit.isBlank()&&it.nativeKeyEvent.action==android.view.KeyEvent.ACTION_DOWN)pendingRestore?.cancel();false}.width(canvasWidth).fillMaxHeight().padding(top=if(narrow)8.dp else 4.dp,bottom=12.dp),horizontalArrangement=Arrangement.spacedBy(if(narrow)18.dp else 32.dp)){

  Column(Modifier.weight(if(narrow).36f else .24f).fillMaxHeight()){
   // Align the first category with the first content row, without repeating the selected tab title.
   Spacer(Modifier.height(38.dp*InteractionStyle.uiScale.coerceAtLeast(1f)))
   Column(Modifier.fillMaxWidth().appVerticalScroll(rememberScrollState()).padding(12.dp),verticalArrangement=Arrangement.spacedBy(2.dp)){
    settingsCategories.forEachIndexed{index,name->
     val key="分类/$name";val request=categories.getValue(name)
     val active=category==name&&!navFocused
     DisposableEffect(key,request){navigation.rows[key]=request;onDispose{navigation.rows.remove(key)}}
     TvSurface(Modifier.fillMaxWidth().focusRequester(request).focusEdges(left=true,down=index==settingsCategories.lastIndex).focusProperties{left=FocusRequester.Cancel;right=FocusRequester.Cancel;if(index==0)up=navigation.top?:FocusRequester.Default;if(index==settingsCategories.lastIndex)down=FocusRequester.Cancel}.onPreviewKeyEvent{e->if(e.nativeKeyEvent.action==android.view.KeyEvent.ACTION_DOWN&&TvInput.action(e.nativeKeyEvent.keyCode)==InputAction.RIGHT){enterContent();true}else false},kind="category",selected=active,onFocus={
      pendingRestore?.cancel();inContent=false;onContentFocus();navigation.row=key;navigation.group=name
      if(category!=name){category=name;subpage="";scope.launch{navigation.scroll.scrollTo(0)}}
      explanation=when(name){"订阅"->"管理订阅、节目单与更新。";"频道"->"管理首页频道合并、排序与预览。";"外观"->"调整主题、字号、台标与动画。";"播放"->"设置启动方式、换台体验与播放信息。";"高级"->"配置网络请求、协议限制与缓存。";else->""}
     },onClick={if(InteractionStyle.pointer)runCatching{request.requestFocus()}else enterContent()}){Row(Modifier.fillMaxWidth().height(bodyHeight).padding(horizontal=12.dp,vertical=10.dp),verticalAlignment=Alignment.CenterVertically){
      AppText(name,Modifier.weight(1f),color=if(active)NextTvStyle.InteractionInk else NextTvStyle.Muted,fontSize=InteractionStyle.body,fontWeight=if(active)FontWeight.SemiBold else FontWeight.Normal,maxLines=2)
     }}
    }
   }
  }
  Column(Modifier.weight(if(narrow).64f else .76f).fillMaxHeight()){
   AppText(subpage.ifBlank{category},Modifier.padding(start=12.dp,bottom=8.dp),color=NextTvStyle.Text,fontSize=InteractionStyle.heading,fontWeight=FontWeight.SemiBold,maxLines=1,lineHeight=InteractionStyle.heading*1.1f)
   // Group hint shows once under the title. The bar at the bottom of the list is for the
   // focused row, so it must not repeat the same sentence when focus is still on the
   // category — that is what made every group read the same line twice.
   val groupHint=when(category){"订阅"->"管理订阅、节目单与更新。";"频道"->"管理首页频道合并、排序与预览。";"外观"->"调整主题、字号、台标与动画。";"播放"->"设置启动方式、换台体验与播放信息。";"高级"->"配置网络请求、协议限制与缓存。";else->"版本、设备与运行信息。"}
   AppText(groupHint,Modifier.padding(start=12.dp,bottom=16.dp),color=NextTvStyle.Muted,fontSize=InteractionStyle.caption,maxLines=2)
   BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()){
   val availableHeight=maxHeight
   // Explanation travels with the card, without drifting to the screen's bottom edge.
   Column(Modifier.fillMaxWidth()){
   val helpHeight=(InteractionStyle.caption.value*1.4f*InteractionStyle.uiScale*2+24).dp.coerceAtLeast(64.dp)
   Column(Modifier.fillMaxWidth().heightIn(max=(availableHeight-helpHeight).coerceAtLeast(bodyHeight)).padding(horizontal=12.dp).onGloballyPositioned{navigation.viewport=it}.appVerticalScroll(navigation.scroll).padding(vertical=10.dp)){
    entries.forEachIndexed{index,entry->
     val key="$category/${entry.title}";val request=remember(key){FocusRequester()}
     // 只读行（例如"关于"里的设备信息）也要能获得焦点，否则该组按右键毫无反应。
     val interactive=entry.action!=null;val focusable=interactive||category=="关于"
     val firstAt=entries.indexOfFirst{it.action!=null||category=="关于"};val lastAt=entries.indexOfLast{it.action!=null||category=="关于"}
     DisposableEffect(key,request){if(focusable){contentRequests[key]=request;navigation.rows[key]=request};onDispose{contentRequests.remove(key);navigation.rows.remove(key);navigation.coordinates.remove(key)}}
     val modifier=Modifier.fillMaxWidth().onGloballyPositioned{if(focusable)navigation.coordinates[key]=it}.then(if(focusable)Modifier.focusRequester(request).focusEdges(up=index==firstAt,down=index==lastAt,right=true).focusProperties{left=FocusRequester.Cancel;right=FocusRequester.Cancel;if(index==firstAt)up=FocusRequester.Cancel;if(index==lastAt)down=FocusRequester.Cancel}.onPreviewKeyEvent{e->if(e.nativeKeyEvent.action==android.view.KeyEvent.ACTION_DOWN&&TvInput.action(e.nativeKeyEvent.keyCode)==InputAction.LEFT){if(subpage.isNotBlank())back()else focusCategory();true}else false}else Modifier)
     val body:@Composable BoxScope.()->Unit={
      SettingsRowContent(entry,category,narrow,bodyHeight,Modifier.fillMaxWidth())
     }
     if(focusable)TvSurface(modifier,kind="setting",onFocus={pendingRestore?.cancel();inContent=true;navigation.focused(category,key);explanation=entry.explanation},onClick={pendingRestore?.cancel();inContent=true;navigation.row=key;entry.action?.invoke()},content=body)else Box(modifier,content=body)
     if(index<entries.lastIndex)Box(Modifier.padding(horizontal=14.dp).fillMaxWidth().height(.5.dp).background(NextTvStyle.Divider,RoundedCornerShape(1.dp)))
    }
   }
   Column(Modifier.fillMaxWidth().height(helpHeight).padding(horizontal=16.dp,vertical=12.dp)){
    val updateLine=app.updateStatus.takeIf{category=="订阅"&&navigation.row.endsWith("/$UPDATE_SUBSCRIPTIONS")&&it.isNotBlank()}
    val tail=updateLine?:explanation.takeIf{inContent&&it.isNotBlank()&&it!=groupHint}
    if(tail!=null)AppText(tail,fontSize=InteractionStyle.caption,color=NextTvStyle.Muted,maxLines=2)
   }
  }
 }
 }
 }
 }
 if(edit.isNotBlank())StableDialogHost({if(edit=="节目单地址")edit="节目单来源"else dismissEdit()},transitionKey=edit){when(edit){
  "节目单来源"->TvDialog(edit,{dismissEdit()}){
   AppText(if(p.epgUrl.isBlank())"当前使用订阅自带节目单"else"当前使用自定义节目单",color=NextTvStyle.Text,fontSize=InteractionStyle.body)
   TvButton("自定义节目单",Modifier.fillMaxWidth(),kind="primary",onClick={edit="节目单地址"})
   if(p.epgUrl.isNotBlank())TvButton("恢复自动",Modifier.fillMaxWidth(),kind="button",onClick={p.epgUrl="";changed();app.refreshEpg();dismissEdit()})
  }
  "节目单地址"->AddressInputDialog(p.epgUrl,epg=true,onDismiss={edit="节目单来源"},onConfirm={p.epgUrl=it;changed();app.refreshEpg();dismissEdit()})
  "换台预加载"->ChoiceDialog(edit,listOf("关闭","智能").mapIndexed{i,t->ChoiceOption("$i",t)},"${p.preloadMode}",{dismissEdit()}){p.preloadMode=it.toInt();PlaybackSession.active?.applyPreloadSetting();changed();dismissEdit()}
  START_PAGE->ChoiceDialog(edit,listOf(ChoiceOption("home",HOME_PAGE),ChoiceOption("live",LIVE_PAGE)),if(p.startLive)"live"else"home",{dismissEdit()}){p.startLive=it=="live";changed();dismissEdit()}
  "频道合并"->ChoiceDialog(edit,listOf(
   ChoiceOption("off","关闭","不合并相似频道"),
   ChoiceOption("standard","标准","合并名称相近的频道"),
   ChoiceOption("loose","宽松","更宽松地合并，可能误合并相邻频道")
  ),p.mergeSimilarMode.name.lowercase(),{dismissEdit()},singleLineDetails=true){p.mergeSimilarModeRaw=it;scope.launch{app.channels.rebuildChannelsAsync()};changed();dismissEdit()}
  "频道布局"->ChoiceDialog(edit,listOf(ChoiceOption("grid","网格"),ChoiceOption("list","列表")),if(p.gridMode)"grid"else"list",{dismissEdit()}){p.gridMode=it=="grid";changed();dismissEdit()}
  "界面主题"->ChoiceDialog(edit,listOf(ChoiceOption("dark","深色"),ChoiceOption("light","浅色")),if(p.lightTheme)"light"else"dark",{dismissEdit()}){p.lightTheme=it=="light";changed();dismissEdit()}
  "界面字号"->ChoiceDialog(edit,com.nexttv.core.data.Prefs.TEXT_SCALE_STEPS.map{i->ChoiceOption("$i","$i%")},"${p.uiTextScale}",{dismissEdit()},singleLineDetails=true){p.uiTextScale=it.toInt();changed();dismissEdit()}
  "动态效果"->ChoiceDialog(edit,listOf(ChoiceOption("standard","标准"),ChoiceOption("reduced","减弱")),if(p.reduceMotion)"reduced"else"standard",{dismissEdit()}){p.reduceMotion=it=="reduced";changed();dismissEdit()}
  "时间显示"->ChoiceDialog(edit,listOf(ChoiceOption("0","隐藏","不显示右上角时间"),ChoiceOption("1","始终显示","播放时始终显示右上角时间"),ChoiceOption("2","每小时显示","每小时整点显示 ${PLAYER_CLOCK_WINDOW_MS/1000} 秒"),ChoiceOption("3","每半小时显示","每小时 00 分和 30 分显示 ${PLAYER_CLOCK_WINDOW_MS/1000} 秒")),"${p.playerClockMode}",{dismissEdit()}){p.playerClockMode=it.toInt();changed();dismissEdit()}
  REQUEST_PARAMETERS->NetworkRequestDialog({dismissEdit()}){ua,ref->p.defaultUserAgent=ua;p.defaultReferer=ref;changed();dismissEdit()}
  "清除缓存"->TvDialog(edit,{dismissEdit()}){
   val cancel=remember{FocusRequester()}
   val confirm=remember{FocusRequester()}
   LaunchedEffect(Unit){withFrameNanos{};withFrameNanos{};runCatching{cancel.requestFocus()}}
   AppText("将清除频道、节目单、播放源备份、台标缓存和线路失败记录，不会删除订阅、收藏或设置。当前占用 ${CacheStore.format(cacheBytes)}。",Modifier.weight(1f,false).appVerticalScroll(rememberScrollState()),color=NextTvStyle.Text,fontSize=InteractionStyle.body)
   Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(10.dp,Alignment.End),verticalAlignment=Alignment.CenterVertically){
    TvButton("取消",Modifier.focusRequester(cancel),kind="button",onClick={dismissEdit()})
    TvButton("清除缓存",Modifier.focusRequester(confirm),kind="danger",onClick={
     scope.launch{
      cacheBytes=withContext(Dispatchers.IO){CacheStore.clear(view.context)}
      app.epg.clearMemoryCache()
      cacheBytes=withContext(Dispatchers.IO){CacheStore.usage(view.context)}
      changed();dismissEdit()
     }
    })
   }
  }
 }}
}

/** Window pixels, not the design-scaled dp canvas, so HDMI mode changes stay truthful. */
@Composable private fun rememberWindowResolution():String{
 val view=LocalView.current
 var resolution by remember{mutableStateOf("检测中…")}
 DisposableEffect(view){
  val root=view.rootView
  fun refresh(){
   val next=formatWindowResolution(root.width,root.height)
   if(next!=resolution)resolution=next
  }
  refresh()
  val observer=root.viewTreeObserver
  val listener=android.view.ViewTreeObserver.OnGlobalLayoutListener{refresh()}
  observer.addOnGlobalLayoutListener(listener)
  onDispose{if(observer.isAlive)observer.removeOnGlobalLayoutListener(listener)}
 }
 return resolution
}

internal fun formatWindowResolution(width:Int,height:Int):String=if(width>0&&height>0)"$width × $height" else "检测中…"

/** Two editable fields have explicit remote/Tab order; the IME owns text entry only after confirmation. */
@Composable private fun NetworkRequestDialog(onDismiss:()->Unit,onSave:(String,String)->Unit){
 val p=App.get().prefs
 var ua by remember{mutableStateOf(p.defaultUserAgent)};var ref by remember{mutableStateOf(p.defaultReferer)}
 val first=remember{FocusRequester()};val second=remember{FocusRequester()};val save=remember{FocusRequester()}
 var editing by remember{mutableStateOf("")}
 var keyboardSession by remember{mutableStateOf(0)}
 val scroll=rememberScrollState()
 TvDialog(REQUEST_PARAMETERS,onDismiss,keyboardSession=keyboardSession,onKeyboardDismiss={editing="";keyboardSession++}){
  val keyboard=LocalSoftwareKeyboardController.current
  val inputView=LocalView.current;val inWindowModal=LocalInWindowModal.current
  LaunchedEffect(Unit){awaitModalFocusWindow(inputView,inWindowModal);first.requestFocus()}
  LaunchedEffect(editing){if(editing.isNotBlank()){withFrameNanos{};(if(editing=="Referer")first else second).requestFocus();keyboard?.show();withFrameNanos{};scroll.animateScrollTo(if(editing=="Referer")scroll.maxValue else 0)}}
  val field:@Composable (String,String,(String)->Unit,FocusRequester,FocusRequester?,FocusRequester)->Unit={label,value,change,request,up,down->
   TvInputField(value,change,label,Modifier.fillMaxWidth().focusRequester(request).onFocusChanged{if(!it.isFocused&&editing==label)editing=""}.focusProperties{this.up=up?:FocusRequester.Cancel;this.down=down;next=down;previous=up?:FocusRequester.Cancel}.onPreviewKeyEvent{e->
    if(e.nativeKeyEvent.action!=android.view.KeyEvent.ACTION_DOWN||editing.isNotBlank())false else when(TvInput.action(e.nativeKeyEvent.keyCode)){
     InputAction.DOWN->{down.requestFocus();true}
     InputAction.UP->{up?.requestFocus();true}
     InputAction.CONFIRM->{editing=label;keyboardSession++;true}
     else->false
    }
   }.pointerInput(label){awaitEachGesture{awaitFirstDown(requireUnconsumed=false);editing=label;keyboardSession++;waitForUpOrCancellation()}},singleLine=true,readOnly=editing!=label,keyboardOptions=androidx.compose.foundation.text.KeyboardOptions(showKeyboardOnFocus=false))
  }
  Column(Modifier.weight(1f,false).appVerticalScroll(scroll),verticalArrangement=Arrangement.spacedBy(12.dp)){
   field("Referer",ref,{ref=it},first,null,second)
   field("User-Agent",ua,{ua=it},second,first,save)
  }
  TvButton("保存",Modifier.focusRequester(save).focusEdges(down=true,left=true,right=true).focusProperties{up=second;previous=second;down=FocusRequester.Cancel;left=FocusRequester.Cancel;right=FocusRequester.Cancel;next=first},kind="primary",onClick={onSave(ua.trim().ifBlank{com.nexttv.core.data.Prefs.DEFAULT_UA},ref.trim())})
 }
}

/** Settings row title for the fuzzy merge level. */
internal fun mergeModeLabel(mode: SimilarMergeMode): String = when (mode) {
    SimilarMergeMode.OFF -> "关闭"
    SimilarMergeMode.STANDARD -> "标准"
    SimilarMergeMode.LOOSE -> "宽松"
}
