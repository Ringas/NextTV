// SPDX-License-Identifier: GPL-3.0-only
package com.nexttv.core.tv

import android.graphics.Bitmap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nexttv.core.data.Channel
import com.nexttv.core.ui.LogoLoader

/**
 * 首页卡片的画面区：台标本身就是卡片内容，铺满整块 16:9，只留 4dp 呼吸边。
 * 底色用中性的面板色，台标是唯一主体；没有台标或还没加载完时退回每台固定的
 * 频道色渐变 + 短台名，比一张纯色卡片更容易一眼认出频道。
 */
@Composable
internal fun ChannelArtwork(channel: Channel, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    var logo by remember(channel.logo) { mutableStateOf<Bitmap?>(LogoLoader.cached(channel.logo)) }
    DisposableEffect(channel.logo) {
        val cancel = if (logo == null) LogoLoader.fetch(context, channel.logo) { logo = it } else ({})
        onDispose { cancel() }
    }
    // 底色只做一件事：让台标周围的「呼吸边 + Fit 留白」看不出来，看起来就是铺满。
    //  1. 台标自带整块底板（黑底白字最常见）→ 直接用它的底色，浅色卡片上也不会多一圈白边；
    //  2. 没有底板但台标本身很亮（白字透明 PNG）→ 浅色主题只能给频道色底板，否则白字消失；
    //     这块底板是品牌色，像一张有底色的台标图，不是「漏出来的边」；
    //  3. 其余情况 → 面板色，深浅主题都与卡片同色；没有台标才用频道色渐变 + 短台名兜底。
    val art = logo
    val logoImage = remember(art) { art?.asImageBitmap() }
    val ownPlate = remember(channel.logo, art) { art?.artworkPlateColor() }
    val brightOnLight = art != null && NextTvStyle.IsLight && remember(channel.logo, art) { art.artworkNeedsPlate() }
    val backdrop = when {
        ownPlate != null -> Modifier.background(ownPlate)
        brightOnLight -> Modifier.background(channelArtworkBrush(channel))
        art != null -> Modifier.background(NextTvStyle.Surface)
        else -> Modifier.background(channelArtworkBrush(channel))
    }
    // 台标图里常自带宽边（尤其白字透明 PNG），Fit 之后就在卡片上留出一圈。这里只放大
    // 到刚好吃掉窄的那一边、且最多 25%，把外圈边裁掉又不至于切到台标本体。
    val zoom = remember(channel.logo, art, ownPlate) {
        val bitmap = art ?: return@remember 1f
        // 自带整块底板：图本身就是满幅的 16:9，Fit 正好铺满，不能再放大。
        if (ownPlate != null) return@remember 1f
        val tile = 16f / 9f
        val ratio = bitmap.width.toFloat() / bitmap.height.coerceAtLeast(1)
        val fill = if (ratio >= tile) ratio / tile else tile / ratio
        maxOf(fill, 1.12f).coerceIn(1f, 1.25f)
    }
    Box(modifier.then(backdrop), contentAlignment = Alignment.Center) {
        if (logoImage != null) {
            // 直接用一次 drawImage 完成「铺满 + 轻微裁边」：原来走 graphicsLayer 缩放 +
            // clipToBounds，每张台标都会额外开一层离屏缓冲，滚动时每帧 7、8 个 saveLayer
            // 是录制显示列表里最大的一块。这里退化成一次带目标尺寸的位图绘制。
            Canvas(
                Modifier.fillMaxSize().padding(if (ownPlate != null) 4.dp else 0.dp)
            ) {
                val bitmap = logoImage!!
                if (size.width <= 0f || size.height <= 0f) return@Canvas
                val fit = minOf(size.width / bitmap.width, size.height / bitmap.height)
                val scale = fit * zoom
                val w = (bitmap.width * scale).toInt()
                val h = (bitmap.height * scale).toInt()
                if (w <= 0 || h <= 0) return@Canvas
                translate((size.width - w) / 2f, (size.height - h) / 2f) {
                    drawImage(
                        bitmap,
                        dstSize = androidx.compose.ui.unit.IntSize(w, h),
                        filterQuality = androidx.compose.ui.graphics.FilterQuality.Low
                    )
                }
            }
        } else {
            AppText(
                channelCoverMark(channel.name),
                fontSize = 26.sp,
                fontWeight = FontWeight.Bold,
                color = Color(0x99FFFFFF),
                maxLines = 1
            )
        }
    }
}