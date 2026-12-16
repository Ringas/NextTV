package com.nexttv

import com.nexttv.core.tv.InfoBarAutoHidePolicy
import com.nexttv.core.tv.InfoBarPhase
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * A227：信息栏「没出画就一直显示，出画后再算 5 秒」。
 *
 * 真机反馈的缺陷是长按方向键还没松手，信息栏先自己收了——因为按住滚台时并没有
 * 落台，本来就不该起算倒计时。
 */
class InfoBarAutoHidePolicyTest {
    private fun phase(previewing: Boolean = false, waiting: Boolean = false, rendered: Boolean = false, failed: Boolean = false) =
        InfoBarAutoHidePolicy.phase(previewing, waiting, rendered, failed)

    @Test
    fun holdingDirectionKeyKeepsBarEvenIfPictureIsOnScreen() {
        // 长按滚台时，屏幕上放的还是旧台（rendered=true），但栏不能收。
        assertEquals(InfoBarPhase.PREVIEWING, phase(previewing = true, waiting = false, rendered = true))
        assertEquals(InfoBarPhase.PREVIEWING, phase(previewing = true, waiting = true, rendered = false))
    }

    @Test
    fun afterReleaseTheBarWaitsForTheNewChannelToPaint() {
        assertEquals(InfoBarPhase.WAITING_FIRST_FRAME, phase(waiting = true, rendered = false))
        assertEquals(InfoBarPhase.WAITING_FIRST_FRAME, phase(waiting = true, rendered = false, failed = false))
    }

    @Test
    fun firstFrameStartsTheFiveSecondCountdown() {
        assertEquals(InfoBarPhase.COUNTDOWN, phase(waiting = true, rendered = true))
    }

    @Test
    fun failureAlsoEndsTheWaitSoTheBarCanRetire() {
        assertEquals(InfoBarPhase.COUNTDOWN, phase(waiting = true, rendered = false, failed = true))
    }

    @Test
    fun ordinaryCountdownPathIsUnchanged() {
        assertEquals(InfoBarPhase.COUNTDOWN, phase(waiting = false, rendered = true))
    }
}