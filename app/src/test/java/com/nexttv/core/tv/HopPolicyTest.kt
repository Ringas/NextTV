// SPDX-License-Identifier: GPL-3.0-only
package com.nexttv.core.tv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 「预算耗尽后放不放行跳台」的边界。
 *
 * 这一支在电视上始终没被真实样本触发过（连点 8 个台全部能播，relay 也只是
 * 负缓存、0.3 秒后重试即可），所以只能在这里把六道闸门逐个钉住。
 */
class HopPolicyTest {
    private val now = 100_000L

    /** 一个「该跳台」的基准：观众没按键、线路判死、还有候选台。 */
    private fun base(
        autoRecovery: Boolean = true,
        autoHop: Boolean = true,
        intentionalPick: Boolean = true,
        manualPick: Boolean = false,
        quietRecovery: Boolean = false,
        now: Long = this.now,
        lastManualZapAt: Long = 0L,
        hopsUsed: Int = 0,
        softHopsUsed: Int = 0,
        definitive: Boolean = true,
        lineupSize: Int = 148,
        candidateAvailable: Boolean = true,
    ) = HopPolicy.afterBudgetExhausted(
        autoRecovery, autoHop, intentionalPick, manualPick, quietRecovery,
        now, lastManualZapAt, hopsUsed, softHopsUsed, definitive, lineupSize, candidateAvailable,
    )

    @Test
    fun deadChannelWithCandidatesIsAllowedToHop() {
        val v = base()
        assertTrue(v.allowed)
        assertEquals(HopPolicy.OK, v.reason)
    }

    /**
     * 这条是本轮 bug 的回归位：预算耗尽原本会连带拦住跳台，多线路台（竞速
     * 一次记两格）于是比单线路台更难自救。预算只该封顶「本台的上游接触」。
     */
    @Test
    fun budgetExhaustionDoesNotBlockHopByItself() {
        val v = base(hopsUsed = 0, softHopsUsed = 0)
        assertTrue("预算耗尽本身不该是拒绝理由", v.allowed)
    }

    @Test
    fun autoHopSwitchOffStopsEverything() {
        val v = base(autoHop = false)
        assertFalse(v.allowed)
        assertEquals(HopPolicy.AUTO_HOP_OFF, v.reason)
    }

    @Test
    fun killingAutoRecoveryStopsEverything() {
        val v = base(autoRecovery = false)
        assertFalse(v.allowed)
        assertEquals(HopPolicy.DISABLED, v.reason)
    }

    @Test
    fun manualRoutePickIsNotUndoneByAHop() {
        val v = base(manualPick = true)
        assertFalse(v.allowed)
        assertEquals(HopPolicy.MANUAL_PICK, v.reason)
    }

    @Test
    fun quietRecoveryKeepsItsTurn() {
        val v = base(quietRecovery = true)
        assertFalse(v.allowed)
        assertEquals(HopPolicy.QUIET_RECOVERY, v.reason)
    }

    @Test
    fun zappingViewerGetsOneChannelPerPress() {
        val v = base(intentionalPick = false, lastManualZapAt = now - 400L)
        assertFalse(v.allowed)
        assertEquals(HopPolicy.ZAPPING, v.reason)
    }

    /** 明确点台跳过「刚换台」保护：观众要看的是内容，不是一分钟的等待。 */
    @Test
    fun intentionalPickBypassesZapSettle() {
        val v = base(intentionalPick = true, lastManualZapAt = now - 400L)
        assertTrue(v.allowed)
    }

    @Test
    fun exactlyAtSettleBoundaryCountsAsSettled() {
        val v = base(intentionalPick = false, lastManualZapAt = now - AutoRecoveryPolicy.MANUAL_ZAP_SETTLE_MILLIS)
        assertTrue(v.allowed)
    }

    @Test
    fun hardHopCapStopsTheWalk() {
        val v = base(hopsUsed = AutoRecoveryPolicy.MAX_CHANNEL_HOPS)
        assertFalse(v.allowed)
        assertEquals(HopPolicy.HOP_BUDGET, v.reason)
    }

    @Test
    fun softFailureOnlyGetsOneHop() {
        val v = base(definitive = false, softHopsUsed = AutoRecoveryPolicy.MAX_SOFT_CHANNEL_HOPS)
        assertFalse(v.allowed)
        assertEquals(HopPolicy.HOP_BUDGET, v.reason)
    }

    @Test
    fun smallLineupUsesItsOwnCap() {
        // 3 个台：上限是 2 跳，用掉 1 跳仍可跳，用掉 2 跳就到顶。
        assertTrue(base(hopsUsed = 1, lineupSize = 3).allowed)
        assertEquals(HopPolicy.HOP_BUDGET, base(hopsUsed = 2, lineupSize = 3).reason)
    }

    @Test
    fun noCandidateIsItsOwnReason() {
        val v = base(candidateAvailable = false)
        assertFalse(v.allowed)
        assertEquals(HopPolicy.NO_CANDIDATE, v.reason)
    }

    /** 拒绝原因必须先于「没候选」判定，否则日志会把开关问题报成没台可跳。 */
    @Test
    fun denialReasonPrefersTheEarlierGate() {
        assertEquals(HopPolicy.AUTO_HOP_OFF, base(autoHop = false, candidateAvailable = false).reason)
        assertEquals(HopPolicy.MANUAL_PICK, base(manualPick = true, candidateAvailable = false).reason)
    }
}