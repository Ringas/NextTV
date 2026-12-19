package com.nexttv.core.tv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** 冷却等待的分界：8 s 以内等，超过直接跳台。 */
class HoldPolicyTest {
    @Test fun waitsInsideTheWindow() {
        assertEquals(8_000L, HoldPolicy.familyWaitMs(8_000L))
        assertEquals(3_200L, HoldPolicy.familyWaitMs(3_200L))
    }

    @Test fun refusesToWaitBeyondTheWindow() {
        assertNull(HoldPolicy.familyWaitMs(8_001L))
        // 电视实测里 relay 网关自报 17 s，扣完到失败那一刻还剩 193 s 的那种。
        assertNull(HoldPolicy.familyWaitMs(193_244L))
    }

    @Test fun shortCooldownStillGetsATimer() {
        assertEquals(HoldPolicy.MIN_WAIT_MS, HoldPolicy.familyWaitMs(0L))
        assertEquals(HoldPolicy.MIN_WAIT_MS, HoldPolicy.familyWaitMs(20L))
    }
}
