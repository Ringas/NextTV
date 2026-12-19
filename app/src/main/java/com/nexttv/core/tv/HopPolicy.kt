// SPDX-License-Identifier: GPL-3.0-only
package com.nexttv.core.tv

/**
 * 「这个台的上游接触预算花完了」之后，还要不要试着跳到别的台。
 *
 * 这段判断原来内联在 `PlaybackSession.failed()` 里，六个条件用 `&&` 串成一行，
 * 任何一个为假都直接落到「源站繁忙」并停住，而且不打日志——于是「为什么这个台
 * 报错不跳台」只能靠猜。它同时是上一轮最关键的那个 bug 的位置：预算原本只封顶
 * 「同一个台的上游接触」，却顺手把跳台也拦了，导致多线路台（竞速一次记两格）
 * 比单线路台更难自救。
 *
 * 抽出来是为了两件事：
 *  1. 让「预算耗尽后放不放行跳台」有可测的边界，不再只是口头的推断；
 *  2. 拒绝时能给出原因，落成一条 `ZapHop skip reason=…`。
 *
 * 注意这里只管预算耗尽这一支。整台线路都失败之后的跳台另有一套判定（还要看
 * 是否还有可用线路、方向候选、母线），不共用本函数。
 */
internal object HopPolicy {

    /** 允许或拒绝，附带一个可打印的原因。 */
    data class Verdict(val allowed: Boolean, val reason: String)

    const val OK = "ok"
    const val DISABLED = "disabled"
    const val AUTO_HOP_OFF = "auto-hop-off"
    const val MANUAL_PICK = "manual-pick"
    const val QUIET_RECOVERY = "quiet-recovery"
    const val ZAPPING = "zapping"
    const val HOP_BUDGET = "hop-budget"
    const val NO_CANDIDATE = "no-candidate"

    /**
     * @param autoRecovery 总开关（RollbackFlags.AUTO_RECOVERY），关掉后一切自动恢复都不做
     * @param autoHop 「无法播放时自动换台」开关
     * @param intentionalPick 观众是从列表/侧栏明确点进来的：观众要看的是内容，
     *        这个台全坏就该跳到下一个能播的台，所以它跳过「刚换台」保护
     * @param manualPick 观众手动选了某条线路：不替观众撤销他的选择
     * @param quietRecovery 已在静默重连流程里，交给它走完
     * @param now / lastManualZapAt 用来判断观众是否还在连按方向键换台
     * @param hopsUsed / softHopsUsed 本窗口已用掉的硬/软跳台次数
     * @param definitive 是硬失败（判死）还是软失败
     * @param lineupSize 可见频道数，用于算跳台上限
     * @param candidateAvailable 是否真的存在一个没试过的候选台
     */
    fun afterBudgetExhausted(
        autoRecovery: Boolean,
        autoHop: Boolean,
        intentionalPick: Boolean,
        manualPick: Boolean,
        quietRecovery: Boolean,
        now: Long,
        lastManualZapAt: Long,
        hopsUsed: Int,
        softHopsUsed: Int,
        definitive: Boolean,
        lineupSize: Int,
        candidateAvailable: Boolean,
    ): Verdict = when {
        !autoRecovery -> Verdict(false, DISABLED)
        !autoHop -> Verdict(false, AUTO_HOP_OFF)
        manualPick -> Verdict(false, MANUAL_PICK)
        quietRecovery -> Verdict(false, QUIET_RECOVERY)
        // 连按方向键换台时，一次按键只该走一个台，不能顺带自己再跳。
        !intentionalPick && !AutoRecoveryPolicy.settledAfterManualZap(now, lastManualZapAt) ->
            Verdict(false, ZAPPING)
        !AutoRecoveryPolicy.canHop(hopsUsed, softHopsUsed, definitive, lineupSize) ->
            Verdict(false, HOP_BUDGET)
        !candidateAvailable -> Verdict(false, NO_CANDIDATE)
        else -> Verdict(true, OK)
    }
}