// SPDX-License-Identifier: GPL-3.0-only
package com.nexttv.core.tv

/**
 * Limits automatic channel hops so a source/CDN outage cannot walk through the
 * whole lineup. A hard failure may move through the visible list, but never more
 * than [MAX_CHANNEL_HOPS] channels. A soft failure may move only one, then the UI
 * waits for the user or for the network to recover.
 *
 * Small subscriptions are exhausted completely; a 70-channel lineup stays
 * bounded. This avoids the old "two hops, then report no channels" behavior
 * when a healthy channel sits just behind two dead neighbors.
 */
internal object AutoRecoveryPolicy {
    const val MAX_CHANNEL_HOPS = 8
    const val MAX_SOFT_CHANNEL_HOPS = 1

    /**
     * How long after a manual zap the viewer still counts as browsing.
     *
     * While browsing, a channel that fails immediately must not walk the lineup:
     * the viewer is pressing next/prev and expects each press to move exactly one
     * channel. Two seconds covers the gap between two presses on a remote.
     */
    const val MANUAL_ZAP_SETTLE_MILLIS = 2_000L

    /** True when the viewer has stopped zapping and an automatic hop is fair. */
    fun settledAfterManualZap(now: Long, lastManualZapAt: Long): Boolean =
        lastManualZapAt <= 0L || now - lastManualZapAt >= MANUAL_ZAP_SETTLE_MILLIS

    /**
     * How long to postpone a hop that arrived inside the zap window, or null when
     * the window is already over.
     *
     * The zap window is meant to stop a *second* hop from riding along with a key
     * press, not to cancel hopping altogether. A channel that answers 404 fails
     * ~50 ms after the key press, i.e. always inside the window: treating that
     * one verdict as final leaves the viewer parked on “该频道所有线路均暂不可用”
     * with auto-hop enabled and healthy channels one press away. The decision is
     * therefore taken again once the window has passed — and a further key press
     * bumps the tune serial, which voids it.
     */
    fun deferMillis(now: Long, lastManualZapAt: Long): Long? {
        if (lastManualZapAt <= 0L) return null
        val elapsed = now - lastManualZapAt
        if (elapsed >= MANUAL_ZAP_SETTLE_MILLIS) return null
        return MANUAL_ZAP_SETTLE_MILLIS - elapsed + 150L
    }

    /**
     * True when this failure belongs to a viewer who is still pressing next/prev,
     * so the lineup must not walk on its own.
     *
     * [intentional] covers both an explicit pick and an automatic hop already in
     * progress: the channel an auto-hop lands on was never chosen by the viewer,
     * but it must not be protected by the two-second zap window either — otherwise
     * the whole hop chain is capped at one hop and a second dead channel in a row
     * stops on "源站繁忙" while healthy channels sit right behind it.
     */
    fun browsingNow(intentional: Boolean, now: Long, lastManualZapAt: Long): Boolean =
        !intentional && !settledAfterManualZap(now, lastManualZapAt)

    /** Never hop past the visible list; at least one candidate remains possible. */
    fun channelHopLimit(visibleCount: Int): Int =
        minOf(MAX_CHANNEL_HOPS, (visibleCount - 1).coerceAtLeast(1))

    fun canHop(channelHops: Int, softHops: Int, definitive: Boolean, visibleCount: Int): Boolean =
        if (definitive) channelHops.coerceAtLeast(0) < channelHopLimit(visibleCount)
        else softHops.coerceAtLeast(0) < MAX_SOFT_CHANNEL_HOPS

    /** True only when the safety cap stopped a list that still has untried channels. */
    fun searchPaused(channelHops: Int, visibleCount: Int): Boolean =
        channelHops >= channelHopLimit(visibleCount) &&
            (visibleCount - 1).coerceAtLeast(0) > channelHopLimit(visibleCount)
}
