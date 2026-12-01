package com.nexttv

import com.nexttv.core.tv.AutoRecoveryPolicy
import com.nexttv.core.tv.ChannelSwitchPolicy
import com.nexttv.core.tv.ProbeGatePolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ChannelSwitchPolicyTest {
    private val all = (0 until 7).map { "c$it" }

    @Test fun downStaysDownAndNeverWrapsAtTheEnd() {
        assertEquals(listOf("c4", "c5", "c6"), ChannelSwitchPolicy.directionalIds(all, all, "c3", 1))
        assertTrue(ChannelSwitchPolicy.directionalIds(all, all, "c6", 1).isEmpty())
        assertTrue(ChannelSwitchPolicy.directionalIds(all, all, "c0", -1).isEmpty())
    }

    @Test fun upStaysUpAndNeverWrapsAtTheStart() {
        assertEquals(listOf("c2", "c1", "c0"), ChannelSwitchPolicy.directionalIds(all, all, "c3", -1))
        assertEquals(listOf("c0"), ChannelSwitchPolicy.directionalIds(all, all, "c1", -1))
        assertTrue(ChannelSwitchPolicy.directionalIds(all, all, "c0", -1).isEmpty())
    }

    @Test fun hiddenChannelAtTheHeadStillFindsTheFirstVisibleChannel() {
        val visible = listOf("c1", "c2", "c3", "c4", "c5", "c6")
        assertEquals(listOf("c1", "c2", "c3", "c4", "c5", "c6"),
            ChannelSwitchPolicy.directionalIds(all, visible, "c0", 1))
        assertTrue(ChannelSwitchPolicy.directionalIds(all, visible, "c0", -1).isEmpty())
    }

    @Test fun hiddenChannelInTheMiddleStartsAtItsTrueNeighbour() {
        val visible = listOf("c0", "c2", "c3", "c4", "c5", "c6")
        assertEquals(listOf("c2", "c3", "c4", "c5", "c6"),
            ChannelSwitchPolicy.directionalIds(all, visible, "c1", 1))
        assertEquals(listOf("c0"), ChannelSwitchPolicy.directionalIds(all, visible, "c1", -1))
    }

    @Test fun hiddenChannelAtTheTailHasNoForwardCandidate() {
        val visible = listOf("c0", "c1", "c2", "c3", "c4", "c5")
        assertTrue(ChannelSwitchPolicy.directionalIds(all, visible, "c6", 1).isEmpty())
        assertEquals(listOf("c5", "c4", "c3", "c2", "c1", "c0"),
            ChannelSwitchPolicy.directionalIds(all, visible, "c6", -1))
    }

    @Test fun fullLineupScanIsNotTruncatedToThree() {
        assertEquals(89, ChannelSwitchPolicy.directionalIds(
            (0 until 90).map { "c$it" }, (0 until 90).map { "c$it" }, "c0", 1).size)
    }

    @Test fun hardFailureCanWalkSmallLineupAndStaysBoundedOnLargeOne() {
        assertTrue(AutoRecoveryPolicy.canHop(0, 0, definitive = true, visibleCount = 7))
        assertTrue(AutoRecoveryPolicy.canHop(5, 0, definitive = true, visibleCount = 7))
        assertFalse(AutoRecoveryPolicy.canHop(6, 0, definitive = true, visibleCount = 7))
        assertTrue(AutoRecoveryPolicy.canHop(0, 0, definitive = true, visibleCount = 90))
        assertTrue(AutoRecoveryPolicy.canHop(6, 0, definitive = true, visibleCount = 90))
        assertFalse(AutoRecoveryPolicy.canHop(8, 0, definitive = true, visibleCount = 90))
        assertTrue(AutoRecoveryPolicy.canHop(0, 0, definitive = false, visibleCount = 7))
        assertFalse(AutoRecoveryPolicy.canHop(2, 1, definitive = false, visibleCount = 7))
    }

    @Test fun channelHopLimitNeverExceedsVisibleCandidates() {
        assertEquals(6, AutoRecoveryPolicy.channelHopLimit(7))
        assertEquals(8, AutoRecoveryPolicy.channelHopLimit(90))
        assertEquals(1, AutoRecoveryPolicy.channelHopLimit(1))
    }

    @Test fun searchPausedOnlyWhenCapLeavesUntriedChannels() {
        assertFalse(AutoRecoveryPolicy.searchPaused(6, 7))
        assertTrue(AutoRecoveryPolicy.searchPaused(8, 90))
        assertFalse(AutoRecoveryPolicy.searchPaused(0, 90))
    }

    @Test fun probeGateOnlyAllowsFullScanWhenIdle() {
        assertEquals(ProbeGatePolicy.Mode.IDLE, ProbeGatePolicy.mode(false, false, false))
        assertEquals(ProbeGatePolicy.Mode.PLAYING, ProbeGatePolicy.mode(true, false, false))
        assertEquals(ProbeGatePolicy.Mode.RECOVERING, ProbeGatePolicy.mode(true, true, false))
        assertEquals(ProbeGatePolicy.Mode.RECOVERING, ProbeGatePolicy.mode(true, false, true))
        assertEquals(ProbeGatePolicy.Mode.RECOVERING, ProbeGatePolicy.mode(true, false, false, true))
        assertEquals(ProbeGatePolicy.Mode.PLAYING, ProbeGatePolicy.mode(true, false, false, false))
        assertTrue(ProbeGatePolicy.allowsFullScan(ProbeGatePolicy.Mode.IDLE))
        assertFalse(ProbeGatePolicy.allowsFullScan(ProbeGatePolicy.Mode.PLAYING))
        assertTrue(ProbeGatePolicy.allowsBackgroundSweep(ProbeGatePolicy.Mode.IDLE))
        assertTrue(ProbeGatePolicy.allowsBackgroundSweep(ProbeGatePolicy.Mode.PLAYING))
        assertFalse(ProbeGatePolicy.allowsBackgroundSweep(ProbeGatePolicy.Mode.RECOVERING))
        assertEquals(0, ProbeGatePolicy.concurrency(ProbeGatePolicy.Mode.RECOVERING, 8, 1))
    }
}
