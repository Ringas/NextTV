// SPDX-License-Identifier: GPL-3.0-only
package com.nexttv.core.tv

import androidx.compose.foundation.MutatePriority
import androidx.compose.foundation.lazy.grid.LazyGridItemInfo
import androidx.compose.foundation.lazy.grid.LazyGridLayoutInfo
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.focus.FocusRequester
import com.nexttv.core.data.Channel
import kotlinx.coroutines.*

/** Input cancellation guards do not affect layout and must not recompose the whole home per key. */
/** Grid item key and focus registry key must be the same string, or "ready" never matches. */
internal fun channelKey(id: String, index: Int) = id + "#" + index

internal class GridInputBookkeeping {
 var job:Job?=null
 var target:String?=null
 var serial=0
 var entering=false
 var entryGeneration=0
 /** 上一次方向键到达的时间，用来识别长按连发。 */
 var lastKeyAt=0L
 /** 上一次方向键的时间：用来识别长按连发（遥控器 repeatCount 常常是 0）。 */
 /** 连发期间直接贴到位，不再排队缓动。 */
 var instant=false
}

internal fun moveHomeGrid(
 action: InputAction,
 all: List<Channel>,
 columns: Int,
 grid: LazyGridState,
 focusers: Map<String, FocusRequester>,
 gridInput: GridInputBookkeeping,
 currentFocusId: () -> String,
 density: Float,
 scope: CoroutineScope,
 reduceMotion: () -> Boolean,
 held: Boolean = false,
): Boolean {
  // 长按移动时每帧都要定位目标：先解析 key 的索引后缀，避免对几万条频道做线性扫描和字符串拼接。
  fun indexOfKey(key:String):Int {
   val suffix=key.substringAfterLast('#').toIntOrNull()
   if(suffix!=null&&suffix in all.indices&&channelKey(all[suffix].id,suffix)==key)return suffix
   return all.indexOfFirst{c->c.id==key}
  }
  fun isFocused(index:Int):Boolean {
   val focus=currentFocusId()
   return focus==channelKey(all[index].id,index)||focus==all[index].id
  }
  val anchor=gridInput.target?:currentFocusId()
  // Duplicate channel ids exist across sources; always resolve by the unique item key first.
  val start=indexOfKey(anchor)
  if(start<0){InputTrace.log("move start<0 target=${gridInput.target} focus=${currentFocusId()}");return false}
  if(action==InputAction.UP&&start<columns){gridInput.job?.cancel();gridInput.target=null;return false}
  val target=gridFocusTarget(start,all.size,columns,action)?:return true
  val key=channelKey(all[target].id,target)
  gridInput.target=key
  // 长按连发时（滚动还在途，或两个键间隔不到 220ms）直接贴到位，不排队缓动；
  // 单次点按没有在途滚动，仍然走缓动，保留落焦质感。
  val now=android.os.SystemClock.uptimeMillis()
  val repeat=now-gridInput.lastKeyAt
  gridInput.instant=held||gridInput.job?.isActive==true||(repeat in 1..220)
  gridInput.lastKeyAt=now
  val margin=12*density
  val rowGap=(if(columns==1)6f else 16f)*density
  fun complete(item:LazyGridItemInfo,layout:LazyGridLayoutInfo):Boolean{
   val top=item.offset.y
   val bottom=top+item.size.height
   // 到达滚动边界时，贴边但完整可见的条目也算就绪，否则第一行/最后一行永远无法聚焦。
   val topOk=top>=layout.viewportStartOffset+margin-1||(!grid.canScrollBackward&&top>=layout.viewportStartOffset-1)
   val bottomOk=bottom<=layout.viewportEndOffset-margin+1||(!grid.canScrollForward&&bottom<=layout.viewportEndOffset+1)
   return topOk&&bottomOk
  }
  val vertical = action == InputAction.UP || action == InputAction.DOWN
  fun distance(top: Float, height: Float, layout: LazyGridLayoutInfo): Float {
   val start = layout.viewportStartOffset + margin
   val end = layout.viewportEndOffset - margin
   val anchor = if (vertical) secondFocusRow(
    height, rowGap,
    (layout.viewportEndOffset - layout.viewportStartOffset).toFloat(), margin
   ) else null
   val delta = when {
    anchor != null -> top - layout.viewportStartOffset - anchor
    top < start -> top - start
    top + height > end -> top + height - end
    else -> 0f
   }
   return if ((delta < 0 && !grid.canScrollBackward) || (delta > 0 && !grid.canScrollForward)) 0f else settledScrollDistance(delta)
  }
  fun ready(index: Int): Boolean {
   val layout = grid.layoutInfo
   return layout.visibleItemsInfo.any {
    it.index == index && complete(it, layout) && distance(it.offset.y.toFloat(), it.size.height.toFloat(), layout) == 0f
   } && focusers.containsKey(channelKey(all[index].id, index))
  }
  fun requester(index: Int): FocusRequester? = focusers[channelKey(all[index].id, index)]
  val readyNow=ready(target)
  InputTrace.log("move start=$start target=$target ready=$readyNow pointer=${InteractionStyle.pointer} jobActive=${gridInput.job?.isActive} hasFocuser=${requester(target)!=null}")
  if(readyNow){
   gridInput.job?.cancel()
   val ok=runCatching{requester(target)?.requestFocus();true}.getOrDefault(false)
   InputTrace.log("move direct focus request ok=$ok")
  }else if(gridInput.job?.isActive!=true)gridInput.job=scope.launch{
   // One scroll owner retains velocity while repeated keys only update its goal.
   // Never cancel/restart a tween for every remote repeat.
   var velocity=0f;var previousFrame=0L;var stalled=0;var lastFocus=-1;var spins=0
   grid.scroll(MutatePriority.UserInput){
    while(isActive&&!InteractionStyle.pointer){
     val frame=withFrameNanos{it}
     if(InteractionStyle.pointer)break
     val elapsed=if(previousFrame==0L).016f else (frame-previousFrame)/1_000_000_000f
     previousFrame=frame
     val goal=gridInput.target?:break
     val goalIndex=indexOfKey(goal);if(goalIndex<0)break
     // 一帧只读一次 layoutInfo：原来每帧读三次，每次都重建可见项快照。
     val layout=grid.layoutInfo
     val first=layout.visibleItemsInfo.firstOrNull()?:break
     var goalItem:LazyGridItemInfo?=null
     var secondRowTop=Float.NaN
     for(item in layout.visibleItemsInfo){
      if(item.index==goalIndex)goalItem=item
      if(secondRowTop.isNaN()&&item.index/columns>first.index/columns)secondRowTop=item.offset.y.toFloat()
     }
     val strideY=if(secondRowTop.isNaN())first.size.height+rowGap else secondRowTop-first.offset.y
     val top=goalItem?.offset?.y?.toFloat()?:first.offset.y+(goalIndex/columns-first.index/columns)*strideY
     val height=(goalItem?.size?.height?:first.size.height).toFloat()
     val dist=distance(top,height,layout)
     if(goalItem!=null&&complete(goalItem,layout)&&dist==0f){
      if(lastFocus!=goalIndex){lastFocus=goalIndex;runCatching{requester(goalIndex)?.requestFocus()}}
      if(isFocused(goalIndex))break
      if(++stalled>=30)break
      continue
     }
     if(dist==0f){velocity=0f;if(++stalled>=30)break;continue}
     val motionScale=currentCoroutineContext()[androidx.compose.ui.MotionDurationScale]?.scaleFactor?:1f
     // 长按连发时一帧贴到位：焦点立刻跟着键走，不再排队 140ms 的缓动。
     // 单次点按仍走缓动，保留原有的落焦质感。
     val instant=gridInput.instant||reduceMotion()||motionScale<=0f
     val step=if(instant)FocusScrollAdvance(dist,0f)else advanceFocusScroll(dist,velocity,elapsed/motionScale,layout.viewportEndOffset.toFloat()-layout.viewportStartOffset,height)
     val moved=scrollBy(step.delta)
     velocity=step.velocity
     if(kotlin.math.abs(moved)<.1f){if(++stalled>=6)break}else stalled=0
     val updated=grid.layoutInfo
     val landed=updated.visibleItemsInfo.firstOrNull{it.index==goalIndex}
     if(landed!=null&&complete(landed,updated)&&distance(landed.offset.y.toFloat(),landed.size.height.toFloat(),updated)==0f){
      if(lastFocus!=goalIndex){lastFocus=goalIndex;runCatching{requester(goalIndex)?.requestFocus()}}
      if(isFocused(goalIndex))break
     }
     if(instant){if(++spins>=16)break;continue}
     // Focus stays on complete same-column rows; this never pins an off-screen
     // old cell or requests a clipped target while the viewport catches up.
     val currentIndex=lastFocus.takeIf{it>=0}?:indexOfKey(currentFocusId()).coerceAtLeast(0)
     val currentChannelId=all.getOrNull(currentIndex)?.id
     var candidate:LazyGridItemInfo?=null
     for(item in updated.visibleItemsInfo){
      if(item.index%columns==goalIndex%columns&&item.index in minOf(currentIndex,goalIndex)..maxOf(currentIndex,goalIndex)&&complete(item,updated)){
       if(candidate==null||if(goalIndex>=currentIndex)item.index>candidate.index else item.index<candidate.index)candidate=item
      }
     }
     val nextIndex=candidate?.index
     if(nextIndex!=null&&all[nextIndex].id!=currentChannelId&&gridInput.target==goal&&!InteractionStyle.pointer){
      lastFocus=nextIndex
      runCatching{requester(nextIndex)?.requestFocus()}
     }
    }
   }
  }
  return true
 }
