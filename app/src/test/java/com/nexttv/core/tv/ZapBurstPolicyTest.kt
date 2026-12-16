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
    fun aHeldKeyCrossesMoreThanEightChannels() {
        // A120：以前合并步数写死封 8，长按到底也只跳 8 个台；现在跟着频道表走。
        val wide = (1..20).map(::ch)
        assertEquals(ch(15), ZapBurstPolicy.target(ch(1), 1, 14, wide, wide, { false }))
    }

    @Test
    fun aHeldKeyStopsBeforeOneFullLap() {
        // 整表 6 台：连按 500 次最多走 5 步，落在最后一台，不会绕回起点也不会多刷几圈。
        val huge = ZapBurstPolicy.target(ch(15), 1, 500, lineup, lineup, { false })
        assertEquals(ch(20), huge)
        assertEquals(ZapBurstPolicy.target(ch(15), 1, 5, lineup, lineup, { false }), huge)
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
    fun anUnpaintedRunKeepsItsAnchorNoMatterHowSlowTheKeysAre() {
        // adb keyevents arrive 500-800 ms apart; a slow burst must still merge.
        assertFalse(ZapBurstPolicy.startsNewBurst(true, false, 5_000))
    }
}
