package com.nexttv.core.tv

/**
 * Share of the playback window spent rebuffering.
 *
 * Absolute stall seconds are unreadable on their own: 13 s of rebuffering is a
 * dead stream after 20 s of playback and a blip after 20 minutes. The window is
 * measured from the first rendered frame, so stalled time is already included
 * and must not be added again.
 *
 * Returns -1 when no frame has been rendered yet.
 */
internal fun stallRatioPct(stalledMs: Long, sinceFirstFrameMs: Long): Double {
    if (sinceFirstFrameMs <= 0L) return -1.0
    if (stalledMs <= 0L) return 0.0
    return (stalledMs.toDouble() / sinceFirstFrameMs * 100.0).coerceIn(0.0, 100.0)
}
