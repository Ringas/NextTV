// SPDX-License-Identifier: GPL-3.0-only
@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.nexttv.core.tv

import android.content.ClipData
import android.content.ClipboardManager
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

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

@Composable
internal fun PlaybackDetailsDialog(engine: PlaybackSession, onDismiss: () -> Unit) {
    val hostView = LocalView.current
    // UI 层模式，不是视频输出分辨率：4K 走厂商 video plane/overlay 直出面板，不经过这层。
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
    val textFontScale = InteractionStyle.uiScale.coerceAtLeast(1f)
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
                // 1080p 上默认层正好差一行的位置：最后一块被截掉半截，读起来像排版坏了。
                // 截断本身没问题（能滚动），缺的是一个"下面还有"的暗示，所以底部留一条
                // 融进面板底色的渐隐，再压一个向下的角标；滚到底就撤掉。
                // 滚到中间时顶部同样会把一行切一半，给一条反方向的渐隐，让"上下都有内容"
                // 这件事一眼可辨；顶到底各自撤掉。
                if (detailScroll.value > 2) {
                    Box(
                        Modifier.align(Alignment.TopCenter).fillMaxWidth()
                            .height(24.dp * layoutScale)
                            .background(
                                Brush.verticalGradient(
                                    listOf(NextTvStyle.Surface, NextTvStyle.Surface.copy(alpha = 0f)),
                                ),
                            ),
                    )
                }
                val below = detailScroll.maxValue - detailScroll.value
                if (below > 2) {
                    Box(
                        Modifier.align(Alignment.BottomCenter).fillMaxWidth()
                            .height(24.dp * layoutScale)
                            .background(
                                Brush.verticalGradient(
                                    listOf(NextTvStyle.Surface.copy(alpha = 0f), NextTvStyle.Surface),
                                ),
                            ),
                    )
                    Canvas(
                        Modifier.align(Alignment.BottomCenter)
                            .padding(bottom = 3.dp * layoutScale)
                            .size(12.dp * layoutScale),
                    ) {
                        val w = size.width
                        val h = size.height
                        val stroke = w * .16f
                        drawLine(NextTvStyle.Muted, Offset(w * .16f, h * .34f), Offset(w * .5f, h * .68f), strokeWidth = stroke, cap = StrokeCap.Round)
                        drawLine(NextTvStyle.Muted, Offset(w * .5f, h * .68f), Offset(w * .84f, h * .34f), strokeWidth = stroke, cap = StrokeCap.Round)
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

@Composable
private fun SummaryCard(metric: MetricCard, modifier: Modifier, scale: Float) {
    val unit = scale * InteractionStyle.uiScale.coerceAtLeast(1f)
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
    val fontScale = InteractionStyle.uiScale.coerceAtLeast(1f)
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
    val unit = scale * InteractionStyle.uiScale.coerceAtLeast(1f)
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
    val fontScale = InteractionStyle.uiScale.coerceAtLeast(1f)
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
            // 预热命中时只有「准备」有真实耗时，拉流/首帧根本没单独计时。原先这里
            // 落成 "—"，和"测出来是 0"难分，读起来像数据丢了；改为明确说"未采集"。
            val untimed = startup.pullMs <= 0L && startup.frameMs <= 0L && startup.totalMs > 0L
            PhaseColumn("准备", millisValue(startup.prepareMs), Modifier.weight(.235f), scale)
            PhaseColumn("拉流", if (untimed) "未采集" else millisValue(startup.pullMs), Modifier.weight(.235f), scale)
            PhaseColumn("首帧", if (untimed) "未采集" else millisValue(startup.frameMs), Modifier.weight(.235f), scale)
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
    val unit = scale * InteractionStyle.uiScale.coerceAtLeast(1f)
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
    val fontScale = InteractionStyle.uiScale.coerceAtLeast(1f)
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
