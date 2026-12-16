// SPDX-License-Identifier: GPL-3.0-only
package com.nexttv.core.tv

/**
 * 4K neighbours are warmed **shallow** by default: resolve the playlist and
 * connect, but do not fetch segments. Deep warm on a 40 Mbps 4K stream is what
 * starved the channel that was being watched (two rebuffers in 13 minutes on
 * the same set), so it is only allowed when the link has provable head room.
 *
 * Conditions, measured on the live stream:
 *  - at least [UHD_MARGIN]x the current video bitrate of spare throughput
 *    (4K→4K is the expensive case; 2.2x would still leave no room for audio
 *     and playlist refreshes),
 *  - at least [MIN_BUFFER_MS] already buffered, so a short dip cannot empty it,
 *  - and not inside the back-off window opened by a recent rebuffer.
 *
 * 1080P and below keep the previous deep warm: those streams cost a few Mbps
 * and the extra segments are what make a zap paint instantly.
 */
internal object PreloadDeepPolicy {
    const val UHD_MARGIN = 3.0
    const val SIMPLE_MARGIN = 2.2
    const val MIN_BUFFER_MS = 8_000L
    /** A rebuffer is evidence the link is already saturated; stay shallow for a while. */
    const val BACKOFF_MILLIS = 10 * 60 * 1000L

    fun allowsDeep(
        uhd: Boolean,
        throughputBps: Long,
        videoBitrateBps: Int,
        bufferedMs: Long,
        blockedUntil: Long,
        now: Long,
    ): Boolean {
        if (now < blockedUntil) return false
        if (!uhd) return true
        if (videoBitrateBps <= 0) return false
        if (bufferedMs < MIN_BUFFER_MS) return false
        val required = videoBitrateBps.toDouble() * UHD_MARGIN
        return throughputBps > 0 && throughputBps >= required
    }

    fun backoffUntil(now: Long): Long = now + BACKOFF_MILLIS
}
