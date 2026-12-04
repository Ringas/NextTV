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
 * Numbers are positional: [ChannelRepository] numbers the final list 001..N on
 * every configuration change (add/remove/disable a source, reorder, refresh), so
 * a freshly added subscription starts at 001 and the numbering never drifts
 * upward because of sources that were deleted long ago.
 *
 * The numbering must still never run on a health revision: that is what once made
 * the same station appear as #23, #97 and #19 within one session, and it could
 * change the number while a shortcut was still being typed. This object only
 * filters what is displayed; it hands the hidden group number 0 so a hidden
 * channel cannot be reached by a numeric shortcut, and the live list keeps the
 * numbers assigned by the repository.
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
        val normalRaw = if (hideUnavailable) channels.filter(isAvailable) else channels
        // 编号跟随「看得见的列表」：隐藏台拿 0，正常台连续编 1..N，不留空洞。
        // 否则用户看到的是 001 / 003 / 004（002 被隐藏占位），数字键也会跳号。
        val normal = if (!hideUnavailable) normalRaw else normalRaw.mapIndexed { index, c -> c.copy(number = index + 1) }
        val hidden = if (hideUnavailable) {
            channels.filterNot(isAvailable).map { it.copy(group = GROUP_HIDDEN, number = 0) }
        } else {
            emptyList()
        }
        return Presentation(normal, hidden)
    }
}
