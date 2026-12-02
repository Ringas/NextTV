// SPDX-License-Identifier: GPL-3.0-only
package com.nexttv.core.data

/**
 * Presentation rules for the home/browse channel list.
 *
 * Normal channels stay in their original groups. A channel whose routes are all
 * marked unavailable becomes a separate [GROUP_HIDDEN] group when the hide switch
 * is on, including a single-route channel whose only route is down. A channel
 * that still has at least one usable route stays in its normal group; individual
 * dead routes do not create a hidden channel.
 *
 * Numbers are a permanent per-channel property: [ChannelRepository] assigns one
 * number per stable channel id and stores it in prefs. Hiding a channel after a
 * route probe, or disabling a source, therefore leaves a gap in the numbering
 * space instead of renumbering every neighbour. The old compaction ran on every
 * health revision, which is what made the same station appear as #23, #97 and
 * #19 within one session, and it could change the number while a shortcut was
 * still being typed.
 *
 * A gap is not a problem for shortcuts: [ChannelNumberPolicy] resolves a missing
 * number to its nearest live neighbour.
 */
internal object ChannelPresentationPolicy {
    const val GROUP_HIDDEN = "隐藏"

    data class Presentation(
        val normal: List<Channel>,
        val hidden: List<Channel>,
    )

    fun build(
        channels: List<Channel>,
        hideUnavailable: Boolean,
        isAvailable: (Channel) -> Boolean,
    ): Presentation {
        val normal = if (hideUnavailable) channels.filter(isAvailable) else channels
        val hidden = if (hideUnavailable) {
            channels.filterNot(isAvailable).map { it.copy(group = GROUP_HIDDEN, number = 0) }
        } else {
            emptyList()
        }
        return Presentation(normal, hidden)
    }
}
