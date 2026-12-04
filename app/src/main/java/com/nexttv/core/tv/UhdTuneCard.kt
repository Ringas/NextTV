// SPDX-License-Identifier: GPL-3.0-only
package com.nexttv.core.tv

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nexttv.core.data.Channel

/**
 * 4K 切出过渡卡。
 *
 * TCL 上 4K 走硬件视频层，PixelCopy 读不到（返回纯黑），位图保留这条路对 4K 完全
 * 无效；旧层一交出去，新层又还要 1.0–1.8 s 才出首帧，中间就是纯黑——用户看到的
 * 「4K 切出必现闪黑」。既然没有可用的旧画面，就不要假装有：改画一张暗色频道卡，
 * 让这 1–2 秒变成「我知道你在换台」，而不是「机器坏了」。
 *
 * 只在前一路是 4K 时使用（引擎的 previousUhd），1080/720 仍然走原来的保留画面，
 * 不引入多余的黑屏闪烁。
 */
@Composable
internal fun UhdTuneCard(
    channel: Channel,
    alpha: Float,
    modifier: Modifier = Modifier,
    /** 巡航跳台时显示「正在寻找可用频道 N/5」，普通换台仍是「正在切换」。 */
    subtitle: String = "正在切换",
) {
    Box(
        modifier
            .fillMaxSize()
            .graphicsLayer { this.alpha = alpha }
            // 石墨渐变而不是纯黑：一眼能看出这是界面，不是没有信号。
            // 石墨渐变而不是纯黑：一眼能看出这是界面，不是没有信号。
            .background(
                Brush.verticalGradient(
                    listOf(Color(0xFF1A1F27), Color(0xFF0D1015), Color(0xFF161A21)),
                ),
            ),
        contentAlignment = Alignment.Center,
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            // 隐藏组的台没有号码（0）：这张卡上宁可不显示，也不要摆一个「000」。
            if (channel.number > 0) AppText(
                channel.number.toString().padStart(3, '0'),
                color = NextTvStyle.Muted,
                fontSize = InteractionStyle.displayLarge,
                fontWeight = FontWeight.Medium,
                letterSpacing = 3.sp,
            )
            AppText(
                channel.name,
                modifier = Modifier.padding(top = 10.dp),
                color = NextTvStyle.Text,
                fontSize = InteractionStyle.title,
            )
            AppText(
                subtitle,
                modifier = Modifier.padding(top = 16.dp),
                color = NextTvStyle.Muted.copy(alpha = 0.72f),
                fontSize = InteractionStyle.caption,
            )
        }
    }
}
