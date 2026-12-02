package com.nexttv.core.tv

import java.util.Locale

/**
 * Dash rendering for the playback diagnostics panel.
 *
 * Rule the panel promises: a dash is never bare. Either the value is measured and
 * printed, or the dash carries the reason it is missing. Playback that already
 * died must not look like playback still loading, so [startupTotalLabel] says
 * "失败" instead of "起播中" once a failure has been recorded for this attempt.
 */
internal fun secondsLabel(ms: Long): String =
    if (ms <= 0L) "—" else String.format(Locale.ROOT, "%.1f s", ms / 1000.0)

/** "—" when a phase never happened, with the cause attached when there is one. */
internal fun notedLabel(ms: Long, note: String): String = when {
    ms > 0L -> secondsLabel(ms)
    note.isBlank() -> "—"
    else -> "—（$note）"
}

/** Same idea for values that are already formatted strings. */
internal fun notedText(value: String, note: String): String =
    if (note.isNotBlank() && value == "—") "—（$note）" else value

/** Total startup time, or the honest state of an attempt that never got there. */
internal fun startupTotalLabel(totalMs: Long, failed: Boolean): String = when {
    totalMs > 0L -> secondsLabel(totalMs)
    failed -> "失败"
    else -> "起播中"
}

/**
 * How one playback attempt should be described once a player error is recorded.
 *
 * Kept separate from the composable so the wording can be asserted in tests:
 * a dead attempt must never read as "still loading", and every dash it leaves
 * behind must say which failure took the value away.
 */
internal data class FailureDisplay(
    val failed: Boolean,
    val deadNote: String,
    val bytesNote: String,
    val frameNote: String,
    val packetNote: String,
    val rowLabel: String?,
    val rowValue: String?,
)

internal fun failureDisplay(
    failure: PlaybackSession.FailureInfo?,
    totalMs: Long,
    packetMs: Long,
    prepareMs: Long,
    readyAt: Long,
    firstFrameAt: Long,
    decoderLabel: String,
): FailureDisplay {
    val failed = failure != null && totalMs <= 0L
    val deadNote = when {
        !failed -> ""
        failure!!.code.contains("DECOD") -> "解码失败"
        else -> "未出画"
    }
    val packetNote = when {
        packetMs > 0L -> ""
        failed && readyAt <= 0L -> "$deadNote·未见 READY"
        readyAt <= 0L -> "未见 READY"
        firstFrameAt > 0L && readyAt >= firstFrameAt -> "READY 晚于出画"
        else -> ""
    }
    return FailureDisplay(
        failed = failed,
        deadNote = deadNote,
        // Only claim "no data arrived" when the first byte really is missing.
        bytesNote = if (failed && prepareMs <= 0L) "未读到数据" else "",
        frameNote = deadNote,
        packetNote = packetNote,
        rowLabel = failure?.let { if (totalMs > 0L) "中断原因" else "失败原因" },
        rowValue = failure?.let { info ->
            listOfNotNull(info.code, info.message, decoderLabel.takeIf { it.isNotBlank() })
                .joinToString(" · ")
        },
    )
}
