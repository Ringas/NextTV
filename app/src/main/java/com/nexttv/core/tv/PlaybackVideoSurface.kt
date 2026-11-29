// SPDX-License-Identifier: GPL-3.0-only
@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
package com.nexttv.core.tv

import android.graphics.Color
import androidx.compose.foundation.layout.Box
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
 * Maps the persisted UI mode to the real Media3 resize policy.
 *
 * 0 = FIT   keep source aspect, letterbox inside the player
 * 1 = ZOOM  keep source aspect, fill the player and crop the overflow
 * 2 = FILL  stretch to the player bounds, allowed to change source aspect
 * 3 = AUTO  resolved to FIT or ZOOM from the current source, never FILL
 */
internal const val ASPECT_MODE_AUTO=3
private const val ASPECT_MATCH_TOLERANCE=0.02f
private const val ASPECT_AUTO_CROP_LIMIT=0.08f

/**
 * Resolves the four user-facing modes. Auto keeps the source undistorted:
 * matching aspects use FIT, small overflows use ZOOM to drop tiny black bars,
 * and large mismatches (4:3 on 16:9) keep FIT instead of losing a quarter of
 * the picture. Unknown source size stays FIT until the first video frame arrives.
 */
internal fun resolveAspectMode(mode:Int, sourceAspect:Float, screenAspect:Float):Int{
 if(mode!=ASPECT_MODE_AUTO)return mode.coerceIn(0,2)
 if(sourceAspect<=0f||screenAspect<=0f)return 0
 val ratio=sourceAspect/screenAspect
 if(kotlin.math.abs(ratio-1f)<=ASPECT_MATCH_TOLERANCE)return 0
 val visible=if(ratio>1f)1f/ratio else ratio
 return if(1f-visible<=ASPECT_AUTO_CROP_LIMIT)1 else 0
}

internal fun playerResizeMode(aspect: Int): Int = when (aspect) {
 1 -> AspectRatioFrameLayout.RESIZE_MODE_ZOOM
 2 -> AspectRatioFrameLayout.RESIZE_MODE_FILL
 else -> AspectRatioFrameLayout.RESIZE_MODE_FIT
}

/** Used only for the short retained-frame overlay; live video is handled by [PlayerView]. */
internal fun playbackContentScale(aspect: Int): ContentScale = when (aspect) {
 1 -> ContentScale.Crop
 2 -> ContentScale.FillBounds
 else -> ContentScale.Fit
}

/**
 * Real video resize policy via PlayerView/AspectRatioFrameLayout.
 *
 * ContentFrame's ContentScale only resizes the SurfaceView bounds. On a 16:9 source
 * and a 16:9 screen Fit/Crop/Fill are identity transforms, so the old 1.04x/1.03x
 * overscan hack was not a real picture policy. PlayerView's resizeMode is applied
 * by the render surface itself and therefore behaves correctly for non-16:9 sources.
 *
 * Controls and focus stay owned by Next TV; PlayerView is used as a dumb surface.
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
