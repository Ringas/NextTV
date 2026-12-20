// SPDX-License-Identifier: GPL-3.0-only
package com.nexttv.core.tv

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nexttv.core.data.Channel
import com.nexttv.core.ui.LogoLoader
import com.nexttv.core.ui.Ui

/** Shared channel mark for home grid, lists, and player chrome. */
@Composable
fun ChannelLogo(channel: Channel, modifier: Modifier = Modifier, showFallback: Boolean = true) {
    val context = LocalContext.current
    var logo by remember(channel.logo) { mutableStateOf<Bitmap?>(LogoLoader.cached(channel.logo)) }
    DisposableEffect(channel.logo) {
        val cancel = if (logo == null) LogoLoader.fetch(context, channel.logo) { logo = it } else ({})
        onDispose { cancel() }
    }
    Box(modifier, contentAlignment = Alignment.Center) {
        if (logo != null) {
            Image(
                logo!!.asImageBitmap(),
                "${channel.name} 台标",
                Modifier.fillMaxSize().padding(10.dp),
                contentScale = ContentScale.Fit
            )
        } else if (showFallback) {
            AppText(
                Ui.shortName(channel.name),
                fontSize = 34.sp,
                fontWeight = FontWeight.Bold,
                color = Color(0x4DFFFFFF)
            )
        }
    }
}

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
    // 有台标时底色退成中性面板色，让台标本身成为卡片主体；没有台标才用频道色
    // 渐变兜底，免得出现一片认不出频道的纯色块。
    // 浅色主题例外：多数台标是白色透明 PNG，压在白底上会消失，仍用频道色渐变打底。
    val backdrop = if (logo != null && !NextTvStyle.IsLight) Modifier.background(NextTvStyle.Surface) else Modifier.background(channelArtworkBrush(channel))
    Box(modifier.then(backdrop), contentAlignment = Alignment.Center) {
        if (logo != null) {
            Image(
                logo!!.asImageBitmap(),
                "${channel.name} 台标",
                Modifier.fillMaxSize().padding(4.dp),
                contentScale = ContentScale.Fit
            )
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
