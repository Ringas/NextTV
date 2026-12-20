package com.nexttv.core.tv

import android.os.Build
import androidx.media3.common.C
import androidx.media3.common.ColorInfo
import androidx.media3.common.Format
import androidx.media3.common.MediaLibraryInfo
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.common.Player
import androidx.compose.ui.graphics.Color
import com.nexttv.core.ui.Ui
import com.nexttv.format.audioChannelLabel
import com.nexttv.format.audioCodecLabel
import com.nexttv.format.levelValue
import com.nexttv.format.mbpsValue
import com.nexttv.format.percentValue
import com.nexttv.format.resolutionLabel
import com.nexttv.format.videoCodecLabel
import java.util.Locale

internal enum class GlyphKind { Screen, Wave, Chip }

internal data class MetricCard(
    val label: String,
    val value: String,
    val context: String,
    val tone: Color,
    val glyph: GlyphKind,
)

/** 一格「标签 + 值」，设计稿里同一行左右各一格。 */
internal data class Fact(
    val label: String,
    val value: String,
    val tone: Color = Color.Unspecified,
)

internal data class FactRow(val left: Fact, val right: Fact? = null)

internal data class Block(val title: String, val rows: List<FactRow>)

internal data class Startup(
    val totalMs: Long,
    val prepareMs: Long,
    val pullMs: Long,
    val frameMs: Long,
    val decodeMs: Long,
    val decoderInitMs: Long,
    val failed: Boolean,
    val note: String,
)

internal data class DetailSnapshot(
    val subtitle: String,
    val resolution: MetricCard,
    val bitrate: MetricCard,
    val decode: MetricCard,
    /** 默认层正文：在播是视频 / 音频 / 播放三块，失败是失败原因一块。 */
    val blocks: List<Block>,
    val startup: Startup,
    val stability: Block,
    val route: Block,
    val environment: Block,
    val barText: String,
    val copyText: String,
)

/** 码率卡的「值 + 单位说明」。
 *
 *  四档顺序是有意的：UHD 被拦下来时画面本来就没出来，说什么都算误导；有清单码率就报码率
 *  （有峰值再补一句）；清单里没有 BANDWIDTH 的源（部分 relay 变体）Media3 给 -1，但接收
 *  速率实测得到，就报实测并写明「实测」；实在什么都没有才写「源未标注」；连画面都没出来
 *  才允许写「未出画」。
 */
internal fun bitrateCardText(
    bitrate: Int,
    peak: Int?,
    measuredBps: Long?,
    rendered: Boolean,
    uhdBlocked: Boolean,
): Pair<String, String> = when {
    uhdBlocked -> "—" to "未出画"
    bitrate > 0 && peak != null -> mbpsValue(bitrate) to "Mbps · 峰值 ${mbpsValue(peak)}"
    bitrate > 0 -> mbpsValue(bitrate) to "Mbps · 当前轨道"
    rendered && measuredBps != null -> mbpsValue(measuredBps) to "Mbps · 实测"
    rendered -> "—" to "源未标注"
    else -> "—" to "未出画"
}

internal fun PlaybackSession.detailSnapshot(displayLabel: String): DetailSnapshot {
    val liveFailure = lastFailure
    // 解码失败会把 player.videoFormat 清掉，退回到渲染器最后报上来的格式，
    // 否则面板会丢掉「失败在哪个编码上」这条信息。
    val video = player.videoFormat ?: liveFailure?.format
    val audio = player.audioFormat
    val route = current.playbackRoutes.getOrNull(routeIndex)
    val programme = replay ?: app.epg.nowNext(current).first
    val failure = currentFailureRecord()
    val stats = playbackStats
    val decodedSoftware = softwareVideoDecoder
    val softwareAttempts = softwareAttemptCount
    val bitrate = video?.bitrate?.takeIf { it > 0 } ?: 0
    val peak = peakVideoBitrateBps.takeIf { it > 0 }
    // 大字「首帧耗时」和下面三段必须同一个锚点（都从 tuneStarted 算），否则会出现
    // 「1.9 秒」配「586 + 774 + 1271 ms」这种自相矛盾的读数：三段之和比总耗时还大。
    // 分段不可用时（还没测出首帧）才退回 firstFrameMillis。
    val totalMs = startupTotalMillis.takeIf { it > 0L } ?: firstFrameMillis
    // 一条没有理由的破折号会被读成“还在采样”，所以失败的映射只留在一个地方。
    val display = failureDisplay(
        failure = liveFailure,
        totalMs = totalMs,
        packetMs = startupPacketMillis,
        prepareMs = startupPrepareMillis,
        readyAt = readyAtMillis,
        firstFrameAt = firstFrameAtMillis,
        decoderLabel = videoDecoderLabel,
    )
    // 屏幕正中已经压着「这台设备不支持超高清」时，面板不能还写着「在播 + 卡过 0 次」：
    // 观众看到的是黑屏加一句换台提示，面板得同步进失败态，否则两个地方各说一套。
    val uhdBlocked = uhdNote == UhdNotice.DEVICE_UNSUPPORTED
    val failed = display.failed || uhdBlocked
    val deadNote = display.deadNote
    val summary = liveFailure?.let { failureSummary(it.code, it.message) }
    val reasonText = summary?.let { s ->
        listOfNotNull(s.category, s.status, deadNote.ifBlank { "未出画" }).joinToString(" · ")
    } ?: if (uhdBlocked) "设备不支持超高清 · 未出画" else "未出画"

    val width = video?.width ?: 0
    val height = video?.height ?: 0
    val tier = if (height > 0) resolutionLabel(height) else "—"
    val transfer = transferName(video?.colorInfo)
    val sourceColor = sourceColorLabel(video?.colorInfo)
    val subtitle = listOfNotNull(
        current.group.takeIf { it.isNotBlank() } ?: Ui.displayName(current.name),
        tier.takeIf { it != "—" },
        transfer.takeIf { it.isNotBlank() },
        if (replay != null) "回放" else "直播",
    ).joinToString(" · ")

    val resolutionCard = MetricCard(
        "分辨率",
        if (uhdBlocked) "—" else tier,
        if (uhdBlocked) "未出画" else if (width > 0) "$width × $height" else "未出画",
        NextTvStyle.SpecWarmText,
        GlyphKind.Screen,
    )
    // 清单里没有 BANDWIDTH 的源（部分 relay 变体）Media3 给的 bitrate 就是 -1，
    // 但接收速率是实测到的，所以退到实测值，别把「源自报缺失」写成「未出画」。
    val measuredBps = (bytesPerSecond * 8L).takeIf { it > 0L }
    val bitrateText = bitrateCardText(bitrate, peak, measuredBps, rendered, uhdBlocked)
    val bitrateCard = MetricCard(
        "码率",
        bitrateText.first,
        bitrateText.second,
        NextTvStyle.AccentText,
        GlyphKind.Wave,
    )
    val decodeCard = MetricCard(
        "解码",
        if (decodedSoftware) "软解" else "硬解",
        if (softwareAttempts > 0) "回退 $softwareAttempts 次" else "无回退",
        NextTvStyle.SpecCoolText,
        GlyphKind.Chip,
    )

    val routeText = "第 ${visibleRouteIndex + 1}/$visibleRouteCount 条"
    val protocol = protocolLabel(route?.url, replay != null)
    val lastLoadMs = lastLoadMillis
    val audioChannels = audio?.channelCount ?: 0
    val audioChannel = listOfNotNull(
        audioChannelLabel(audioChannels),
        audio?.sampleRate?.takeIf { it > 0 }?.let { "$it Hz" },
    ).joinToString(" · ")
    val outputLabel = if (audioPcmForced || audioUsesSoftwareDecoder) "PCM 转码" else "源码直通"
    val rebufferCount = stats?.totalRebufferCount ?: 0
    val rebufferTimeMs = stats?.totalRebufferTimeMs ?: 0L
    val droppedFrames = stats?.totalDroppedFrames ?: 0
    val liveOffset = liveOffsetLabel(player, replay != null)
    val startupMs = if (totalMs > 0) secondsValue(totalMs) else if (failed) "失败" else "起播中"
    val failureAt = failure?.at ?: 0L

    val playingBlocks = listOf(
        Block(
            "视频",
            listOf(
                FactRow(
                    Fact("格式", notedText(videoFormatLabel(video), deadNote)),
                    Fact("源色彩", notedText(sourceColor, deadNote)),
                ),
                FactRow(Fact("画面比例", notedText(ratioLabel(width, height), deadNote))),
            ),
        ),
        Block(
            "音频",
            listOf(
                FactRow(
                    Fact("格式", audioCodecLabel(audio?.sampleMimeType) ?: audio?.sampleMimeType ?: "—"),
                    Fact("声道", audioChannel.ifBlank { "—" }),
                ),
                FactRow(Fact("输出方式", outputLabel)),
            ),
        ),
        Block(
            "播放",
            listOf(
                FactRow(
                    Fact("缓冲", "${secondsValue(player.totalBufferedDuration.coerceAtLeast(0))} / ${secondsValue(bufferTargetMillis)}"),
                    Fact("卡顿次数", stallLabel(rebufferCount, rebufferTimeMs)),
                ),
                FactRow(
                    Fact("落后直播", notedText(liveOffset, deadNote)),
                    Fact("当前线路", routeText),
                ),
                FactRow(Fact("起播耗时", startupMs)),
            ),
        ),
    )

    val failedBlocks = listOf(
        Block(
            "失败原因",
            listOf(FactRow(Fact("", reasonText, NextTvStyle.Error))),
        ),
    )

    val hitDetail = when {
        warmHitCount <= 0 -> ""
        warmReadyHitCount >= warmHitCount -> "命中 $warmHitCount · 就绪 $warmReadyHitCount"
        else -> "命中 $warmHitCount · 就绪 $warmReadyHitCount"
    }
    // 槽位为 0 有两种原因：用户关掉了预热，或 4K 还没稳定（warmSlots 里接的正是
    // uhdSettling）。两者要分开说，否则 4K 起播那 3 秒会被误读成「被关掉了」。
    val preloadLabel = when {
        warmSlotCount == 0 && uhdSettling -> "暂停（4K 稳定前）"
        warmSlotCount == 0 -> "已关闭"
        hitDetail.isBlank() -> "命中 0 · 就绪 0"
        else -> hitDetail
    }
    val stability = Block(
        "稳定性",
        listOf(
            FactRow(
                Fact("卡顿率", notedText(percentLabel(stallRatioPct), deadNote)),
                Fact("重缓冲", stallLabel(rebufferCount, rebufferTimeMs)),
            ),
            FactRow(
                Fact("最近重缓冲", agoLabel(lastRebufferAtMillis)),
                Fact("丢帧", "$droppedFrames 帧"),
            ),
            FactRow(
                Fact("解码回退", "$softwareAttempts 次"),
                Fact("音频重试", "$audioRetryCount 次"),
            ),
            FactRow(Fact("预加载", preloadLabel)),
        ),
    )
    val routeBlock = Block(
        "线路与协议",
        listOf(
            FactRow(Fact("当前线路", routeText), Fact("协议", protocol)),
            FactRow(
                Fact("最近加载", if (lastLoadMs > 0) "$lastLoadMs ms" else "—"),
                Fact(
                    "上次失败",
                    if (failure != null) {
                        val s = failureSummary(failure.code, failure.message)
                        listOfNotNull(s.category, s.status, if (failureAt > 0) clockLabel(failureAt) else null)
                            .joinToString(" · ")
                    } else "无记录",
                ),
            ),
            FactRow(
                Fact("视频解码器", videoDecoderLabel.ifBlank { "—" }),
                Fact("音频解码器", audioDecoderLabel.ifBlank { "—" }),
            ),
        ),
    )
    val environment = Block(
        "运行环境",
        listOf(
            FactRow(Fact("源色彩", sourceColor), Fact("渲染", playbackRenderHostLabel(aspect, uhd, decodedSoftware))),
            FactRow(Fact("UI 模式", displayLabel), Fact("屏幕HDR", displayHdrCapability)),
            FactRow(Fact("设备", Build.SUPPORTED_ABIS.firstOrNull() ?: "—"), Fact("播放器", "ExoPlayer ${MediaLibraryInfo.VERSION}")),
        ),
    )

    val startup = Startup(
        totalMs = totalMs,
        prepareMs = startupPrepareMillis,
        pullMs = startupPullMillis.takeIf { it > 0 } ?: startupPacketMillis,
        frameMs = startupFrameMillis,
        decodeMs = startupDecodeMillis,
        decoderInitMs = startupDecoderInitMillis,
        failed = failed,
        note = buildString {
            append("解码 ${millisValue(startupDecodeMillis)}")
            if (startupDecoderInitMillis > 0) append("（解码器初始化 ${millisValue(startupDecoderInitMillis)}）")
            if (failure != null) {
                append("  ·  失败原因 ")
                append(failureSummary(failure.code, failure.message).let { s -> listOfNotNull(s.category, s.status).joinToString(" · ") })
                if (failureAt > 0) append(" · ${clockLabel(failureAt)}")
            }
        },
    )

    val barText = if (failed) {
        // 失败态：说清「起播失败 + 走到第几条线 + 已经试过软解没有」。
        listOfNotNull(
            "起播失败",
            "线路 ${visibleRouteIndex + 1}/${visibleRouteCount}",
            if (softwareAttempts > 0) "已尝试软解" else null,
            if (softwareAttempts == 0 && decodedSoftware) "当前软解" else null,
        ).joinToString(" · ")
    } else {
        "起播 $startupMs · 线路 ${visibleRouteIndex + 1}/$visibleRouteCount · 地址已隐藏"
    }

    val copyText = buildString {
        appendLine("NextTV 播放诊断")
        appendLine("频道：$subtitle")
        appendLine("线路：$routeText · $protocol")
        appendLine("视频：格式 ${videoFormatLabel(video)}，源色彩 $sourceColor，比例 ${ratioLabel(width, height)}")
        appendLine("音频：${audioCodecLabel(audio?.sampleMimeType) ?: "—"}，${audioChannel.ifBlank { "—" }}，输出 $outputLabel")
        appendLine("起播：总计 $startupMs，准备 ${millisValue(startupPrepareMillis)}，拉流 ${millisValue(startup.pullMs)}，首帧 ${millisValue(startupFrameMillis)}")
        appendLine("细分：${startup.note}")
        appendLine("状态：缓冲 ${secondsValue(player.totalBufferedDuration.coerceAtLeast(0))} / 目标 ${secondsValue(bufferTargetMillis)}，重缓冲 $rebufferCount 次 · ${secondsValue(rebufferTimeMs)}，卡顿率 ${percentLabel(stallRatioPct)}，丢帧 $droppedFrames，落后直播 $liveOffset")
        appendLine("稳定性：解码回退 $softwareAttempts，音频重试 $audioRetryCount，预加载 $preloadLabel")
        appendLine("环境：${environment.rows.joinToString(" | ") { it.left.label + " " + it.left.value + (it.right?.let { r -> " / " + r.label + " " + r.value } ?: "") }}")
        append(diagnostics())
    }
    return DetailSnapshot(
        subtitle = subtitle,
        resolution = resolutionCard,
        bitrate = bitrateCard,
        decode = decodeCard,
        blocks = if (failed) failedBlocks else playingBlocks,
        startup = startup,
        stability = stability,
        route = routeBlock,
        environment = environment,
        barText = barText,
        copyText = copyText,
    )
}

/** 「H.264 High」这种一行就能读完的格式说法。 */
private fun videoFormatLabel(video: Format?): String {
    val name = when (videoCodecLabel(video?.sampleMimeType)) {
        "AVC" -> "H.264"
        "HEVC" -> "H.265"
        "AV1" -> "AV1"
        "VP9" -> "VP9"
        "MPEG-2" -> "MPEG-2"
        "MPEG-4" -> "MPEG-4"
        else -> null
    } ?: return "—"
    val profile = avcProfileLevel(video?.codecs)?.substringBefore(" @")
    return listOfNotNull(name, profile).joinToString(" ")
}

/** 色彩只说观众认识的那三层：HDR10 / HLG / SDR；源没带元数据时返回空串，不冒充 SDR。 */
private fun transferName(info: ColorInfo?): String = when (info?.colorTransfer) {
    C.COLOR_TRANSFER_ST2084 -> "HDR10"
    C.COLOR_TRANSFER_HLG -> "HLG"
    C.COLOR_TRANSFER_SDR -> "SDR"
    else -> ""
}

/** 「3 次 · 4.2 秒」；一次都没卡过的时候不挂一个空的时长尾巴。 */
private fun stallLabel(count: Int, timeMs: Long): String =
    if (count <= 0 || timeMs < 50) "$count 次" else "$count 次 · ${secondsValue(timeMs)}"

private fun percentLabel(pct: Double): String =
    if (pct < 0) "—" else percentValue(pct)

private fun agoLabel(at: Long): String {
    if (at <= 0L) return "—"
    val delta = (android.os.SystemClock.elapsedRealtime() - at).coerceAtLeast(0)
    return when {
        delta < 1000 -> "刚刚"
        delta < 60_000 -> "${delta / 1000} 秒前"
        else -> "${delta / 60_000} 分钟前"
    }
}

private fun clockLabel(at: Long): String =
    java.text.SimpleDateFormat("HH:mm", Locale.SIMPLIFIED_CHINESE).format(java.util.Date(at))

private fun protocolLabel(url: String?, replay: Boolean): String {
    val path = url?.substringBefore('?')?.lowercase(Locale.ROOT).orEmpty()
    val protocol = when {
        path.startsWith("http") && path.contains(".m3u8") -> "HLS · TS 切片"
        path.startsWith("http") && path.contains(".mpd") -> "DASH"
        path.startsWith("http") -> "HTTP"
        path.isNotBlank() -> "本地"
        else -> "—"
    }
    return if (protocol == "—") protocol else "$protocol · ${if (replay) "回放" else "直播"}"
}

private fun avcProfileLevel(codecs: String?): String? {
    if (codecs == null || !codecs.startsWith("avc1.")) return null
    val hex = codecs.removePrefix("avc1.").take(6)
    if (hex.length < 6) return null
    val profile = hex.substring(0, 2).toIntOrNull(16)
    val level = hex.substring(4, 6).toIntOrNull(16)?.div(10.0)
    val profileName = when (profile) {
        66 -> "Baseline"
        77 -> "Main"
        88 -> "Extended"
        100 -> "High"
        110 -> "High 10"
        122 -> "High 4:2:2"
        244 -> "High 4:4:4"
        else -> null
    } ?: return null
    return if (level != null) "$profileName @ L${levelValue(level)}" else profileName
}

private fun liveOffsetLabel(player: Player, replay: Boolean): String {
    if (replay) return "回放"
    val value = runCatching {
        player.javaClass.methods.firstOrNull { it.name == "getCurrentLiveOffset" && it.parameterCount == 0 }
            ?.invoke(player) as? Long
    }.getOrNull()
    return if (value != null && value >= 0) secondsValue(value) else "—"
}