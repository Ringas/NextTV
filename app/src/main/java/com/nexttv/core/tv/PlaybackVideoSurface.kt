// SPDX-License-Identifier: GPL-3.0-only
@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
package com.nexttv.core.tv

import android.graphics.Color
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.Player
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView

/**
 * Six display choices. Values 0..2 keep the old persisted meaning so existing
 * route choices survive the menu rewrite; 3..5 are the new fixed frames.
 *
 * 0 original: source frame, no crop/stretch
 * 1 crop:     screen frame, keep source aspect and crop overflow
 * 2 fill:     screen frame, stretch to fill
 * 3 4:3       fixed 4:3 frame, crop source to fill it
 * 4 16:9      fixed 16:9 frame, crop source to fill it
 * 5 2.35:1    fixed 2.35:1 frame, crop source to fill it
 */
internal const val ASPECT_ORIGINAL=0
internal const val ASPECT_CROP=1
internal const val ASPECT_FILL=2
internal const val ASPECT_4_3=3
internal const val ASPECT_16_9=4
internal const val ASPECT_2_35=5
internal const val ASPECT_MAX=5

/**
 * The actual picture frame inside the screen. 0 means "use the whole screen";
 * a positive value lets the player view itself become the source or preset
 * frame, so the black bars live outside the video surface instead of inside it.
 */
internal fun playbackFrameAspect(aspect:Int, sourceAspect:Float):Float = when(aspect.coerceIn(0,ASPECT_MAX)){
 ASPECT_ORIGINAL -> sourceAspect.takeIf{it>0f} ?: 0f
 ASPECT_4_3 -> 4f/3f
 ASPECT_16_9 -> 16f/9f
 ASPECT_2_35 -> 2.35f
 else -> 0f
}

internal fun playerResizeMode(aspect: Int): Int = when (aspect.coerceIn(0,ASPECT_MAX)) {
 ASPECT_ORIGINAL -> AspectRatioFrameLayout.RESIZE_MODE_FIT
 ASPECT_FILL -> AspectRatioFrameLayout.RESIZE_MODE_FILL
 else -> AspectRatioFrameLayout.RESIZE_MODE_ZOOM
}

/** Used only for the short retained-frame overlay; live video is handled by [PlayerView]. */
internal fun playbackContentScale(aspect: Int): ContentScale = when (aspect.coerceIn(0,ASPECT_MAX)) {
 ASPECT_ORIGINAL -> ContentScale.Fit
 ASPECT_FILL -> ContentScale.FillBounds
 else -> ContentScale.Crop
}

/**
 * Places the video inside the real target frame. For 原始 the frame follows the
 * source; for 4:3 / 16:9 / 2.35:1 it is the fixed frame; for 填充 / 裁剪 it stays
 * full-screen. Black bars are therefore outside the video surface, not baked
 * into a full-screen surface by the player.
 */
@Composable internal fun PlaybackVideoFrame(
 aspect: Int,
 sourceAspect: Float,
 content: @Composable BoxScope.() -> Unit,
) {
 val frameAspect = playbackFrameAspect(aspect, sourceAspect)
 Box(Modifier.fillMaxSize().background(androidx.compose.ui.graphics.Color.Black), contentAlignment = Alignment.Center) {
  Box(
   Modifier
    .then(if (frameAspect > 0f) Modifier.aspectRatio(frameAspect) else Modifier.fillMaxSize())
    .clipToBounds(),
   content = content,
  )
 }
}

/**
 * Real video resize policy via PlayerView/AspectRatioFrameLayout.
 *
 * PlayerView is sized by [PlaybackVideoFrame]; resizeMode only decides how the
 * source fills that target frame. Controls and focus stay owned by Next TV;
 * PlayerView is used as a dumb surface.
 */
@Composable internal fun PlaybackVideoSurface(
 player: Player,
 aspect: Int,
 keepLastFrame: Boolean,
 retained: RetainedVideoFrame,
) {
 val context = LocalContext.current
 val root = LocalView.current
 val playerView = remember(context) {
  PlayerView(context).apply {
   useController = false
   setShutterBackgroundColor(Color.BLACK)
   isFocusable = false
   isFocusableInTouchMode = false
  }
 }
 DisposableEffect(root, playerView, retained) {
  retained.surfaceRoot = playerView
  onDispose {
   if (retained.surfaceRoot === playerView) retained.surfaceRoot = null
   playerView.player = null
  }
 }
 Box(Modifier.fillMaxSize().clipToBounds(), contentAlignment = Alignment.Center) {
  AndroidView(
   factory = { playerView },
   modifier = Modifier.fillMaxSize().clipToBounds(),
   update = { view ->
    if (view.player !== player) view.player = player
    view.setResizeMode(playerResizeMode(aspect))
    view.setKeepContentOnPlayerReset(keepLastFrame)
   },
  )
 }
}
