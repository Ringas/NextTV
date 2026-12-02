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

/**
 * Splits the byte-to-frame window into transfer and decode.
 *
 * [sampleAt] is the first video sample handed to the renderer: everything before
 * it is still pulling, everything after it is decoder init plus first frame. When
 * [sampleAt] is missing the whole window is charged to transfer, which is the
 * conservative reading — it never invents decode time we did not observe.
 */
internal fun startupTransferSplit(
    firstByteAt: Long,
    sampleAt: Long,
    firstFrameAt: Long,
): Pair<Long, Long> {
    if (firstByteAt <= 0L || firstFrameAt <= firstByteAt) return 0L to 0L
    val window = firstFrameAt - firstByteAt
    if (sampleAt <= firstByteAt) return window to 0L
    if (sampleAt >= firstFrameAt) return (window).toLong() to 0L
    val pull = sampleAt - firstByteAt
    return pull to (window - pull)
}
