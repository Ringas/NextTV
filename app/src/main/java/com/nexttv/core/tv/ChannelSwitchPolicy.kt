// SPDX-License-Identifier: GPL-3.0-only
package com.nexttv.core.tv

/**
 * Direction-aware channel walk over the full lineup.
 *
 * The lineup behaves as a ring: DOWN on the last channel lands on the first one
 * and UP on the first lands on the last. Real IPTV lineups are not monotonic
 * (numbers repeat, numbers go backwards after a source refresh, the current
 * entry may sit at the end of the numbering), so "no candidate ahead" used to
 * make the key look swallowed and the fallback bounced between the two list ends
 * (CCTV7 <-> Test). A ring keeps the promise "one press, one channel" without
 * that ping-pong.
 *
 * Direction is still respected: the wrap is only the remainder of the same walk,
 * so a press that keeps failing while going down keeps going down all the way
 * round instead of jumping backwards to a channel behind the viewer.
 *
 * Channels hidden by route health are skipped everywhere but still occupy their
 * slot in the ring, so the neighbour on the far side of a hidden channel is
 * reached in the order the viewer sees in the list.
 *
 * The walk covers the full lineup, not the active group: the group picker only
 * filters what the drawer shows, while UP/DOWN and numeric shortcuts both address
 * the global channel-number sequence. Wrapping inside a group would turn a
 * two-channel group into its own two-point ping-pong, and it would break the
 * preload direction, which warms the next channel by number.
 */
internal object ChannelSwitchPolicy {
    /** All still-visible ids ahead of [currentId], in [direction], in ring order. */
    fun directionalIds(
        fullIds: List<String>,
        visibleIds: List<String>,
        currentId: String,
        direction: Int,
    ): List<String> {
        if (fullIds.size < 2) return emptyList()
        val here = fullIds.indexOf(currentId)
        if (here < 0) return emptyList()
        val visible = visibleIds.toHashSet()
        val step = if (direction < 0) -1 else 1
        val size = fullIds.size
        val result = ArrayList<String>(visible.size)
        val seen = HashSet<String>(visible.size)
        // Every other slot of the ring, one step away from the current channel:
        // the forward segment first, then the wrap-around segment.
        for (distance in 1 until size) {
            val index = ((here + step * distance) % size + size) % size
            val id = fullIds[index]
            if (id != currentId && id in visible && seen.add(id)) result += id
        }
        return result
    }
}
