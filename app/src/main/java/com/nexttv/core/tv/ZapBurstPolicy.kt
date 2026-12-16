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
    const val BURST_HOLD_MILLIS = 600L

    /**
     * 松手兜底：部分遥控/焦点切换会吞掉 ACTION_UP，按住期间一直没有松手事件时，
     * 静默这么久就把当前滚到的台自己落下，绝不留在永远不播的滚动态。
     */
    const val HOLD_SAFETY_MILLIS = 1000L

    /**
     * A120：合并步数不再封 8 步。
     *
     * 原来「长按到底最多只跳 8 个」是写死的常量；现在真实上限跟着频道表走：
     * 一次连按最多走完一整轮（[ordered].size - 1 步），既不会绕回起点，也不会
     * 因为按住太久把整张表刷几遍。这里只留一个防溢出的绝对上限。
     */
    const val MAX_STEPS = 1000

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
        // 一次连按最多走完一整轮（-1 步），避免绕回起点或反复刷整张表。
        val limit = ordered.size.coerceAtLeast(1).minus(1).coerceAtLeast(1).coerceAtMost(MAX_STEPS)
        var at = from
        repeat(steps.coerceIn(1, limit)) {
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

    /** Whether this press starts a new merged run instead of continuing one. */
    internal fun startsNewBurst(hasAnchor: Boolean, rendered: Boolean, sinceLastPressMs: Long): Boolean =
        !hasAnchor || (rendered && sinceLastPressMs >= BURST_HOLD_MILLIS)
}
