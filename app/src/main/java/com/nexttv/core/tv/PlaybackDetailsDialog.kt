// SPDX-License-Identifier: GPL-3.0-only
@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.nexttv.core.tv

import android.content.ClipData
import android.content.ClipboardManager
import android.os.Build
import android.view.KeyEvent
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.media3.common.C
import androidx.media3.common.ColorInfo
import androidx.media3.common.MediaLibraryInfo
import androidx.media3.common.Player
import com.nexttv.audioChannelLabel
import com.nexttv.audioCodecLabel
import com.nexttv.core.ui.Ui
import com.nexttv.resolutionLabel
import com.nexttv.transferRateLabel
import com.nexttv.videoCodecLabel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.Locale

private enum class GlyphKind { Screen, Wave, Chip }

private data class Metric(
    val label: String,
    val value: String,
    val context: String,
    val tone: Color,
    val glyph: GlyphKind,
)

private data class Startup(
    val totalMs: Long,
    val prepareMs: Long,
    val packetMs: Long,
    val frameMs: Long,
    val packetNote: String = "",
    val pullMs: Long = 0L,
    val decodeMs: Long = 0L,
    val decoderInitMs: Long = 0L,
    /** Set when the attempt already died; dashes then mean failed, not sampling. */
    val failed: Boolean = false,
    val bytesNote: String = "",
    val frameNote: String = "",
    val failureRow: Pair<String, String>? = null,
)

private data class DetailSnapshot(
    val subtitle: String,
    val resolution: Metric,
    val bitrate: Metric,
    val decode: Metric,
    val videoRows: List<Pair<String, String>>,
    val transferRows: List<Pair<String, String>>,
    val audioRows: List<Pair<String, String>>,
    val statusRows: List<Pair<String, String>>,
    val startup: Startup,
    val stabilityRows: List<Pair<String, String>>,
    val routeRows: List<Pair<String, String>>,
    val environmentRows: List<Pair<String, String>>,
    val diagnosticSummary: String,
    val copyText: String,
)

@Composable
internal fun PlaybackDetailsDialog(engine: PlaybackSession, onDismiss: () -> Unit) {
    val hostView = LocalView.current
    val displayLabel = hostView.display?.mode?.let {
        "${it.physicalWidth} × ${it.physicalHeight} @ ${it.refreshRate.toInt()} Hz"
    } ?: "—"
    var snapshot by remember(engine, displayLabel) { mutableStateOf(engine.detailSnapshot(displayLabel)) }
    LaunchedEffect(engine, displayLabel) {
        while (true) {
            snapshot = engine.detailSnapshot(displayLabel)
            delay(1000)
        }
    }
    val screen = LocalConfiguration.current
    val dialogWidth = 660.dp
    val panelWidth = (screen.screenWidthDp - 48).coerceIn(240, dialogWidth.value.toInt())
    val panelHeight = (screen.screenHeightDp - 48).coerceIn(160, 480)
    val scale = minOf(panelWidth / 620f, panelHeight / 430f).coerceIn(.78f, 1.08f)
    val singleColumn = panelWidth < 560
    val detailScroll = rememberScrollState()
    val detailFocus = remember { FocusRequester() }
    val step = with(LocalDensity.current) { (44.dp * scale).toPx() }
    var diagnosticsOpen by remember(engine) { mutableStateOf(false) }

    fun navigate(keyCode: Int): Boolean {
        if (!TvInput.vertical(keyCode)) return false
        detailScroll.dispatchRawDelta(if (keyCode == KeyEvent.KEYCODE_DPAD_DOWN) step else -step)
        return true
    }

    TvDialog(
        "播放详情",
        onDismiss,
        width = dialogWidth,
        onKeyboardNavigate = ::navigate,
        titleScale = scale,
        bottomPadding = 5.dp,
    ) {
        val inWindow = LocalInWindowModal.current
        val context = LocalContext.current
        fun copyDiagnostics() {
            val clipboard = context.getSystemService(ClipboardManager::class.java)
            clipboard?.setPrimaryClip(ClipData.newPlainText("NextTV 播放诊断", snapshot.copyText))
            Toast.makeText(context, "播放诊断已复制", Toast.LENGTH_SHORT).show()
        }

        LaunchedEffect(hostView, inWindow) {
            awaitModalFocusWindow(hostView, inWindow)
            detailFocus.requestFocus()
        }
        BackHandler(enabled = diagnosticsOpen) { diagnosticsOpen = false }

        var longPressDone by remember { mutableStateOf(false) }
        var longPressJob by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }
        val scope = rememberCoroutineScope()
        fun handleDetailKey(event: androidx.compose.ui.input.key.KeyEvent): Boolean {
            val native = event.nativeKeyEvent
            if (native.action == KeyEvent.ACTION_DOWN && TvInput.confirm(native.keyCode, includeSpace = false)) {
                if (native.repeatCount == 0) {
                    longPressDone = false
                    longPressJob?.cancel()
                    if (diagnosticsOpen) {
                        longPressJob = scope.launch {
                            delay(650)
                            copyDiagnostics()
                            longPressDone = true
                        }
                    }
                }
                return true
            }
            if (native.action == KeyEvent.ACTION_UP && TvInput.confirm(native.keyCode, includeSpace = false)) {
                longPressJob?.cancel()
                longPressJob = null
                if (!longPressDone) diagnosticsOpen = !diagnosticsOpen
                longPressDone = false
                return true
            }
            return native.action == KeyEvent.ACTION_DOWN && navigate(native.keyCode)
        }

        Column(Modifier.weight(1f).fillMaxWidth()) {
            AppText(
                snapshot.subtitle,
                Modifier.fillMaxWidth(),
                color = NextTvStyle.Muted,
                fontSize = 10.5.sp * scale,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(4.dp * scale))
            Row(Modifier.fillMaxWidth().height(IntrinsicSize.Max), horizontalArrangement = Arrangement.spacedBy(8.dp * scale)) {
                SummaryCard(snapshot.resolution, Modifier.weight(1f).fillMaxHeight(), scale)
                SummaryCard(snapshot.bitrate, Modifier.weight(1f).fillMaxHeight(), scale)
                SummaryCard(snapshot.decode, Modifier.weight(1f).fillMaxHeight(), scale)
            }
            Spacer(Modifier.height(4.dp * scale))
            Box(
                Modifier.weight(1f).fillMaxWidth()
                    .focusRequester(detailFocus)
                    .onPreviewKeyEvent(::handleDetailKey)
                    .focusable(),
            ) {
                Column(Modifier.fillMaxWidth().appVerticalScroll(detailScroll)) {
                    if (diagnosticsOpen) {
                        DiagnosticsBody(snapshot, scale, singleColumn)
                    } else {
                        NormalBody(snapshot, scale, singleColumn)
                    }
                }
            }
            DiagnosticsBar(
                open = diagnosticsOpen,
                summary = snapshot.diagnosticSummary,
                scale = scale,
                onToggle = { diagnosticsOpen = !diagnosticsOpen },
                onCopy = { copyDiagnostics() },
            )
            Spacer(Modifier.height(5.dp))
            AppText(
                if (diagnosticsOpen) "按 OK 收起诊断 · 长按 OK 复制诊断 · 上下移动查看详情 · 按返回关闭"
                else "按 OK 展开诊断 · 上下移动查看详情 · 按返回关闭",
                Modifier.fillMaxWidth(),
                color = NextTvStyle.Muted,
                fontSize = 8.5.sp * scale,
                textAlign = TextAlign.Center,
                maxLines = 1,
            )
        }
    }
}

@Composable
private fun SummaryCard(metric: Metric, modifier: Modifier, scale: Float) {
    val shape = RoundedCornerShape(9.dp)
    Row(
        modifier.heightIn(min = 78.dp)
            .clip(shape)
            .background(NextTvStyle.SpecNeutralFill)
            .border(1.dp, NextTvStyle.SpecNeutralStroke, shape),
    ) {
        Box(Modifier.width(2.dp).fillMaxHeight().background(metric.tone.copy(alpha = .62f)))
        Column(Modifier.weight(1f).padding(start = 9.dp, end = 9.dp, top = 7.dp, bottom = 7.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                AppText(
                    metric.label,
                    Modifier.weight(1f),
                    color = NextTvStyle.Muted,
                    fontSize = 9.5.sp * scale,
                    maxLines = 1,
                )
                MetricGlyph(metric.glyph, metric.tone)
            }
            Spacer(Modifier.weight(1f))
            AppText(
                metric.value,
                color = metric.tone,
                fontSize = 21.sp * scale,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            AppText(
                metric.context,
                color = NextTvStyle.Muted,
                fontSize = 9.5.sp * scale,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun MetricGlyph(glyph: GlyphKind, tone: Color) {
    Canvas(Modifier.size(15.dp)) {
        val w = size.width
        val h = size.height
        when (glyph) {
            GlyphKind.Screen -> {
                drawRoundRect(
                    color = tone,
                    topLeft = Offset(1f, 1.5f),
                    size = Size(w - 2f, h * .62f),
                    cornerRadius = CornerRadius(2.5f),
                )
                drawLine(tone, Offset(w * .43f, h * .65f), Offset(w * .57f, h * .65f), strokeWidth = 1.4f)
                drawLine(tone, Offset(w * .32f, h * .9f), Offset(w * .68f, h * .9f), strokeWidth = 1.4f)
            }
            GlyphKind.Wave -> {
                val path = Path().apply {
                    moveTo(0f, h * .62f)
                    lineTo(w * .22f, h * .32f)
                    lineTo(w * .44f, h * .7f)
                    lineTo(w * .66f, h * .28f)
                    lineTo(w * .84f, h * .58f)
                    lineTo(w, h * .42f)
                }
                drawPath(path, tone, style = Stroke(width = 1.35f))
            }
            GlyphKind.Chip -> {
                drawRoundRect(
                    color = tone,
                    topLeft = Offset(2.5f, 3.5f),
                    size = Size(w - 5f, h - 7f),
                    cornerRadius = CornerRadius(2f),
                )
                for (i in 0..2) {
                    val x = w * (.28f + i * .22f)
                    drawLine(tone, Offset(x, 0f), Offset(x, 3f), strokeWidth = 1.2f)
                    drawLine(tone, Offset(x, h - 3f), Offset(x, h), strokeWidth = 1.2f)
                }
            }
        }
    }
}

@Composable
private fun NormalBody(snapshot: DetailSnapshot, scale: Float, singleColumn: Boolean) {
    if (singleColumn) {
        Column(verticalArrangement = Arrangement.spacedBy(2.dp * scale)) {
            DetailSection("视频", snapshot.videoRows, scale)
            DetailSection("传输", snapshot.transferRows, scale)
            DetailSection("音频", snapshot.audioRows, scale)
            DetailSection("播放状态", snapshot.statusRows, scale)
        }
    } else {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp * scale)) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp * scale)) {
                DetailSection("视频", snapshot.videoRows, scale)
                DetailSection("传输", snapshot.transferRows, scale)
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp * scale)) {
                DetailSection("音频", snapshot.audioRows, scale)
                DetailSection("播放状态", snapshot.statusRows, scale)
            }
        }
    }
}

@Composable
private fun DiagnosticsBody(snapshot: DetailSnapshot, scale: Float, singleColumn: Boolean) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp * scale)) {
        StartupSection(snapshot.startup, scale)
        if (singleColumn) {
            DetailSection("稳定性", snapshot.stabilityRows, scale)
            DetailSection("线路与协议", snapshot.routeRows, scale)
            DetailSection("运行环境", snapshot.environmentRows, scale)
        } else {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp * scale)) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp * scale)) {
                    DetailSection("稳定性", snapshot.stabilityRows, scale)
                    DetailSection("线路与协议", snapshot.routeRows, scale)
                }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp * scale)) {
                    DetailSection("运行环境", snapshot.environmentRows, scale)
                }
            }
        }
    }
}

private fun packetLabel(startup: Startup): String =
    notedLabel(startup.packetMs, startup.packetNote)

@Composable
private fun StartupSection(startup: Startup, scale: Float) {
    SectionHeader("起播阶段", scale)
    DetailRow(
        "首帧总耗时",
        startupTotalLabel(startup.totalMs, startup.failed),
        scale,
    )
    Row(
        Modifier.fillMaxWidth().height(5.dp)
            .clip(RoundedCornerShape(3.dp))
            .background(NextTvStyle.Divider),
    ) {
        if (startup.totalMs > 0) {
            PhaseBarSegment(startup.prepareMs, NextTvStyle.SpecWarmText)
            PhaseBarSegment(startup.packetMs, NextTvStyle.Accent)
            PhaseBarSegment(startup.frameMs, NextTvStyle.SpecCoolText)
        }
    }
    Row(
        Modifier.fillMaxWidth().padding(top = 1.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        AppText("首字节 ${notedLabel(startup.prepareMs, startup.bytesNote)}", color = NextTvStyle.Muted, fontSize = 8.5.sp * scale, maxLines = 1)
        AppText("首包 ${packetLabel(startup)}", color = NextTvStyle.Muted, fontSize = 8.5.sp * scale, maxLines = 1)
        AppText("首帧 ${notedLabel(startup.frameMs, startup.frameNote)}", color = NextTvStyle.Muted, fontSize = 8.5.sp * scale, maxLines = 1)
    }
    if (startup.totalMs > 0 && (startup.pullMs > 0 || startup.decodeMs > 0)) {
        val init = if (startup.decoderInitMs > 0) "（解码器初始化 ${secondsLabel(startup.decoderInitMs)}）" else ""
        AppText(
            "其中 拉流 ${secondsLabel(startup.pullMs)} · 解码 ${secondsLabel(startup.decodeMs)}$init",
            modifier = Modifier.padding(top = 2.dp),
            color = NextTvStyle.Muted, fontSize = 8.5.sp * scale, maxLines = 1,
        )
    }
    startup.failureRow?.let { (label, value) ->
        DetailRow(label, value, scale)
    }
}

@Composable
private fun RowScope.PhaseBarSegment(ms: Long, tone: Color) {
    if (ms <= 0) return
    Box(Modifier.weight(ms.toFloat()).fillMaxHeight().background(tone.copy(alpha = .82f)))
}

@Composable
private fun DetailSection(title: String, rows: List<Pair<String, String>>, scale: Float) {
    SectionHeader(title, scale)
    rows.forEach { (label, value) -> DetailRow(label, value, scale) }
}

@Composable
private fun SectionHeader(title: String, scale: Float) {
    Row(
        Modifier.fillMaxWidth().padding(top = 5.dp * scale, bottom = 1.dp * scale),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        AppText(title, color = NextTvStyle.Text, fontSize = 10.5.sp * scale, fontWeight = FontWeight.Bold, maxLines = 1)
        Spacer(Modifier.width(7.dp))
        Box(Modifier.weight(1f).height(1.dp).background(NextTvStyle.Divider))
    }
}

@Composable
private fun DetailRow(label: String, value: String, scale: Float) {
    Row(
        Modifier.fillMaxWidth().padding(vertical = .5.dp * scale),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        AppText(
            label,
            Modifier.width(66.dp * scale),
            color = NextTvStyle.Muted,
            fontSize = 9.5.sp * scale,
            maxLines = 1,
        )
        AppText(
            value,
            Modifier.weight(1f),
            color = NextTvStyle.Text,
            fontSize = 10.5.sp * scale,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun DiagnosticsBar(
    open: Boolean,
    summary: String,
    scale: Float,
    onToggle: () -> Unit,
    onCopy: () -> Unit,
) {
    val shape = RoundedCornerShape(7.dp)
    val toggle by rememberUpdatedState(onToggle)
    val copy by rememberUpdatedState(onCopy)
    Row(
        Modifier.fillMaxWidth().height(28.dp)
            .clip(shape)
            .background(NextTvStyle.SpecNeutralFill)
            .border(1.dp, NextTvStyle.SpecNeutralStroke, shape)
            .pointerInput(open) {
                detectTapGestures(
                    onTap = { toggle() },
                    onLongPress = { if (open) copy() },
                )
            }
            .padding(horizontal = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        AppText("诊断信息", color = NextTvStyle.Text, fontSize = 10.5.sp * scale, fontWeight = FontWeight.Bold, maxLines = 1)
        Spacer(Modifier.width(6.dp))
        AppText(
            summary,
            Modifier.weight(1f),
            color = NextTvStyle.Muted,
            fontSize = 8.5.sp * scale,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Spacer(Modifier.width(6.dp))
        AppText(
            if (open) "收起" else "展开",
            color = NextTvStyle.AccentText,
            fontSize = 9.5.sp * scale,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
        )
    }
}

private fun PlaybackSession.detailSnapshot(displayLabel: String): DetailSnapshot {
    val liveFailure = lastFailure
    // A decode error clears player.videoFormat, so fall back to the format the
    // renderer actually reported; otherwise the panel loses the codec it failed on.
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
    val totalMs = firstFrameMillis
    // A dash without a reason reads as a sampling gap, so the mapping lives in one
    // tested place instead of being spelled out per row.
    val display = failureDisplay(
        failure = liveFailure,
        totalMs = totalMs,
        packetMs = startupPacketMillis,
        prepareMs = startupPrepareMillis,
        readyAt = readyAtMillis,
        firstFrameAt = firstFrameAtMillis,
        decoderLabel = videoDecoderLabel,
    )
    val failed = display.failed
    val deadNote = display.deadNote
    val packetNote = display.packetNote
    val frameNote = display.frameNote
    val bytesNote = display.bytesNote
    val failureRow = display.rowLabel?.let { label -> label to display.rowValue.orEmpty() }
    val startup = Startup(
        totalMs = totalMs,
        prepareMs = startupPrepareMillis,
        packetMs = startupPacketMillis,
        frameMs = startupFrameMillis,
        packetNote = packetNote,
        pullMs = startupPullMillis,
        decodeMs = startupDecodeMillis,
        decoderInitMs = startupDecoderInitMillis,
        failed = failed,
        bytesNote = bytesNote,
        frameNote = frameNote,
        failureRow = failureRow,
    )
    val resolutionValue = video?.takeIf { it.height > 0 && it.width > 0 }?.let {
        resolutionLabel(it.height)
    } ?: "—"
    val resolutionContext = video?.takeIf { it.width > 0 && it.height > 0 }?.let {
        "${it.width} × ${it.height}"
    } ?: "—"
    val bitrateValue = bitrate.takeIf { it > 0 }?.let(::bitrateLabel) ?: "—"
    val bitrateContext = when {
        peak != null -> "峰值 ${bitrateLabel(peak)}"
        bitrate > 0 -> "当前轨道"
        else -> "—"
    }
    val decodeValue = if (decodedSoftware) "软解" else "硬解"
    val decodeContext = if (softwareAttempts > 0) "回退 $softwareAttempts 次" else "无解码回退"
    val routeText = routeLabel
    val protocol = protocolLabel(route?.url, replay != null)
    val lastLoadMs = lastLoadMillis
    val lastRebufferMs = lastRebufferAtMillis
    val rebufferCount = stats?.totalRebufferCount ?: 0
    val rebufferTimeMs = stats?.totalRebufferTimeMs ?: 0L
    val droppedFrames = stats?.totalDroppedFrames ?: 0
    val audioChannels = audio?.channelCount ?: 0
    val audioChannel = listOfNotNull(
        audioChannelLabel(audioChannels),
        audio?.sampleRate?.takeIf { it > 0 }?.let { "$it Hz" },
    ).joinToString(" · ")
    val liveOffset = liveOffsetLabel(player, replay != null)
    val videoRows = listOf(
        "编码" to listOfNotNull(
            videoCodecLabel(video?.sampleMimeType)?.let { if (it == "AVC") "H.264 / AVC" else it },
            avcProfileLevel(video?.codecs),
        ).joinToString(" · ").ifBlank { "—" }.let { notedText(it, deadNote) },
        "帧率" to notedText(frameRateLabel(video?.frameRate ?: 0f), deadNote),
        "色彩" to notedText(colorLabel(video?.colorInfo), deadNote),
        "解码器" to videoDecoderLabel.ifBlank { "—" },
        "画幅" to aspectName(aspect),
    )
    val transferRows = listOf(
        "实时速率" to transferRateLabel(bytesPerSecond),
        "协议" to protocol,
        "最近加载" to if (lastLoadMs > 0) "$lastLoadMs ms" else "—",
    )
    val audioRows = listOf(
        "编码" to (audioCodecLabel(audio?.sampleMimeType) ?: audio?.sampleMimeType ?: "—"),
        "声道" to audioChannel,
        "解码器" to audioDecoderLabel.ifBlank { "—" },
    )
    val hitDetail = when {
        warmHitCount <= 0 -> ""
        warmReadyHitCount >= warmHitCount -> "命中 $warmHitCount（就绪）"
        else -> "命中 $warmHitCount（就绪 $warmReadyHitCount）"
    }
    // A hit while no slot budget exists cannot have been prepared, so say why
    // instead of letting it read as a successful warm-up.
    // 4K 链路余量不足时主动只做浅预热——面板要写明这是"低带宽模式"，
    // 而不是让用户以为预加载失灵了。
    val lowBandwidth = uhd && warmSlotCount > 0 && deepWarmLabel != "deep"
    val preloadLabel = when {
        warmSlotCount == 0 && uhdSettling -> listOfNotNull("已暂停·4K 稳定前不预热", hitDetail.ifBlank { null }).joinToString("，")
        warmSlotCount == 0 -> "已关闭"
        hitDetail.isBlank() -> "未命中"
        lowBandwidth -> "$hitDetail·低带宽模式（仅浅预热）"
        else -> hitDetail
    }
    val statusRows = listOf(
        // The ceiling is a soft target: while loading continues a live stream can
        // sit slightly above it, so show it as a goal rather than a ratio.
        "缓冲" to "${notedText(secondsLabel(player.totalBufferedDuration.coerceAtLeast(0)), deadNote)}（目标 ${secondsLabel(bufferTargetMillis)}）",
        "重缓冲" to "$rebufferCount 次 · ${secondsLabel(rebufferTimeMs)}",
        "丢帧" to "$droppedFrames 帧",
        "直播延迟" to notedText(liveOffset, deadNote),
        "显示输出" to displayLabel,
    )
    val stabilityRows = listOf(
        "重缓冲" to "$rebufferCount 次 · ${secondsLabel(rebufferTimeMs)}",
        "卡顿率" to notedText(percentLabel(stallRatioPct), deadNote),
        "最近重缓冲" to agoLabel(lastRebufferMs),
        "解码回退" to "$softwareAttempts 次",
        "音频重试" to "${audioRetryCount} 次",
        "预加载" to preloadLabel,
    )
    val routeRows = listOf(
        "线路" to routeText,
        "协议" to protocol,
        "最近加载" to if (lastLoadMs > 0) "$lastLoadMs ms" else "—",
        "上次失败" to (failure?.let { "${it.code} · ${failureTime(it.at)}" } ?: "无记录"),
    )
    val environmentRows = listOf(
        "渲染" to playbackRenderHostLabel(aspect, uhd, decodedSoftware),
        "设备" to (Build.SUPPORTED_ABIS.firstOrNull() ?: "—"),
        "播放器" to "ExoPlayer ${MediaLibraryInfo.VERSION}",
        "显示" to displayLabel,
    )
    val subtitle = listOfNotNull(
        Ui.displayName(current.name),
        programme?.title?.takeIf { it.isNotBlank() },
        if (replay != null) "回放" else "直播",
    ).joinToString(" · ")
    val diagnosticSummary = "起播 ${startupTotalLabel(totalMs, failed)} · 线路 $routeText · 地址已隐藏"
    val copyText = buildString {
        appendLine("NextTV 播放诊断")
        appendLine("频道：$subtitle")
        appendLine("线路：$routeText · $protocol")
        appendLine("视频：${videoRows.joinToString(" | ") { "${it.first} ${it.second}" }}")
        appendLine("音频：${audioRows.joinToString(" | ") { "${it.first} ${it.second}" }}")
        appendLine("起播：总计 ${startupTotalLabel(totalMs, failed)}，首字节 ${notedLabel(startup.prepareMs, bytesNote)}，首包 ${packetLabel(startup)}，首帧 ${notedLabel(startup.frameMs, frameNote)}")
        failureRow?.let { (label, value) -> appendLine("$label：$value") }
        if (startup.totalMs > 0 && (startup.pullMs > 0 || startup.decodeMs > 0)) {
            val init = if (startup.decoderInitMs > 0) "，其中解码器初始化 ${secondsLabel(startup.decoderInitMs)}" else ""
            appendLine("细分：拉流 ${secondsLabel(startup.pullMs)}，解码 ${secondsLabel(startup.decodeMs)}$init")
        }
        appendLine("状态：缓冲 ${secondsLabel(player.totalBufferedDuration.coerceAtLeast(0))}（目标 ${secondsLabel(bufferTargetMillis)}），重缓冲 $rebufferCount 次 / ${secondsLabel(rebufferTimeMs)}，卡顿率 ${percentLabel(stallRatioPct)}，丢帧 $droppedFrames，直播延迟 $liveOffset")
        appendLine("稳定性：解码回退 $softwareAttempts，音频重试 $audioRetryCount，预加载 $preloadLabel")
        appendLine("环境：${environmentRows.joinToString(" | ") { "${it.first} ${it.second}" }}")
        append(diagnostics())
    }
    return DetailSnapshot(
        subtitle = subtitle,
        resolution = Metric("分辨率", resolutionValue, resolutionContext, NextTvStyle.SpecWarmText, GlyphKind.Screen),
        bitrate = Metric("码率", bitrateValue, bitrateContext, NextTvStyle.AccentText, GlyphKind.Wave),
        decode = Metric("解码", decodeValue, decodeContext, NextTvStyle.SpecCoolText, GlyphKind.Chip),
        videoRows = videoRows,
        transferRows = transferRows,
        audioRows = audioRows,
        statusRows = statusRows,
        startup = startup,
        stabilityRows = stabilityRows,
        routeRows = routeRows,
        environmentRows = environmentRows,
        diagnosticSummary = diagnosticSummary,
        copyText = copyText,
    )
}

private fun bitrateLabel(bitsPerSecond: Int): String = when {
    bitsPerSecond >= 1_000_000 -> String.format(Locale.ROOT, "%.1f Mbps", bitsPerSecond / 1_000_000.0)
    bitsPerSecond > 0 -> String.format(Locale.ROOT, "%.0f Kbps", bitsPerSecond / 1_000.0)
    else -> "—"
}

private fun frameRateLabel(fps: Float): String = when {
    fps <= 0f -> "—"
    fps % 1f == 0f -> String.format(Locale.ROOT, "%.0f fps", fps)
    else -> String.format(Locale.ROOT, "%.2f fps", fps)
}

// Negative means "no frame yet", not a zero ratio.
private fun percentLabel(pct: Double): String =
    if (pct < 0) "—" else String.format(Locale.ROOT, "%.1f%%", pct)

private fun agoLabel(at: Long): String {
    if (at <= 0L) return "—"
    val delta = (android.os.SystemClock.elapsedRealtime() - at).coerceAtLeast(0)
    return when {
        delta < 1000 -> "刚刚"
        delta < 60_000 -> "${delta / 1000} 秒前"
        else -> "${delta / 60_000} 分钟前"
    }
}

private fun protocolLabel(url: String?, replay: Boolean): String {
    val path = url?.substringBefore('?')?.lowercase(Locale.ROOT).orEmpty()
    val protocol = when {
        path.startsWith("http") && path.contains(".m3u8") -> "HLS"
        path.startsWith("http") && path.contains(".mpd") -> "DASH"
        path.startsWith("http") -> "HTTP"
        path.isNotBlank() -> "本地"
        else -> "—"
    }
    return if (protocol == "—") protocol else "$protocol · ${if (replay) "回放" else "直播"}"
}

private fun colorLabel(info: ColorInfo?): String {
    if (info == null) return "—"
    val transfer = when (info.colorTransfer) {
        C.COLOR_TRANSFER_ST2084 -> "HDR10"
        C.COLOR_TRANSFER_HLG -> "HLG"
        C.COLOR_TRANSFER_SDR -> "SDR"
        else -> ""
    }
    val space = when (info.colorSpace) {
        C.COLOR_SPACE_BT709 -> "BT.709"
        C.COLOR_SPACE_BT2020 -> "BT.2020"
        C.COLOR_SPACE_BT601 -> "BT.601"
        else -> ""
    }
    val depth = info.lumaBitdepth.takeIf { it > 0 }?.let { "${it}bit" }
    return listOf(transfer, space, depth).filterNotNull().filter { it.isNotBlank() }.joinToString(" · ").ifBlank { "—" }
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
    return if (level != null) "$profileName @ L${String.format(Locale.ROOT, "%.1f", level)}" else profileName
}

private fun liveOffsetLabel(player: Player, replay: Boolean): String {
    if (replay) return "回放"
    val value = runCatching {
        player.javaClass.methods.firstOrNull { it.name == "getCurrentLiveOffset" && it.parameterCount == 0 }
            ?.invoke(player) as? Long
    }.getOrNull()
    return if (value != null && value >= 0) secondsLabel(value) else "—"
}

private fun failureTime(at: Long): String =
    if (at <= 0L) "时间未知"
    else java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.SIMPLIFIED_CHINESE).format(java.util.Date(at))
