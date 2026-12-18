// SPDX-License-Identifier: GPL-3.0-only
package com.nexttv.core.tv

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/** Eight fading dots replace CircularProgressIndicator's Material3 machinery. */
@Composable
internal fun TvLoadingRing(modifier: Modifier = Modifier, color: Color = NextTvStyle.MediaAccent) {
    val transition = rememberInfiniteTransition(label = "tv-loading-ring")
    val rotation by transition.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(tween(900, easing = LinearEasing), RepeatMode.Restart),
        label = "tv-loading-rotation",
    )
    Canvas(modifier) {
        val center = Offset(size.width / 2f, size.height / 2f)
        val radius = size.minDimension / 2f - 4.dp.toPx()
        val dot = 2.dp.toPx()
        repeat(8) { index ->
            val angle = (rotation + index * 45f) * PI.toFloat() / 180f
            val alpha = 0.25f + 0.75f * (index + 1) / 8f
            drawCircle(
                color = color.copy(alpha = alpha),
                radius = dot,
                center = Offset(center.x + cos(angle) * radius, center.y + sin(angle) * radius),
            )
        }
    }
}
