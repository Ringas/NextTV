package com.nexttv.core.tv

import com.nexttv.core.data.Channel

/**
 * Fast repeated channel presses used to be executed one by one: every press
 * started its own tune, so a 4-press burst on a 4K cluster queued four 4-6 s
 * tunes and the picture trailed the keypresses by more than ten seconds (the
 * viewer reads that as "the key did nothing, then it hopped several channels").
 *
 * The burst is now an anchor plus a step counter: the first press pins the
 * anchor and tunes immediately (so a lone press still feels instant), and every
 * further press only moves the counter, which re-computes the destination and
 * retargets the in-flight tune. The viewer therefore always lands on the final
 * channel of the run, never on an intermediate hop.
 *
 * (The original 220 ms quiet-window timer was removed: adb and several remotes
 * deliver single presses 0.5-0.8 s apart, so the timer fired between two presses
 * and every press still landed a channel.)
 */
internal object ZapBurstPolicy {
    /**
     * A burst keeps its anchor until the viewer has been quiet this long. A whole
     * merged run must stay one sequence even if an intermediate hop happens to
     * paint while the presses continue: resetting the anchor there made DOWN/UP
     * alternation drift one channel away from where it started.
     */
    const val BURST_HOLD_MILLIS = 1_000L

    /**
     * A single press can only carry +/-1, but a merged delta is clamped here.
     *
     * The clamp used to be 8, which is shorter than one held-down key run: a
     * viewer holding DOWN stopped advancing after eight channels while the
     * counter kept saying "keep going", which reads as "长按换台被砍掉了".
     * It only exists to bound a runaway counter, so keep it well above any
     * realistic line-up length.
     */
    const val MAX_STEPS = 500

    /**
     * Quiet time after the last press before the run is tuned.
     *
     * Nothing is tuned while the key is still repeating: a held key produces a
     * press every 50-120 ms and no decoder can follow that. The OSD counter
     * tracks every press, the picture lands here, on the channel the viewer
     * stopped at. Kept just above the repeat interval of the slowest remotes so
     * a held key never gets cut in half.
     */
    const val SETTLE_MILLIS = 320L

    /**
     * Fallback landing for a run that never delivered its key-up.
     *
     * The landing is normally triggered by ACTION_UP, because a held remote key
     * reports ACTION_DOWN+repeatCount for as long as it is physically held —
     * remotes repeat anywhere from 100 ms to 800 ms, and a fixed short settle
     * fired inside that repeat gap, tuning a channel the viewer merely passed
     * through. Only if the up event never arrives (a swallowed key, a very
     * short IR blip) does this long fallback land the run.
     */
    const val BURST_FALLBACK_MILLIS = 1_400L

    /**
     * Hard floor between two tunes that open a session on the gateway.
     *
     * Re-measured against the gateway itself (Mac 直连 1905 端口，绕开电视与代理):
     * 任意 ~9 s 窗口内只放行 5 个「不同频道」，第 6 个返回 147 B 的限流文案；
     * 1.8 s 间隔第 11 台被拒、1.9/2.0/2.2 s 各 30 台全过。慢按 1.8 s/台 = 5.5 个/10 s，
     * 正好压在线上，所以地板从 2.0 s 抬到 2.2 s，给网关留出真正的余量。
     * 连按仍然只落一台（合并 + 地板推迟最新目标），孤立的单键因为地板早已流逝而即时落台。
     */
    const val MIN_TUNE_GAP_MILLIS = 2_200L



    /**
     * Walks [steps] presses from [from] with the same rules a single press uses
     * ([zapCandidate]), so blocked channels, wrap-around and the "removed
     * channel" fallback behave identically.
     */
    internal fun target(
        from: Channel,
        direction: Int,
        steps: Int,
        all: List<Channel>,
        ordered: List<Channel>,
        blocked: (Channel) -> Boolean,
    ): Channel {
        if (ordered.isEmpty()) return from
        var at = from
        repeat(steps.coerceIn(1, MAX_STEPS)) {
            val directional = directionalFrom(at, direction, all, ordered)
            val next = zapCandidate(directional, ordered, at.id, blocked) ?: return at
            if (next.id == at.id) return at
            at = next
        }
        return at
    }

    private fun directionalFrom(
        at: Channel,
        direction: Int,
        all: List<Channel>,
        ordered: List<Channel>,
    ): List<Channel> {
        if (all.any { it.id == at.id }) {
            val ids = ChannelSwitchPolicy.directionalIds(all.map { it.id }, ordered.map { it.id }, at.id, direction)
            return ids.mapNotNull { id -> ordered.firstOrNull { it.id == id } }
        }
        // A channel removed by a source refresh: keep walking by channel number.
        return if (direction > 0) {
            ordered.filter { it.id != at.id && it.number > at.number }
        } else {
            ordered.filter { it.id != at.id && it.number < at.number }.asReversed()
        }
    }

    /**
     * Whether this press starts a new merged run instead of continuing one.
     *
     * 判据只看「上一次按键过去多久」，不再要求上一跳已经出画。
     * 原来带 `rendered` 条件：一跳还没出画时（4K 常见 1.5–3 s），即使观众已经停手
     * 3–5 s，下一次按键仍被并进上一段，步数继续累加 —— 真机实测一次「按一下」
     * 落在 +5 台（CCTV12#13 → CCTV17#18），正是用户说的「按一次跳好几个台」。
     * 锚点用的是 `current`，而 `current` 在 attempt() 一开始就指向在飞目标，
     * 所以「停手超过 [BURST_HOLD_MILLIS] 后从在飞目标再走一格」本身就是对的。
     */
    @Suppress("UNUSED_PARAMETER")
    internal fun startsNewBurst(hasAnchor: Boolean, rendered: Boolean, sinceLastPressMs: Long): Boolean =
        !hasAnchor || sinceLastPressMs >= BURST_HOLD_MILLIS
}
