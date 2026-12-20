// SPDX-License-Identifier: GPL-3.0-only
package com.nexttv

import com.nexttv.core.tv.ForbiddenGuard
import com.nexttv.core.tv.PreheatPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 403 先等后判死 + 预热失败退避。
 *
 * 两条规则都是从现场日志里长出来的：
 *  - 1905 网关把上游 403 原样转给我们，起播几秒后抛 403，旧逻辑当场判死跳台；
 *  - 预热连续失败还在每 4 秒重打一次，额度永远回不来。
 */
class ForbiddenGuardTest {
    @Test fun firstTwoForbiddenWaitThenJudgeDead() {
        ForbiddenGuard.reset()
        val url = "http://192.168.9.115:1905/relay/ysp-cctv5.m3u8"
        val t0 = 1_000_000L
        assertEquals(5_000L, ForbiddenGuard.noteForbidden(url, t0))
        assertEquals(15_000L, ForbiddenGuard.noteForbidden(url, t0 + 400L))
        // 等满两轮仍 403：交回判死流程，允许换线/跳台。
        assertNull(ForbiddenGuard.noteForbidden(url, t0 + 800L))
    }

    @Test fun windowExpiryRestartsTheCount() {
        ForbiddenGuard.reset()
        val url = "http://a.example/1.m3u8"
        val t0 = 2_000_000L
        assertEquals(5_000L, ForbiddenGuard.noteForbidden(url, t0))
        assertEquals(15_000L, ForbiddenGuard.noteForbidden(url, t0 + 1_000L))
        // 五分钟后重新给两轮等待：这是新的一次故障，不是刚才那一轮。
        assertEquals(5_000L, ForbiddenGuard.noteForbidden(url, t0 + 6 * 60_000L))
    }

    @Test fun differentRoutesDoNotShareTheCount() {
        ForbiddenGuard.reset()
        val t0 = 3_000_000L
        assertEquals(5_000L, ForbiddenGuard.noteForbidden("http://a.example/1.m3u8", t0))
        assertEquals(5_000L, ForbiddenGuard.noteForbidden("http://a.example/2.m3u8", t0))
    }

    @Test fun firstFrameClearsTheCount() {
        ForbiddenGuard.reset()
        val url = "http://a.example/1.m3u8"
        val t0 = 4_000_000L
        assertEquals(5_000L, ForbiddenGuard.noteForbidden(url, t0))
        assertEquals(15_000L, ForbiddenGuard.noteForbidden(url, t0 + 100L))
        ForbiddenGuard.forget(url)
        // 出过画说明额度回来了，下次再 403 从第一轮重新开始。
        assertEquals(5_000L, ForbiddenGuard.noteForbidden(url, t0 + 200L))
    }

    @Test fun preheatBackoffStartsAtFourSecondsAndCapsAtThirty() {
        assertEquals(0L, PreheatPolicy.failureBackoffMs(0))
        assertEquals(4_000L, PreheatPolicy.failureBackoffMs(1))
        assertEquals(8_000L, PreheatPolicy.failureBackoffMs(2))
        assertEquals(16_000L, PreheatPolicy.failureBackoffMs(3))
        assertTrue(PreheatPolicy.failureBackoffMs(4) <= 30_000L)
        assertEquals(30_000L, PreheatPolicy.failureBackoffMs(12))
    }
}