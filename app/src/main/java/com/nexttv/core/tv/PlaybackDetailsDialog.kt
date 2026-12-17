// SPDX-License-Identifier: GPL-3.0-only
@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.nexttv.core.tv

import android.content.ClipData
import android.content.ClipboardManager
import android.os.Build
import android.view.KeyEvent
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
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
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
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.media3.common.C
import androidx.media3.common.ColorInfo
import androidx.media3.common.Format
import androidx.media3.common.MediaLibraryInfo
import androidx.media3.common.Player
import com.nexttv.audioChannelLabel
import com.nexttv.audioCodecLabel
import com.nexttv.core.ui.Ui
import com.nexttv.resolutionLabel
import com.nexttv.videoCodecLabel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.Locale

/*
 * 播放详情（设计稿 v3）三个状态共用一套底板：
 *  - 默认层在播：三张汇总卡（分辨率 / 码率 / 解码）+ 视频 / 音频 / 播放 三块
 *  - 默认层失败：汇总卡留空值（未出画 / 未出画 / 软解·回退 N 次）+ 失败原因块
 *  - 诊断层：起播阶段（总耗时 + 三段进度 + 细分注解）+ 稳定性 / 线路与协议 / 运行环境
 *
 * 底板口径（设计稿标注）：白色 4% 填充、圆角 14dp；区块头 44、行高 38、块底留白 14；
 * 字阶 36 / 25 / 19 / 18，落到本面板的一半（面板宽 660dp，设计稿 2 倍图）即
 * 18 / 12.5 / 9.5 / 9 sp，再乘面板自身的 scale。
 */

private enum class GlyphKind { Screen, Wave, Chip }

private data class MetricCard(
    val label: String,
    val value: String,
    val context: String,
    val tone: Color,
    val glyph: GlyphKind,
)

/** 一格「标签 + 值」，设计稿里同一行左右各一格。 */
private data class Fact(
    val label: String,
    val value: String,
    val tone: Color = Color.Unspecified,
)

private data class FactRow(val left: Fact, val right: Fact? = null)

private data class Block(val title: String, val rows: List<FactRow>)

private data class Startup(
    val totalMs: Long,
    val prepareMs: Long,
    val pullMs: Long,
    val frameMs: Long,
    val decodeMs: Long,
    val decoderInitMs: Long,
    val failed: Boolean,
    val note: String,
)

private data class DetailSnapshot(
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

@Composable
internal fun PlaybackDetailsDialog(engine: PlaybackSession, onDismiss: () -> Unit) {
    val hostView = LocalView.current
    val displayLabel = hostView.display?.mode?.let { mode ->
        "${mode.physicalWidth}×${mode.physicalHeight} · ${mode.refreshRate.toInt()}"
    } ?: "—"
    var snapshot by remember(engine, displayLabel) { mutableStateOf(engine.detailSnapshot(displayLabel)) }
    LaunchedEffect(engine, displayLabel) {
        while (true) {
            snapshot = engine.detailSnapshot(displayLabel)
            delay(1000)
        }
    }
    val screen = LocalConfiguration.current
    // 弹窗外部尺寸只跟随真实字号倍率，避免默认字号下把屏幕占满；
    // 但内部文字仍会按排版视口倍率渲染，所以内容行高/间距必须用实际渲染倍率，
    // 否则卡片和行高会比文字小一圈，分辨率/码率/解码等值会被裁切。
    val outerFontScale = LocalBaseFontScale.current.coerceAtLeast(1f)
    val textFontScale = LocalDensity.current.fontScale.coerceAtLeast(1f)
    val panelWidth = (screen.screenWidthDp - 48f).coerceAtLeast(240f).coerceAtMost(660f * outerFontScale)
    val panelHeight = minOf((screen.screenHeightDp - 48f).coerceAtLeast(120f), 480f * outerFontScale)
    val outerPad = 22f * outerFontScale
    val contentWidth = (panelWidth - outerPad * 2f).coerceAtLeast(120f)
    val contentBudget = panelHeight - outerPad - 5f * outerFontScale - 10f * outerFontScale -
        InteractionStyle.heading.value * 1.3f * textFontScale
    val scale = minOf(contentWidth / (580f * outerFontScale), contentBudget / 368f).coerceIn(.72f, 1.08f)
    val detailScale = scale.coerceAtLeast(.85f)
    val layoutScale = scale * textFontScale
    val detailScroll = rememberScrollState()
    val detailFocus = remember { FocusRequester() }
    val step = with(LocalDensity.current) { (44.dp * layoutScale).toPx() }
    var diagnosticsOpen by remember(engine) { mutableStateOf(false) }
    var copied by remember { mutableStateOf(false) }
    LaunchedEffect(copied) {
        if (copied) {
            delay(1800)
            copied = false
        }
    }

    fun navigate(keyCode: Int): Boolean {
        if (!TvInput.vertical(keyCode)) return false
        detailScroll.dispatchRawDelta(if (keyCode == KeyEvent.KEYCODE_DPAD_DOWN) step else -step)
        return true
    }

    TvDialog(
        if (diagnosticsOpen) "播放诊断" else "播放详情",
        onDismiss,
        width = 660.dp,
        onKeyboardNavigate = ::navigate,
        titleScale = detailScale,
        bottomPadding = 5.dp * outerFontScale,
        maxHeight = 480.dp,
        titleTrailing = {
            AppText(
                if (diagnosticsOpen) "按 OK 收起" else "返回关闭",
                color = NextTvStyle.Muted,
                fontSize = InteractionStyle.captionSmall,
                maxLines = 1,
            )
        },
    ) {
        val inWindow = LocalInWindowModal.current
        val context = LocalContext.current
        fun copyDiagnostics() {
            val clipboard = context.getSystemService(ClipboardManager::class.java)
            clipboard?.setPrimaryClip(ClipData.newPlainText("NextTV 播放诊断", snapshot.copyText))
            copied = true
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
                    longPressJob = scope.launch {
                        delay(650)
                        copyDiagnostics()
                        longPressDone = true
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

        Box(Modifier.weight(1f).fillMaxWidth()) {
            Column(Modifier.fillMaxSize()) {
            AppText(
                snapshot.subtitle,
                Modifier.fillMaxWidth(),
                color = NextTvStyle.Muted,
                fontSize = 9.5f.detailSp(scale, 10f),
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(6.dp * layoutScale))
            Row(
                Modifier.fillMaxWidth().height((68.dp * layoutScale).coerceAtLeast(58.dp * textFontScale)),
                horizontalArrangement = Arrangement.spacedBy(8.dp * layoutScale),
            ) {
                SummaryCard(snapshot.resolution, Modifier.weight(1f).fillMaxHeight(), scale)
                SummaryCard(snapshot.bitrate, Modifier.weight(1f).fillMaxHeight(), scale)
                SummaryCard(snapshot.decode, Modifier.weight(1f).fillMaxHeight(), scale)
            }
            Spacer(Modifier.height(7.dp * layoutScale))
            Box(
                Modifier.weight(1f).fillMaxWidth()
                    .focusRequester(detailFocus)
                    .onPreviewKeyEvent(::handleDetailKey)
                    .focusable(),
            ) {
                Column(Modifier.fillMaxWidth().appVerticalScroll(detailScroll)) {
                    if (diagnosticsOpen) {
                        StartupBlock(snapshot.startup, scale)
                        Spacer(Modifier.height(8.dp * layoutScale))
                        DetailBlock(snapshot.stability, scale)
                        Spacer(Modifier.height(8.dp * layoutScale))
                        DetailBlock(snapshot.route, scale)
                        Spacer(Modifier.height(8.dp * layoutScale))
                        DetailBlock(snapshot.environment, scale)
                    } else {
                        snapshot.blocks.forEachIndexed { index, block ->
                            if (index > 0) Spacer(Modifier.height(8.dp * layoutScale))
                            DetailBlock(block, scale)
                        }
                    }
                }
            }
            Spacer(Modifier.height(8.dp * layoutScale))
            DiagnosticsBar(
                text = snapshot.barText,
                open = diagnosticsOpen,
                scale = scale,
                onToggle = { diagnosticsOpen = !diagnosticsOpen },
                onCopy = { copyDiagnostics() },
            )
            }
            if (copied) {
                AppText(
                    "诊断信息已复制",
                    Modifier.align(Alignment.BottomCenter)
                        .padding(bottom = 42.dp * layoutScale)
                        .readingSurface(RoundedCornerShape(InteractionStyle.radius))
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                    color = NextTvStyle.Text,
                    fontSize = InteractionStyle.caption,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                )
            }
        }
    }
}

private fun Float.detailSp(scale: Float, floor: Float): TextUnit =
    maxOf(floor, this * scale.coerceAtLeast(.85f)).sp

@Composable
private fun SummaryCard(metric: MetricCard, modifier: Modifier, scale: Float) {
    val unit = scale * LocalDensity.current.fontScale.coerceAtLeast(1f)
    val shape = RoundedCornerShape((12f * unit).dp)
    Row(
        modifier
            .clip(shape)
            .background(NextTvStyle.DetailCardFill)
            .border(.75.dp, NextTvStyle.DetailCardStroke, shape),
    ) {
        Box(Modifier.width((2f * unit).dp).fillMaxHeight().background(metric.tone.copy(alpha = .62f)))
        Column(Modifier.weight(1f).padding(start = (10f * unit).dp, end = (10f * unit).dp, top = (8f * unit).dp, bottom = (8f * unit).dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                AppText(
                    metric.label,
                    Modifier.weight(1f),
                    color = NextTvStyle.Muted,
                    fontSize = 9.5f.detailSp(scale, 10f),
                    maxLines = 1,
                )
                MetricGlyph(metric.glyph, metric.tone, unit)
            }
            Spacer(Modifier.weight(1f))
            AppText(
                metric.value,
                color = metric.tone,
                fontSize = 18f.detailSp(scale, 15f),
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            AppText(
                metric.context,
                color = NextTvStyle.Muted,
                fontSize = 9f.detailSp(scale, 10f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun MetricGlyph(glyph: GlyphKind, tone: Color, unit: Float) {
    Canvas(Modifier.size((15f * unit).dp)) {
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

/** 一块：主题自适应底板（深色半透明、浅色浅灰）、14dp 圆角、块头 22dp、行高 19dp（都随面板 scale 缩放）。 */
@Composable
private fun DetailBlock(block: Block, scale: Float) {
    val fontScale = LocalDensity.current.fontScale.coerceAtLeast(1f)
    val unit = scale * fontScale
    val shape = RoundedCornerShape((14f * unit).dp)
    Column(
        Modifier.fillMaxWidth()
            .clip(shape)
            .background(NextTvStyle.DetailCardFill)
            .border(.75.dp, NextTvStyle.DetailCardStroke, shape)
            .padding(horizontal = (14f * unit).dp, vertical = (8f * unit).dp),
    ) {
        AppText(
            block.title,
            color = NextTvStyle.Text,
            fontSize = 9.5f.detailSp(scale, 10f),
            fontWeight = FontWeight.Bold,
            maxLines = 1,
        )
        Spacer(Modifier.height((4f * unit).dp))
        block.rows.forEach { row ->
            Row(Modifier.fillMaxWidth().height((18.dp * unit).coerceAtLeast(15.dp * fontScale)), verticalAlignment = Alignment.CenterVertically) {
                FactCell(row.left, Modifier.weight(1f), scale)
                if (row.right != null) FactCell(row.right, Modifier.weight(1f), scale) else Spacer(Modifier.weight(1f))
            }
        }
    }
}

@Composable
private fun FactCell(fact: Fact, modifier: Modifier, scale: Float) {
    val unit = scale * LocalDensity.current.fontScale.coerceAtLeast(1f)
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        AppText(
            fact.label,
            color = NextTvStyle.Muted,
            fontSize = 9.5f.detailSp(scale, 10f),
            maxLines = 1,
        )
        Spacer(Modifier.width((10f * unit).dp))
        AppText(
            fact.value,
            Modifier.weight(1f),
            color = if (fact.tone == Color.Unspecified) NextTvStyle.Text else fact.tone,
            fontSize = 12.5f.detailSp(scale, 11f),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** 起播阶段：左侧总耗时大字，右侧准备 / 拉流 / 首帧三段，下面一条三段进度，最后一行细分注解。 */
@Composable
private fun StartupBlock(startup: Startup, scale: Float) {
    val fontScale = LocalDensity.current.fontScale.coerceAtLeast(1f)
    val unit = scale * fontScale
    val shape = RoundedCornerShape((14f * unit).dp)
    Column(
        Modifier.fillMaxWidth()
            .clip(shape)
            .background(NextTvStyle.DetailCardFill)
            .border(.75.dp, NextTvStyle.DetailCardStroke, shape)
            .padding(horizontal = (14f * unit).dp, vertical = (9f * unit).dp),
    ) {
        AppText("起播阶段", color = NextTvStyle.Text, fontSize = 9.5f.detailSp(scale, 10f), fontWeight = FontWeight.Bold, maxLines = 1)
        Spacer(Modifier.height((6f * unit).dp))
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Bottom) {
            Column(Modifier.weight(.30f)) {
                AppText("首帧耗时", color = NextTvStyle.Muted, fontSize = 9.5f.detailSp(scale, 10f), maxLines = 1)
                Spacer(Modifier.height((2f * unit).dp))
                AppText(
                    if (startup.failed && startup.totalMs <= 0L) "失败" else secondsValue(startup.totalMs),
                    color = if (startup.failed && startup.totalMs <= 0L) NextTvStyle.Error else NextTvStyle.Text,
                    fontSize = 18f.detailSp(scale, 15f),
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                )
            }
            PhaseColumn("准备", millisValue(startup.prepareMs), Modifier.weight(.235f), scale)
            PhaseColumn("拉流", millisValue(startup.pullMs), Modifier.weight(.235f), scale)
            PhaseColumn("首帧", millisValue(startup.frameMs), Modifier.weight(.235f), scale)
        }
        Spacer(Modifier.height((7f * unit).dp))
        Row(
            Modifier.fillMaxWidth().height((6.dp * unit).coerceAtLeast(5.dp * fontScale))
                .clip(RoundedCornerShape((3f * unit).dp))
                .background(NextTvStyle.DetailTrack),
        ) {
            if (startup.prepareMs > 0L) PhaseBarSegment(startup.prepareMs, NextTvStyle.PhasePrepare)
            if (startup.pullMs > 0L) PhaseBarSegment(startup.pullMs, NextTvStyle.PhasePull)
            if (startup.frameMs > 0L) PhaseBarSegment(startup.frameMs, NextTvStyle.PhaseFrame)
        }
        if (startup.note.isNotBlank()) {
            Spacer(Modifier.height((6f * unit).dp))
            AppText(
                startup.note,
                Modifier.fillMaxWidth(),
                color = NextTvStyle.Muted,
                fontSize = 9f.detailSp(scale, 10f),
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun PhaseColumn(label: String, value: String, modifier: Modifier, scale: Float) {
    val unit = scale * LocalDensity.current.fontScale.coerceAtLeast(1f)
    Column(modifier) {
        AppText(label, color = NextTvStyle.Muted, fontSize = 9.5f.detailSp(scale, 10f), maxLines = 1)
        Spacer(Modifier.height((2f * unit).dp))
        AppText(value, color = NextTvStyle.Text, fontSize = 12.5f.detailSp(scale, 11f), fontWeight = FontWeight.SemiBold, maxLines = 1)
    }
}

@Composable
private fun RowScope.PhaseBarSegment(ms: Long, tone: Color) {
    if (ms <= 0) return
    Box(Modifier.weight(ms.toFloat()).fillMaxHeight().background(tone.copy(alpha = .85f)))
}

@Composable
private fun DiagnosticsBar(
    text: String,
    open: Boolean,
    scale: Float,
    onToggle: () -> Unit,
    onCopy: () -> Unit,
) {
    val fontScale = LocalDensity.current.fontScale.coerceAtLeast(1f)
    val unit = scale * fontScale
    val shape = RoundedCornerShape((10f * unit).dp)
    val toggle by rememberUpdatedState(onToggle)
    val copy by rememberUpdatedState(onCopy)
    Row(
        Modifier.fillMaxWidth().height((28.dp * unit).coerceAtLeast(24.dp * fontScale))
            .clip(shape)
            .background(NextTvStyle.DetailCardFill)
            .border(.75.dp, NextTvStyle.DetailCardStroke, shape)
            .pointerInput(open) {
                detectTapGestures(
                    onTap = { toggle() },
                    onLongPress = { if (open) copy() },
                )
            }
            .padding(horizontal = (12f * unit).dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        AppText(if (open) "播放诊断" else "诊断信息", color = NextTvStyle.Text, fontSize = 9.5f.detailSp(scale, 10f), fontWeight = FontWeight.Bold, maxLines = 1)
        Spacer(Modifier.width((8f * unit).dp))
        AppText(
            text,
            Modifier.weight(1f),
            color = NextTvStyle.Muted,
            fontSize = 9f.detailSp(scale, 10f),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Spacer(Modifier.width((8f * unit).dp))
        AppText(
            if (open) "OK 收起 · 长按复制" else "OK 展开 · 长按复制",
            color = NextTvStyle.AccentText,
            fontSize = 9f.detailSp(scale, 10f),
            fontWeight = FontWeight.Medium,
            maxLines = 1,
        )
    }
}

private fun PlaybackSession.detailSnapshot(displayLabel: String): DetailSnapshot {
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
    val totalMs = firstFrameMillis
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
    val bitrateCard = MetricCard(
        "码率",
        if (uhdBlocked) "—" else if (bitrate > 0) String.format(Locale.ROOT, "%.1f", bitrate / 1_000_000.0) else "—",
        when {
            uhdBlocked -> "未出画"
            bitrate <= 0 -> "未出画"
            peak != null -> "Mbps · 峰值 ${String.format(Locale.ROOT, "%.1f", peak / 1_000_000.0)}"
            else -> "Mbps · 当前轨道"
        },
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
    // 4K 稳定前主动不预热，要写明是“暂停”而不是“关掉了”。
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
            FactRow(Fact("屏幕输出", displayLabel), Fact("屏幕HDR", displayHdrCapability)),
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
    return if (level != null) "$profileName @ L${String.format(Locale.ROOT, "%.1f", level)}" else profileName
}

private fun liveOffsetLabel(player: Player, replay: Boolean): String {
    if (replay) return "回放"
    val value = runCatching {
        player.javaClass.methods.firstOrNull { it.name == "getCurrentLiveOffset" && it.parameterCount == 0 }
            ?.invoke(player) as? Long
    }.getOrNull()
    return if (value != null && value >= 0) secondsValue(value) else "—"
}