// 诊断面板读的是 media3 的 UnstableApi（ColorInfo/C 的若干常量），整个文件都需要 opt-in。
@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.nexttv.core.tv

import androidx.media3.common.C
import androidx.media3.common.ColorInfo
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

/**
 * 源色彩元数据的完整一行（日志取证用）：space/transfer/range/位深/HDR 静态元数据。
 * 用于区分「源没带 HLG/HDR10 标记」与「电视/HWC 没进 HDR 通路」。
 */
internal fun colorInfoLogLabel(info: ColorInfo?): String {
    if (info == null) return "none"
    val space = when (info.colorSpace) {
        C.COLOR_SPACE_BT709 -> "bt709"
        C.COLOR_SPACE_BT2020 -> "bt2020"
        C.COLOR_SPACE_BT601 -> "bt601"
        else -> "unknown"
    }
    val transfer = when (info.colorTransfer) {
        C.COLOR_TRANSFER_ST2084 -> "st2084"
        C.COLOR_TRANSFER_HLG -> "hlg"
        C.COLOR_TRANSFER_SDR -> "sdr"
        else -> "unknown"
    }
    val range = when (info.colorRange) {
        C.COLOR_RANGE_FULL -> "full"
        C.COLOR_RANGE_LIMITED -> "limited"
        else -> "unset"
    }
    val luma = info.lumaBitdepth.takeIf { it > 0 }?.toString() ?: "unset"
    val chroma = info.chromaBitdepth.takeIf { it > 0 }?.toString() ?: "unset"
    val hdrStatic = if (info.hdrStaticInfo != null) 1 else 0
    return "space=$space/transfer=$transfer/range=$range/luma=$luma/chroma=$chroma/hdrStatic=$hdrStatic"
}

/**
 * 播放详情里的「源色彩」短说：HDR10/HLG/SDR + BT.2020/BT.709 + 位深。
 * 源没有带色彩元数据时明确写「未标注」，不冒充 SDR。
 */
internal fun sourceColorLabel(info: ColorInfo?): String {
    val transfer = when (info?.colorTransfer) {
        C.COLOR_TRANSFER_ST2084 -> "HDR10"
        C.COLOR_TRANSFER_HLG -> "HLG"
        C.COLOR_TRANSFER_SDR -> "SDR"
        else -> ""
    }
    if (transfer.isBlank()) return "未标注"
    return buildList {
        add(transfer)
        when (info?.colorSpace) {
            C.COLOR_SPACE_BT2020 -> add("BT.2020")
            C.COLOR_SPACE_BT709 -> add("BT.709")
            C.COLOR_SPACE_BT601 -> add("BT.601")
        }
        info?.lumaBitdepth?.takeIf { it > 0 }?.let { add("${it}bit") }
    }.joinToString(" · ")
}

/** 物理显示输出模式的日志写法：3840x2160@60。 */
internal fun displayModeText(width: Int, height: Int, refreshRate: Float): String =
    "${width}x${height}@${refreshRate.toInt()}"

/** 秒值按中文写：设计稿里是「1.2 秒」，不是「1.2 s」。 */
internal fun secondsValue(ms: Long): String =
    if (ms <= 0L) "—" else String.format(Locale.ROOT, "%.1f 秒", ms / 1000.0)

/** 毫秒值：设计稿里是「180 ms」。 */
internal fun millisValue(ms: Long): String =
    if (ms <= 0L) "—" else "$ms ms"

/** 画面比例：3840×2160 → 16:9。整数比不常见时退回一位小数的近似值。 */
internal fun ratioLabel(width: Int, height: Int): String {
    if (width <= 0 || height <= 0) return "—"
    var a = width
    var b = height
    while (b != 0) {
        val t = a % b
        a = b
        b = t
    }
    val g = if (a == 0) 1 else a
    val w = width / g
    val h = height / g
    return if (w <= 32 && h <= 32) "$w:$h" else String.format(Locale.ROOT, "%.2f:1", width.toDouble() / height)
}

/**
 * 失败原因归类的短说法：设计稿要求「源站故障 · 503 · 未出画」这种一眼能读的三段。
 *
 * 归类只做“观众该看的那一层”，不重复英文原文——原文留在长按复制的诊断文本里。
 */
internal data class FailureSummary(val category: String, val status: String?)

internal fun failureSummary(code: String, message: String): FailureSummary {
    val status = Regex("(?i)http\\s*(\\d{3})").find(message)?.groupValues?.get(1)
        ?: Regex("\\b([45]\\d{2})\\b").find(code)?.groupValues?.get(1)
    val category = when {
        message.contains("解码") || code.startsWith("UNSUPPORTED_") || code.startsWith("UHD_") -> "设备不支持"
        message.contains("超时") -> "连接超时"
        message.contains("源站") -> "源站故障"
        message.contains("失效") -> "地址失效"
        message.contains("拒绝") || message.contains("登录") -> "线路受限"
        message.contains("不是直播清单") || message.contains("不是可播放") -> "源返回异常"
        message.contains("无法连接") -> "连不上源"
        code.startsWith("BLANK_FRAME") -> "未出画"
        else -> "播放失败"
    }
    return FailureSummary(category, status)
}
