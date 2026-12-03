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

    /** Whether this press starts a new merged run instead of continuing one. */
    internal fun startsNewBurst(hasAnchor: Boolean, rendered: Boolean, sinceLastPressMs: Long): Boolean =
        !hasAnchor || (rendered && sinceLastPressMs >= BURST_HOLD_MILLIS)
}
