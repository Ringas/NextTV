// SPDX-License-Identifier: GPL-3.0-only
package com.nexttv.core.tv

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 「连续两个死台」为什么停在第二个台上。
 *
 * 电视实测（2026-12-19 15:02）：点 171 测试A死台 → 自动跳到 172 测试B死台，
 * 172 报「无法连接到播放源」后不再跳，日志是
 * `hop-gate ch=172 gate=browsing intentional=false`。
 *
 * `attempt()` 在换台时把 `intentionalPick` 置 false（「跳过去的台不是观众点的」），
 * 而跳台是在 300 ms 内发生的，2 秒的「刚换台保护」还在窗口里 —— 于是整条跳台链
 * 只允许跳一次。跳台链必须能一直跳到能播的台，上限由硬/软跳台额度管。
 */
class HopChainTest {
    private val settle = AutoRecoveryPolicy.MANUAL_ZAP_SETTLE_MILLIS

    @Test
    fun hopChainIsNotBrowsingEvenRightAfterTheHop() {
        // 跳台刚落地 300 ms，观众没按任何键：这一台不是观众选的，不能当成「正在换台」。
        assertFalse(AutoRecoveryPolicy.browsingNow(intentional = true, now = 1_000L, lastManualZapAt = 700L))
    }

    @Test
    fun secondDeadChannelInChainCanHopAgain() {
        val now = 1_000L
        // 链上第二台：intentional 由 hopChain 提供，因此不该被 2 秒窗口拦住。
        val chain = AutoRecoveryPolicy.browsingNow(intentional = true, now = now, lastManualZapAt = now - 300L)
        assertFalse(chain)
        // 额度还在（第一跳记 1 次硬失败）→ 允许继续跳。
        assertTrue(AutoRecoveryPolicy.canHop(channelHops = 1, softHops = 0, definitive = true, visibleCount = 173))
    }

    @Test
    fun viewerPressingKeysStillBlocksHopping() {
        // 观众按了上下键：intentional=false 且 2 秒窗口内 → 不跳，每次按键只走一台。
        assertTrue(AutoRecoveryPolicy.browsingNow(intentional = false, now = 1_000L, lastManualZapAt = 800L))
        // 停手超过 2 秒，回到「该跳就跳」。
        assertFalse(AutoRecoveryPolicy.browsingNow(intentional = false, now = 800L + settle, lastManualZapAt = 800L))
    }

    @Test
    fun noManualZapAtAllMeansNotBrowsing() {
        assertFalse(AutoRecoveryPolicy.browsingNow(intentional = false, now = 5_000L, lastManualZapAt = 0L))
    }

    @Test
    fun hardHopBudgetStillCapsTheChain() {
        // 跳台链不是无限的：硬失败最多 8 跳（可见列表很大时也不越过列表长度）。
        assertTrue(AutoRecoveryPolicy.canHop(channelHops = 7, softHops = 0, definitive = true, visibleCount = 148))
        assertFalse(AutoRecoveryPolicy.canHop(channelHops = 8, softHops = 0, definitive = true, visibleCount = 148))
        // 软失败仍然只给一跳：链上的软失败不因为 hopChain 就无限续。
        assertFalse(AutoRecoveryPolicy.canHop(channelHops = 0, softHops = 1, definitive = false, visibleCount = 148))
    }
}