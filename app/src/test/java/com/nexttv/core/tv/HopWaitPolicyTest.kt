package com.nexttv.core.tv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 「附近没得挑」之后等多久、怎么说话。
 *
 * 三段时长的边界是这套体验的全部依据，所以每个边都钉一条：8 s 内不许弹错，
 * 15 s 必须给倒计时，45 s 以上不许排定时器，重试只做一次。
 */
class HopWaitPolicyTest {

    private fun decide(reason: HopPlanner.Reason, wait: Long?, retries: Int = 0, source: String? = null) =
        HopWaitPolicy.decide(reason, wait, retries, source)

    @Test fun shortCooldownStaysInLoadingState() {
        // 5 s：观众眼里还是「正在加载」，先给一句「坏了」就是自己制造故障
        val d = decide(HopPlanner.Reason.ALL_COOLING, 5_000L)
        assertEquals(HopWaitPolicy.Mode.QUICK, d.mode)
        assertEquals(5_150L, d.waitMs)
    }

    @Test fun midCooldownGetsACountdown() {
        // 15 s、上游用 Retry-After 明说：超过加载区，改成倒计时 + 后台重挑
        val d = decide(HopPlanner.Reason.ALL_COOLING, 15_000L, source = HopWaitPolicy.SOURCE_STATUS)
        assertEquals(HopWaitPolicy.Mode.COUNTDOWN, d.mode)
        assertEquals(15_300L, d.waitMs)
    }

    @Test fun exactQuickBoundaryStaysQuick() {
        val d = decide(HopPlanner.Reason.ALL_COOLING, HopWaitPolicy.QUICK_MAX_MS)
        assertEquals(HopWaitPolicy.Mode.QUICK, d.mode)
    }

    @Test fun tooLongCooldownDoesNotScheduleAnything() {
        // 90 s：挂个定时器就是骗人，宁可当场说结论
        val d = decide(HopPlanner.Reason.ALL_COOLING, 90_000L)
        assertEquals(HopWaitPolicy.Mode.NONE, d.mode)
        assertFalse(d.scheduled)
    }

    @Test fun quotaExhaustionWaitsForTheReleaseWindow() {
        val d = decide(HopPlanner.Reason.ALL_EXHAUSTED, null)
        assertEquals(HopWaitPolicy.Mode.COUNTDOWN, d.mode)
        assertEquals(HopWaitPolicy.QUOTA_RETRY_MS, d.waitMs)
    }

    @Test fun onlyOneAutomaticRetryPerChain() {
        val d = decide(HopPlanner.Reason.ALL_COOLING, 15_000L, HopWaitPolicy.MAX_AUTO_RETRIES)
        assertEquals(HopWaitPolicy.Mode.NONE, d.mode)
    }

    @Test fun unknownFamilyNeverWaits() {
        // 认不出族不是「上游在忙」，等它没有任何意义
        assertEquals(HopWaitPolicy.Mode.NONE, decide(HopPlanner.Reason.NO_FAMILY, 3_000L).mode)
        assertEquals(HopWaitPolicy.Mode.NONE, decide(HopPlanner.Reason.OK, 3_000L).mode)
    }

    @Test fun countdownTextCarriesTheRemainingSeconds() {
        assertTrue(HopWaitPolicy.countdownText(HopPlanner.Reason.ALL_COOLING, 12).contains("12 秒"))
        assertTrue(HopWaitPolicy.countdownText(HopPlanner.Reason.ALL_EXHAUSTED, 30).contains("额度"))
        // 0 秒不该出现在屏幕上
        assertTrue(HopWaitPolicy.countdownText(HopPlanner.Reason.ALL_COOLING, 0).contains("1 秒"))
    }

    @Test
    fun `body hinted cooldown is retried inside the loading window`() {
        // 正文只说了「现在不给」、没写多久：压到加载区（8 s）先试一次，而不是干等。
        val d = decide(HopPlanner.Reason.ALL_COOLING, 12_000L, source = "body")
        assertEquals(HopWaitPolicy.Mode.QUICK, d.mode)
        assertEquals(HopWaitPolicy.QUICK_MAX_MS + 150L, d.waitMs)
    }

    @Test
    fun `body that names a number is honoured like the header`() {
        // 正文写了「冷却中 12 秒」= 上游自己报的期限，和 Retry-After 一样值得按点等：
        // 8 秒就回去撞一次只会白烧一格接触，还得再等一轮。
        val d = decide(HopPlanner.Reason.ALL_COOLING, 12_000L, source = HopWaitPolicy.SOURCE_BODY_SECONDS)
        assertEquals(HopWaitPolicy.Mode.COUNTDOWN, d.mode)
        assertEquals(12_300L, d.waitMs)
    }

    @Test
    fun `retry after header is honoured as given`() {
        val d = decide(HopPlanner.Reason.ALL_COOLING, 12_000L, source = HopWaitPolicy.SOURCE_STATUS)
        assertEquals(HopWaitPolicy.Mode.COUNTDOWN, d.mode)
        assertEquals(12_300L, d.waitMs)
    }

    @Test
    fun `a retry after that asks for ages is not waited for`() {
        // 上游说 40 秒后再来：这不是「稍等」，挂着定时器就是骗人。
        val d = decide(HopPlanner.Reason.ALL_COOLING, 40_000L, source = HopWaitPolicy.SOURCE_STATUS)
        assertEquals(HopWaitPolicy.Mode.NONE, d.mode)
        assertFalse(d.scheduled)
    }

    @Test
    fun `countdown never exceeds twenty seconds`() {
        assertEquals(20_000L, HopWaitPolicy.COUNTDOWN_MAX_MS)
        assertEquals(15_000L, HopWaitPolicy.QUOTA_RETRY_MS)
        assertEquals(
            HopWaitPolicy.Mode.NONE,
            decide(HopPlanner.Reason.ALL_COOLING, 21_000L, source = HopWaitPolicy.SOURCE_STATUS).mode,
        )
        // 认不出来源时按正文证据处理：压进加载区，而不是按 21 s 干等。
        assertEquals(HopWaitPolicy.Mode.QUICK, decide(HopPlanner.Reason.ALL_COOLING, 21_000L).mode)
    }
}