// SPDX-License-Identifier: GPL-3.0-only
package com.nexttv.core.tv

/**
 * 「附近暂时没有能去的台」之后要不要等、等多久、怎么说话。
 *
 * 三种时长对应三种体感，这也是这套数值的唯一依据：
 *
 *  - **≤ 8 s**：观众还在「正在加载」的心理区里。原地转圈（不弹错），到点自己跳。
 *  - **8–20 s**：已经意识到卡了，但愿意再给一次机会。给倒计时，**不锁界面**，
 *    观众想自己换台随时能走；后台到点重下一次（只一次）。
 *  - **> 20 s**：再挂着定时器就是骗人。直接给终态文案 + 可操作出口。
 *
 * 等多久还要看「凭什么说它在冷却」，两种证据差一个量级：
 *
 *  - `status`：上游自己回的 `Retry-After`，说几秒就几秒，照它等（超过 15 s
 *    就不等了——那已经不是「稍等」而是「歇业」）；
 *  - `body`：从中文正文里猜出来的秒数，通常写得比实际保守（写 12 秒，实际两三秒
 *    就通了），一律压到「加载区」以内（≤8 s）先试一次，比对着一个虚高的数字
 *    干等 12 秒体感好得多。
 *
 * 重试只做一次：上游自报的冷却通常是十几秒（relay 就说「17 秒后再来」），过了
 * 基本就通；第二次重试的收益很低，却要多打一次上游——而这套代码的一个硬约定
 * 就是「不对上游做无意义的探测」。
 *
 * 额度用尽走的是第三种等待：本地记账的跳台额度按 30 秒窗口归还，等这个窗口
 * 的一半（15 s）既不给上游添压力，也比甩给观众一句「源站繁忙」有用。
 */
internal object HopWaitPolicy {

    /** 这一段以内算「还在加载」，原地转圈，不弹错。 */
    const val QUICK_MAX_MS = 8_000L

    /** 倒计时等待的上限：超过它就不排定时器了，直接说结论。 */
    const val COUNTDOWN_MAX_MS = 20_000L

    /** 上游用 `Retry-After` 说话时的等待上限：再久就不值得等。 */
    const val STATUS_WAIT_MAX_MS = 15_000L

    /** 正文自报的冷却超过这个数，就不再当成「稍等」——那是歇业，直接说结论。 */
    const val BODY_WAIT_MAX_MS = 30_000L

    /** 跳台额度的归还窗口。 */
    const val QUOTA_RETRY_MS = 15_000L

    /** 太短的冷却不值得排定时器，给个下限。 */
    const val MIN_WAIT_MS = 150L

    /** 一次自救链里「等 → 重试」只做一次。 */
    const val MAX_AUTO_RETRIES = 1

    /** 冷却来源标记，与 [FamilyCooldowns.sourceOf] 一致。 */
    const val SOURCE_STATUS = "status"

    /** 正文里写明了「N 秒」：和状态码那一路同样可信，只是载体不同。 */
    const val SOURCE_BODY_SECONDS = "body-n"

    enum class Mode { NONE, QUICK, COUNTDOWN }

    data class Decision(val mode: Mode, val waitMs: Long) {
        val scheduled: Boolean get() = mode != Mode.NONE

        companion object {
            val NONE = Decision(Mode.NONE, 0L)
        }
    }

    /**
     * @param reason [HopPlanner.plan] 给出的空结果原因
     * @param shortestWaitMs 候选族里最短的剩余冷却（毫秒）
     * @param retriesUsed 本次自救链已经等过几次
     * @param source 那族冷却的证据来源（`status` / `body` / 空）
     */
    fun decide(
        reason: HopPlanner.Reason,
        shortestWaitMs: Long?,
        retriesUsed: Int,
        source: String? = null,
    ): Decision {
        if (retriesUsed >= MAX_AUTO_RETRIES) return Decision.NONE
        return when (reason) {
            HopPlanner.Reason.ALL_COOLING -> {
                val raw = shortestWaitMs ?: return Decision.NONE
                if (raw <= 0L) return Decision.NONE
                // 上游明说的秒数照它等（`Retry-After` 头和正文里的「N 秒」同权），
                // 但超过 15 s 就说明这条上游不是「稍等」；正文只说了一句「现在不给」
                // 又没写多久的，才压进加载区先试一次。
                val explicit = source == SOURCE_STATUS || source == SOURCE_BODY_SECONDS
                val wait = if (explicit) {
                    if (raw > STATUS_WAIT_MAX_MS) return Decision.NONE else raw
                } else {
                    // 正文说「要歇 40 秒以上」和 Retry-After 说一样：不是稍等。
                    if (raw > BODY_WAIT_MAX_MS) return Decision.NONE else raw.coerceAtMost(QUICK_MAX_MS)
                }
                when {
                    // +150 ms：让上游的冷却计时先走完，别在边界上再撞一次。
                    wait <= QUICK_MAX_MS -> Decision(Mode.QUICK, wait.coerceAtLeast(MIN_WAIT_MS) + 150L)
                    // +300 ms：倒计时本身有整秒取整，终点要落在冷却之后。
                    wait <= COUNTDOWN_MAX_MS -> Decision(Mode.COUNTDOWN, wait + 300L)
                    else -> Decision.NONE
                }
            }
            HopPlanner.Reason.ALL_EXHAUSTED -> Decision(Mode.COUNTDOWN, QUOTA_RETRY_MS)
            else -> Decision.NONE
        }
    }

    /** 倒计时文案。中文里「X 秒后自动切换」比「稍后重试」有用：它给了明确期限。 */
    fun countdownText(reason: HopPlanner.Reason, seconds: Int): String {
        val s = seconds.coerceAtLeast(1)
        return when (reason) {
            HopPlanner.Reason.ALL_EXHAUSTED -> "请求额度已用尽，${s} 秒后自动重试"
            else -> "上游都在冷却，${s} 秒后自动切换"
        }
    }
}