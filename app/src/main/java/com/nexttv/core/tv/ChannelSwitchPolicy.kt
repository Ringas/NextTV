// SPDX-License-Identifier: GPL-3.0-only
package com.nexttv.core.tv

/**
 * Direction-aware channel fallback.
 *
 * The remote's UP/DOWN direction is a user promise: a failure after zapping down
 * must keep searching downward, and a failure after zapping up must keep searching
 * upward. We deliberately do not wrap at the end of the list and never fall back
 * to a channel behind the user.
 *
 * The current channel may have just moved into the hidden group and therefore no
 * longer exists in the visible list. Its position is resolved against the full
 * lineup instead of anchoring at the previous visible index: that old anchor
 * wrapped to the tail when the hidden channel sat before the first visible one,
 * leaving no forward candidate at all.
 */
internal object ChannelSwitchPolicy {
    /** All still-visible ids after [currentId], in [direction], without wrapping. */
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
        val result = ArrayList<String>(visibleIds.size)
        var index = here + step
        while (index in fullIds.indices) {
            val id = fullIds[index]
            if (id != currentId && id in visible) result += id
            index += step
        }
        return result
    }
}
