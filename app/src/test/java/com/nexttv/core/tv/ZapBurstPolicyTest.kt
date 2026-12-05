package com.nexttv.core.tv

import com.nexttv.core.data.Channel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 连按合并的目标计算：多次按键应得到"和单按 4 次完全一致"的结果。 */
class ZapBurstPolicyTest {
    private fun ch(n: Int) = Channel("c$n", "name-$n", "", "", "央视", "http://x/$n", "s", number = n)
    private val lineup = (15..20).map(::ch)

    @Test
    fun fourStepsLandFourChannelsAhead() {
        var expected = ch(15)
        repeat(4) {
            expected = zapCandidate(
                ChannelSwitchPolicy.directionalIds(lineup.map { c -> c.id }, lineup.map { c -> c.id }, expected.id, 1)
                    .mapNotNull { id -> lineup.firstOrNull { it.id == id } },
                lineup, expected.id, { false },
            )!!
        }
        assertEquals(ch(19), expected)
        assertEquals(
            expected,
            ZapBurstPolicy.target(ch(15), 1, 4, lineup, lineup, { false }),
        )
    }

    @Test
    fun reverseDirectionIsSymmetric() {
        assertEquals(ch(16), ZapBurstPolicy.target(ch(19), -1, 3, lineup, lineup, { false }))
        // 反向到底后按单按规则从头回绕，不会停在原地。
        assertNotEquals(ch(15), ZapBurstPolicy.target(ch(15), -1, 1, lineup, lineup, { false }))
    }

    @Test
    fun blockedChannelIsSkippedInsideTheBurst() {
        // 17 不可用：第一跳落到 18，再按一次继续到 19，不会停在 17 或重复 18。
        assertEquals(ch(19), ZapBurstPolicy.target(ch(16), 1, 2, lineup, lineup, { it.number == 17 }))
        assertEquals(ch(18), ZapBurstPolicy.target(ch(16), 1, 1, lineup, lineup, { it.number == 17 }))
    }

    @Test
    fun burstNeverReturnsTheCurrentChannel() {
        var at = ch(15)
        repeat(6) { step ->
            val next = ZapBurstPolicy.target(at, 1, 1, lineup, lineup, { false })
            assertNotEquals(at, next)
            at = next
        }
    }

    @Test
    fun stepsAreClampedSoAHeldKeyCannotSpinTheWholeLineup() {
        val huge = ZapBurstPolicy.target(ch(15), 1, 5_000, lineup, lineup, { false })
        assertEquals(ZapBurstPolicy.target(ch(15), 1, ZapBurstPolicy.MAX_STEPS, lineup, lineup, { false }), huge)
        // The clamp only guards a runaway counter; it must never cut a real held
        // key short (it used to be 8, so a held DOWN stopped after eight channels).
        assertTrue(ZapBurstPolicy.MAX_STEPS >= 200)
    }

    @Test
    fun aHeldKeyCrossesMoreThanEightChannels() {
        val big = (1..40).map(::ch)
        assertEquals(ch(36), ZapBurstPolicy.target(ch(1), 1, 35, big, big, { false }))
    }

    @Test
    fun singleChannelLineupStaysPut() {
        val one = listOf(ch(1))
        assertEquals(ch(1), ZapBurstPolicy.target(ch(1), 1, 3, one, one, { false }))
    }

    @Test
    fun aPressAfterTheQuietWindowStartsANewRun() {
        assertTrue(ZapBurstPolicy.startsNewBurst(true, true, ZapBurstPolicy.BURST_HOLD_MILLIS))
        assertTrue(ZapBurstPolicy.startsNewBurst(true, true, 2_000))
    }

    @Test
    fun aPressInsideTheHoldWindowContinuesTheSameRunEvenAfterAFrameShowed() {
        // The drift bug: an intermediate hop painted, the next key re-anchored one
        // channel away, so DOWN/UP x6 landed on the neighbour of the origin.
        assertFalse(ZapBurstPolicy.startsNewBurst(true, true, 200))
        assertFalse(ZapBurstPolicy.startsNewBurst(true, true, 1))
    }

    @Test
    fun theFirstPressOfASequenceAlwaysStartsARun() {
        assertTrue(ZapBurstPolicy.startsNewBurst(false, false, 0))
        assertTrue(ZapBurstPolicy.startsNewBurst(false, true, 0))
    }

    @Test
    fun aSlowPressAfterTheHoldWindowStartsANewRunEvenIfTheLastTuneNeverPainted() {
        // 真机 r36：CCTV12#13 那一跳还没出画，观众 4 s 后再按一次，
        // 旧规则把它并进上一段，落点变成 +5 台（CCTV12#13 -> CCTV17#18）。
        // 停手超过 BURST_HOLD_MILLIS 就是一次新的单键，必须只走一格。
        assertTrue(ZapBurstPolicy.startsNewBurst(true, false, 5_000))
        assertTrue(ZapBurstPolicy.startsNewBurst(true, false, ZapBurstPolicy.BURST_HOLD_MILLIS))
        // 真正的连按（< 1 s）仍然合并成一段。
        assertFalse(ZapBurstPolicy.startsNewBurst(true, false, 600))
    }
}
