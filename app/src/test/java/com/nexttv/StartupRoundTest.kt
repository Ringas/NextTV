package com.nexttv

import com.nexttv.core.tv.StartupBudget
import com.nexttv.core.tv.StartupRound
import com.nexttv.core.tv.UhdNotice
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * 起播与预热方案第二块的规则口径：
 *  - 规则 2 分轮快速失败（0.7 / 1.2 / 2.5，随当天网关表现自适应）
 *  - 规则 3 每台 3 次上游接触封顶 + 1 次兜底
 *  - 4K / 8K 三档提示文案
 */
class StartupRoundTest {
    @Before
    fun setUp() {
        StartupRound.reset()
    }

    @After
    fun tearDown() {
        StartupRound.reset()
    }

    @Test
    fun firstRoundUsesBaseWindowWhenThereIsNoHistory() {
        assertEquals(700L, StartupRound.windowFor(0))
        assertEquals(700L, StartupRound.adaptiveWindow())
    }

    @Test
    fun windowsGrowRoundByRound() {
        val first = StartupRound.windowFor(0)
        val second = StartupRound.windowFor(1)
        val third = StartupRound.windowFor(2)
        assertTrue("$first !< $second", first < second)
        assertTrue("$second !< $third", second < third)
        assertEquals(1_200L, second)
        assertEquals(2_500L, third)
        assertEquals(Long.MAX_VALUE, StartupRound.windowFor(StartupRound.MAX_ROUNDS))
    }

    @Test
    fun slowGatewayWidensTheFirstRoundAndStaysWithinTheCap() {
        repeat(5) { StartupRound.recordFirstByte(1_400L) }
        // 1400 × 2.5 = 3500，被夹到上限 2500
        assertEquals(2_500L, StartupRound.adaptiveWindow())
        assertEquals(2_500L, StartupRound.windowFor(0))
    }

    @Test
    fun fastGatewayTightensToTheFloorNotBelow() {
        repeat(5) { StartupRound.recordFirstByte(80L) }
        // 80 × 2.5 = 200，被抬到下限 700：再快也不许把正常线路当坏线路
        assertEquals(700L, StartupRound.adaptiveWindow())
    }

    @Test
    fun adaptiveWindowFollowsMedianNotAverage() {
        repeat(7) { StartupRound.recordFirstByte(600L) }
        StartupRound.recordFirstByte(9_000L) // 一条异常慢的线路不该带偏整轮
        assertEquals(1_500L, StartupRound.adaptiveWindow())
    }

    @Test
    fun samplesAreCappedAndResetClearsThem() {
        repeat(40) { StartupRound.recordFirstByte(500L) }
        assertTrue(StartupRound.sampleCount() <= 16)
        StartupRound.reset()
        assertEquals(0, StartupRound.sampleCount())
        assertEquals(700L, StartupRound.adaptiveWindow())
    }

    @Test
    fun contactBudgetStopsAfterThreeRoutes() {
        assertTrue(StartupBudget.canSwitch(0))
        assertTrue(StartupBudget.canSwitch(1))
        assertTrue(StartupBudget.canSwitch(2))
        assertFalse(StartupBudget.canSwitch(3))
        assertEquals(4, StartupBudget.totalCap())
    }

    @Test
    fun fallbackIsGrantedOnlyOnce() {
        assertTrue(StartupBudget.canFallback(false))
        assertFalse(StartupBudget.canFallback(true))
    }

    @Test
    fun uhdNoticesSaySomethingAViewerCanActOn() {
        // 4K / 8K / 模拟器共用一句：观众只需要知道放不出超高清、换台或换线路。
        assertEquals("该设备不支持超高清，请换台或换线路", UhdNotice.deviceUnsupported(2160))
        assertEquals("该设备不支持超高清，请换台或换线路", UhdNotice.deviceUnsupported(4320))
        assertEquals("4K 起播较慢，请稍候", UhdNotice.waiting(2160))
        assertEquals("8K 起播较慢，请稍候", UhdNotice.waiting(4320))
        assertEquals("4K 线路较慢，正在切换", UhdNotice.routeSlow(2160))
        assertEquals("8K 线路较慢，正在切换", UhdNotice.routeSlow(4320))
        assertTrue(UhdNotice.isEightK(4320))
        assertFalse(UhdNotice.isEightK(2160))
        assertEquals(2160, UhdNotice.uhdHeight(3840L * 2160, "江苏卫视4K"))
        assertEquals(2160, UhdNotice.uhdHeight(0, "普通台", formatWidth = 3840, formatHeight = 2160))
        assertEquals(4000, UhdNotice.uhdHeight(0, "CCTV 8K"))
        assertEquals(4000, UhdNotice.uhdHeight(0, "普通台", videoHeight = 4320))
        assertEquals(0, UhdNotice.uhdHeight(1920L * 1080, "普通台", videoWidth = 1920, videoHeight = 1080))
    }
}