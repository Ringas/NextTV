// SPDX-License-Identifier: GPL-3.0-only
package com.nexttv.core.tv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * HTTP `Retry-After`：上游自己说的等待时长，是全协议通行字段，不针对任何一家网关。
 */
class RetryAfterPolicyTest {

    @Test
    fun `seconds form is honoured`() {
        assertEquals(12_000L, GatewayCooldown.retryAfterMs("12"))
    }

    @Test
    fun `short values are clamped up to the floor`() {
        assertEquals(3_000L, GatewayCooldown.retryAfterMs("0"))
    }

    @Test
    fun `long values are clamped down to the ceiling`() {
        assertEquals(60_000L, GatewayCooldown.retryAfterMs("3600"))
    }

    @Test
    fun `http date form is converted to a wait`() {
        // 固定基准时间，避免依赖系统时钟：Sun, 06 Nov 1994 08:49:37 GMT
        val now = 784111777000L
        val wait = GatewayCooldown.retryAfterMs("Sun, 06 Nov 1994 08:50:07 GMT", now)
        assertEquals(30_000L, wait)
    }

    @Test
    fun `past date collapses to the floor`() {
        val now = 784111777000L
        assertEquals(3_000L, GatewayCooldown.retryAfterMs("Sun, 06 Nov 1994 08:49:00 GMT", now))
    }

    @Test
    fun `missing or unparsable header means no claim`() {
        assertNull(GatewayCooldown.retryAfterMs(null))
        assertNull(GatewayCooldown.retryAfterMs("  "))
        assertNull(GatewayCooldown.retryAfterMs("-5"))
        assertNull(GatewayCooldown.retryAfterMs("later please"))
    }
}