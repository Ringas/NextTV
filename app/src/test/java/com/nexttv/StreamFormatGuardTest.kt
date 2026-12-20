// SPDX-License-Identifier: GPL-3.0-only
package com.nexttv

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import com.nexttv.net.StreamFormatGuard

/** 坏清单标记必须是可撤销的：探针后来验到好清单，不该让它继续陪跑 10 分钟。 */
class StreamFormatGuardTest {
    @Test
    fun markThenClearDropsTheSuspicion() {
        val url = "http://192.0.2.10:1905/relay/ysp-test.m3u8"
        StreamFormatGuard.mark(url)
        assertTrue(StreamFormatGuard.isSuspect(url))
        StreamFormatGuard.clear(url)
        assertFalse(StreamFormatGuard.isSuspect(url))
    }

    @Test
    fun clearOnUnknownUrlIsHarmless() {
        val url = "http://192.0.2.11:1905/known-nothing"
        StreamFormatGuard.clear(url)
        assertFalse(StreamFormatGuard.isSuspect(url))
    }
}
