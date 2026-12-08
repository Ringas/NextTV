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
import androidx.compose.ui.unit.dp
import com.nexttv.core.data.Channel

/**
 * 换台台标卡：开启「换台保留画面」后，所有档位统一的兜底。
 *
 * 保帧优先：旧画面还留在屏上时绝不画这张卡，用户继续看上一台直到新台首帧顶上。
 * 只有这一刻**真的没有画面**才用它顶住：
 *  - 旧层在换台那一刻就没有帧（失败的落台、冷启动）；
 *  - 或者旧解码器必须提前放掉（4K↔4K 单 UHD 解码块），那一帧在 0.2–0.3 s 内
 *    就被 SurfaceFlinger 丢掉，而新台首帧还要 1–2 s。
 *
 * 卡上只保留频道名与状态文案。频道编号对「我在切哪一台」没有帮助，反而和
 * 频道名抢视线，已经去掉（隐藏组的台本来也没有编号）。
 *
 * 背景是石墨渐变而不是纯黑：一眼能看出这是界面在换台，不是没有信号。
 */
@Composable
internal fun TuneCard(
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
            .background(
                Brush.verticalGradient(
                    listOf(Color(0xFF1A1F27), Color(0xFF0D1015), Color(0xFF161A21)),
                ),
            ),
        contentAlignment = Alignment.Center,
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            AppText(
                channel.name,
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
