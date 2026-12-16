// SPDX-License-Identifier: GPL-3.0-only
// Next TV — Compose for TV implementation.
package com.nexttv.core.tv

/**
 * A227：信息栏自动隐藏的三个阶段。
 *
 * 规则只有一句话——**频道没出画就一直显示，出画之后再算 5 秒**。之前漏掉的正是
 * 「长按滚台」这一段：按住方向键时只滚信息栏里的台名/编号（A118），播放器并没有
 * 落台，所以此刻既没有"出画"也不该开始倒计时；旧实现照样按上一次的 deadline 收栏，
 * 于是长按还没松开，信息栏先自己消失了。
 *
 * 单独抽成纯函数是为了能覆盖住这条规则，不用真机也能回归。
 */
internal enum class InfoBarPhase {
    /** 长按滚台进行中：目标台还没下发，栏必须常显。 */
    PREVIEWING,

    /** 已经落台（或刚起播），首帧还没出来：栏常显，等出画。 */
    WAITING_FIRST_FRAME,

    /** 有画面（或有失败提示）了：正常倒计时，到点收栏。 */
    COUNTDOWN,
}

internal object InfoBarAutoHidePolicy {
    fun phase(previewing: Boolean, waitingFirstFrame: Boolean, rendered: Boolean, failed: Boolean): InfoBarPhase = when {
        previewing -> InfoBarPhase.PREVIEWING
        waitingFirstFrame && !(rendered || failed) -> InfoBarPhase.WAITING_FIRST_FRAME
        else -> InfoBarPhase.COUNTDOWN
    }
}