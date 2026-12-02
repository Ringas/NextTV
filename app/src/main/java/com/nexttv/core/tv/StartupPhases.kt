package com.nexttv.core.tv

/**
 * Startup phase breakdown for the diagnostics dialog.
 *
 * The three phases never overlap and always add up to [totalMs], so the numbers
 * on screen can be checked against the total at a glance.
 *
 * On live HLS the player usually reports `STATE_READY` at the same moment the
 * first frame is rendered, or later than it. Treating `readyAt` as the divider
 * then produced a negative "frame" span that was clamped to zero, and a 4.5 s
 * first frame showed up as "—". [readyAt] is only used when it actually falls
 * between the first byte and the first frame; otherwise the whole span after
 * the first byte is reported as frame wait.
 */
internal data class StartupPhases(
    val totalMs: Long,
    val prepareMs: Long,
    val packetMs: Long,
    val frameMs: Long,
)

internal fun startupPhases(
    tuneStarted: Long,
    firstByteAt: Long,
    readyAt: Long,
    firstFrameAt: Long,
): StartupPhases {
    if (tuneStarted <= 0L || firstFrameAt <= tuneStarted) return StartupPhases(0L, 0L, 0L, 0L)
    val total = firstFrameAt - tuneStarted
    val prepare = if (firstByteAt > tuneStarted) (firstByteAt - tuneStarted).coerceAtMost(total) else 0L
    val packet = if (firstByteAt > 0L && readyAt > firstByteAt && readyAt < firstFrameAt) {
        (readyAt - firstByteAt).coerceAtMost(total - prepare)
    } else {
        0L
    }
    val frame = (total - prepare - packet).coerceAtLeast(0L)
    return StartupPhases(total, prepare, packet, frame)
}
