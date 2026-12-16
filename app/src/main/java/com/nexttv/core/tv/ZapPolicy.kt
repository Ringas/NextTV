// SPDX-License-Identifier: GPL-3.0-only
package com.nexttv.core.tv

import com.nexttv.core.data.Channel

/**
 * Where one zap press should land.
 *
 * The directional list (channels ahead of the current one) is the normal answer.
 * Real IPTV lineups are not monotonic though: channel numbers repeat, numbers go
 * backwards after a source refresh, and the current entry may sit at the end of
 * the numbering. A press that finds nothing there must still change the channel,
 * otherwise the key looks swallowed and the viewer presses again — the "needs two
 * presses" report. Falling back to the far end of the visible list keeps the
 * promise "one press, one channel", and a channel the preloader already proved
 * dead is only avoided while a live alternative exists.
 */
internal fun zapCandidate(
    directional: List<Channel>,
    all: List<Channel>,
    currentId: String,
    blocked: (Channel) -> Boolean,
): Channel? {
    directional.firstOrNull { !blocked(it) }?.let { return it }
    directional.firstOrNull()?.let { return it }
    all.firstOrNull { it.id != currentId && !blocked(it) }?.let { return it }
    // Last resort: a dead alternative still beats a press that does nothing, but
    // the current channel is never a valid answer - re-tuning it looks swallowed.
    return all.firstOrNull { it.id != currentId }
}
