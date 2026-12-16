package com.nexttv

import com.nexttv.core.tv.FirstFrameWatchdogPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class FirstFrameWatchdogPolicyTest {
    @Test fun productionBudgetAllowsSlowFirstFrameButCapsAtThirtySeconds() {
        assertEquals(30_000L, FirstFrameWatchdogPolicy.hardWaitMillis(45_000L))
        assertEquals(10_000L, FirstFrameWatchdogPolicy.zeroDataWaitMillis(45_000L))
        assertNull(FirstFrameWatchdogPolicy.failure(20_000L, 500L, 45_000L))
        assertEquals(
            "FIRST_FRAME_OR_BUFFER_TIMEOUT",
            FirstFrameWatchdogPolicy.failure(30_000L, 500L, 45_000L)?.code,
        )
    }

    @Test fun noDataFailsBeforeHardDeadline() {
        assertEquals(
            "FIRST_FRAME_NO_DATA",
            FirstFrameWatchdogPolicy.failure(1_000L, 10_000L, 45_000L)?.code,
        )
    }

    @Test fun shortenedInstrumentationBudgetScalesDown() {
        assertEquals(4_000L, FirstFrameWatchdogPolicy.hardWaitMillis(4_000L))
        // 上游冷会话要 4.6 s 才吐第一个字节，零数据阈值不再跟着预算缩到 4 s 以下；
        // 短预算由硬上限兜底，零数据守卫保底 7 s。
        assertEquals(7_000L, FirstFrameWatchdogPolicy.zeroDataWaitMillis(4_000L))
        assertNull(FirstFrameWatchdogPolicy.failure(1_500L, 1_500L, 4_000L))
        // 有字节在进来时硬等待放宽到 1.6 倍（4 s → 6.4 s），所以 4.2 s 还不算超时；
        // 到 6.4 s 才是「一直在下数据但首帧没出来」。
        assertNull(FirstFrameWatchdogPolicy.failure(4_200L, 900L, 4_000L))
        assertEquals(
            "FIRST_FRAME_OR_BUFFER_TIMEOUT",
            FirstFrameWatchdogPolicy.failure(6_400L, 900L, 4_000L)?.code,
        )
    }
}
