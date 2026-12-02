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

    @Test fun downWrapsFromTheLastChannelToTheFirst() {
        assertEquals(listOf("c4", "c5", "c6", "c0", "c1", "c2"),
            ChannelSwitchPolicy.directionalIds(all, all, "c3", 1))
        assertEquals(listOf("c0", "c1", "c2", "c3", "c4", "c5"),
            ChannelSwitchPolicy.directionalIds(all, all, "c6", 1))
    }

    @Test fun upWrapsFromTheFirstChannelToTheLast() {
        assertEquals(listOf("c6", "c5", "c4", "c3", "c2", "c1"),
            ChannelSwitchPolicy.directionalIds(all, all, "c0", -1))
        assertEquals(listOf("c2", "c1", "c0", "c6", "c5", "c4"),
            ChannelSwitchPolicy.directionalIds(all, all, "c3", -1))
    }

    @Test fun everyWalkCoversTheWholeLineupExactlyOnce() {
        for (direction in listOf(-1, 1)) {
            for (current in all) {
                val walk = ChannelSwitchPolicy.directionalIds(all, all, current, direction)
                assertEquals(all.size - 1, walk.size)
                assertEquals(all.size - 1, walk.toSet().size)
                assertFalse(current in walk)
            }
        }
    }

    @Test fun hiddenChannelAtTheHeadStillFindsTheFirstVisibleChannel() {
        val visible = listOf("c1", "c2", "c3", "c4", "c5", "c6")
        assertEquals(listOf("c1", "c2", "c3", "c4", "c5", "c6"),
            ChannelSwitchPolicy.directionalIds(all, visible, "c0", 1))
        assertEquals(listOf("c6", "c5", "c4", "c3", "c2", "c1"),
            ChannelSwitchPolicy.directionalIds(all, visible, "c0", -1))
    }

    @Test fun hiddenChannelInTheMiddleKeepsItsTrueNeighbours() {
        val visible = listOf("c0", "c2", "c3", "c4", "c5", "c6")
        assertEquals(listOf("c2", "c3", "c4", "c5", "c6", "c0"),
            ChannelSwitchPolicy.directionalIds(all, visible, "c1", 1))
        assertEquals(listOf("c0", "c6", "c5", "c4", "c3", "c2"),
            ChannelSwitchPolicy.directionalIds(all, visible, "c1", -1))
    }

    @Test fun hiddenChannelAtTheTailStillHasAForwardCandidate() {
        val visible = listOf("c0", "c1", "c2", "c3", "c4", "c5")
        assertEquals(listOf("c0", "c1", "c2", "c3", "c4", "c5"),
            ChannelSwitchPolicy.directionalIds(all, visible, "c6", 1))
        assertEquals(listOf("c5", "c4", "c3", "c2", "c1", "c0"),
            ChannelSwitchPolicy.directionalIds(all, visible, "c6", -1))
    }

    @Test fun singleChannelLineupHasNoCandidate() {
        assertTrue(ChannelSwitchPolicy.directionalIds(listOf("c0"), listOf("c0"), "c0", 1).isEmpty())
    }

    @Test fun unknownCurrentChannelHasNoCandidate() {
        assertTrue(ChannelSwitchPolicy.directionalIds(all, all, "missing", 1).isEmpty())
    }

    @Test fun fullLineupWalkIsNotTruncatedToThree() {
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
