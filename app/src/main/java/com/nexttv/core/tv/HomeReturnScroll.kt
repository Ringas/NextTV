package com.nexttv.core.tv

import androidx.compose.foundation.MutatePriority
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.MotionDurationScale
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive

/**
 * 首页「回到顶部」的滚动动画：把网格拉回第一行，按帧推进、按行距换算。
 *
 * 抽出来的理由不是行数，而是可测性：这段逻辑原先埋在 `HomeScreen` 的局部函数里，
 * 和焦点恢复、返回键状态机混在一起，只能靠遥控器肉眼看。现在它是一个参数明确的
 * suspend 函数——输入网格状态、列数、是否减弱动效，输出就是滚动本身。
 *
 * 三条必须保留的行为（都来自实测踩坑）：
 *  - 每帧只挪一段，不做「一口气追到目标」的补间：长帧后一次跳多行会把整屏
 *    item 的 composition 压进同一帧，反而更卡；
 *  - 距离只剩亚像素时才吸附，绝不吸附一行之外的东西（否则会突然跳一行）；
 *  - 连续三帧几乎没动就放弃，交给调用方兜底 `scrollToItem(0)`。
 */
internal suspend fun scrollHomeGridToTop(grid: LazyGridState, columns: Int, reduceMotion: Boolean) {
    val layout = grid.layoutInfo
    val rows = layout.visibleItemsInfo.distinctBy { it.row }.sortedBy { it.row }
    val stride = if (rows.size > 1) (rows[1].offset.y - rows[0].offset.y).toFloat()
    else (rows.firstOrNull()?.size?.height ?: 1).toFloat()
    val distance = grid.firstVisibleItemIndex / columns * stride + grid.firstVisibleItemScrollOffset
    if (distance <= 0f) return
    if (reduceMotion) {
        grid.scrollToItem(0)
        return
    }
    grid.scroll(MutatePriority.UserInput) {
        var remaining = distance
        var velocity = 0f
        var previous = 0L
        var stalled = 0
        while (remaining > 1f && currentCoroutineContext().isActive) {
            val frame = withFrameNanos { it }
            val dt = if (previous == 0L) .016f else (frame - previous) / 1_000_000_000f
            previous = frame
            val scale = currentCoroutineContext()[MotionDurationScale]?.scaleFactor ?: 1f
            val step = if (scale <= 0f) FocusScrollAdvance(-remaining, 0f)
            else advanceReturnScroll(
                -remaining,
                velocity,
                dt / scale,
                (layout.viewportEndOffset - layout.viewportStartOffset).toFloat(),
                stride,
            )
            val moved = -scrollBy(step.delta)
            if (moved < .1f) {
                if (++stalled >= 3) break
            } else stalled = 0
            remaining -= moved
            velocity = step.velocity
        }
        // Only the subpixel remainder is snapped, never an off-screen row.
        if (remaining in 0f..1f) scrollBy(-remaining)
    }
}