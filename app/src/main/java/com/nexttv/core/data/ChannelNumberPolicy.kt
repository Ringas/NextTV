// SPDX-License-Identifier: GPL-3.0-only
package com.nexttv.core.data

import kotlin.math.abs

/**
 * Resolves a typed channel number against the visible lineup.
 *
 * Numbers are permanent and gaps are allowed by design (a hidden or disabled
 * channel leaves its number unused), so a typed number may no longer exist.
 * Refusing the press would look broken at that exact moment; landing on the
 * nearest channel keeps the shortcut usable. Ties go to the lower number, which
 * makes the jump predictable: typing "22" when 15 and 29 exist lands on 15.
 */
internal object ChannelNumberPolicy {
    fun resolve(number: Int, channels: List<Channel>): Channel? {
        if (number <= 0 || channels.isEmpty()) return null
        channels.firstOrNull { it.number == number }?.let { return it }
        return channels.asSequence()
            .filter { it.number > 0 }
            .minWithOrNull(compareBy<Channel>({ abs(it.number - number) }, { it.number }))
    }
}
