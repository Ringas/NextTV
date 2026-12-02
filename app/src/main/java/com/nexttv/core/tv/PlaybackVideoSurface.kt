// SPDX-License-Identifier: GPL-3.0-only
@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
package com.nexttv.core.tv

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.Player
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import android.graphics.Color
import android.view.View
import android.widget.FrameLayout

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

internal fun playerResizeMode(aspect: Int, forceSurface: Boolean = false): Int = when (aspect.coerceIn(0,ASPECT_MAX)) {
 ASPECT_ORIGINAL -> AspectRatioVideoLayout.RESIZE_FIT
 // A codec SurfaceView cannot stretch. For UHD use crop instead of TextureView,
 // otherwise every 4K frame pays a GPU copy just to fill the frame.
 ASPECT_FILL -> if (forceSurface) AspectRatioVideoLayout.RESIZE_ZOOM else AspectRatioVideoLayout.RESIZE_FILL
 else -> AspectRatioVideoLayout.RESIZE_ZOOM
}

/** Used only for the short retained-frame overlay; live video is handled by [AspectRatioVideoLayout]. */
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
 androidx.compose.foundation.layout.BoxWithConstraints(
  Modifier.fillMaxSize().background(androidx.compose.ui.graphics.Color.Black),
  contentAlignment = Alignment.Center,
 ) {
  val frameWidth = if (frameAspect > 0f) minOf(maxWidth, maxHeight * frameAspect) else maxWidth
  val frameHeight = if (frameAspect > 0f) frameWidth / frameAspect else maxHeight
  Box(
   Modifier.width(frameWidth).height(frameHeight).clipToBounds(),
   content = content,
  )
  // SurfaceView lives in its own layer and is not clipped by the frame above.
  // Cover the overflow outside the target frame with explicit black masks.
  if (frameWidth < maxWidth) {
   val side = (maxWidth - frameWidth) / 2
   Box(Modifier.width(side).fillMaxHeight().align(Alignment.CenterStart).background(androidx.compose.ui.graphics.Color.Black))
   Box(Modifier.width(side).fillMaxHeight().align(Alignment.CenterEnd).background(androidx.compose.ui.graphics.Color.Black))
  }
  if (frameHeight < maxHeight) {
   val band = (maxHeight - frameHeight) / 2
   Box(Modifier.fillMaxWidth().height(band).align(Alignment.TopCenter).background(androidx.compose.ui.graphics.Color.Black))
   Box(Modifier.fillMaxWidth().height(band).align(Alignment.BottomCenter).background(androidx.compose.ui.graphics.Color.Black))
  }
 }
}

/**
 * Two alternating SurfaceViews keep the previous channel's last decoded frame
 * on screen while the next player starts.
 *
 * PixelCopy cannot read TCL's 4K HLG layer (it returns pure black), so the old
 * *surface* itself is the retained frame. The new player is attached to the
 * other layer; the old layer stays composed above it until the new layer has
 * rendered its first frame.
 *
 * When 换台保留画面 is off the active layer is reused and the player detaches
 * from it, so a switch goes through black immediately as requested.
 */
@Composable internal fun PlaybackVideoSurface(
 player: Player,
 aspect: Int,
 sourceAspect: Float,
 retained: RetainedVideoFrame,
 generation: Int,
 keepFrame: Boolean,
 rendered: Boolean,
 videoWidth: Int = 0,
 videoHeight: Int = 0,
 forceSurface: Boolean = false,
 onPreviousFrame: (Boolean) -> Unit = {},
) {
 val context = LocalContext.current
 val root = LocalView.current
 val layers = remember(context) { listOf(AspectRatioVideoLayout(context), AspectRatioVideoLayout(context)) }
 // Both SurfaceViews must be siblings in ONE AndroidView. A bringToFront() on
 // a view only reorders it inside its own parent; two separate AndroidView
 // wrappers therefore cannot change the window order of the two SurfaceViews.
 // Keeping both layers in this FrameLayout is what makes the hand-off real.
 val layerHost = remember(context) {
  FrameLayout(context).apply {
   setBackgroundColor(Color.BLACK)
   clipChildren = true
   layers.forEach { layer ->
    addView(layer, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
   }
  }
 }
 var activeIndex by remember { mutableIntStateOf(0) }
 var previousIndex by remember { mutableIntStateOf(-1) }
 var activePlayer by remember { mutableStateOf<Player?>(null) }
 var previousPlayer by remember { mutableStateOf<Player?>(null) }
 var activeHasFrame by remember { mutableStateOf(false) }

 LaunchedEffect(generation) {
  val hadFrame = activeHasFrame
  activeHasFrame = false
  if (keepFrame && hadFrame) {
   // Keep the layer that really showed a frame; start the new player on the
   // other layer so the old buffer is never detached or resized.
   previousIndex = activeIndex
   previousPlayer = activePlayer
   activeIndex = 1 - activeIndex
  } else if (!keepFrame) {
   previousIndex = -1
   previousPlayer = null
  }
  activePlayer = player
 }

 // Bind on player identity as well as generation. tuneSerial changes before the
 // new ExoPlayer instance exists, so a generation-only effect can attach the
 // old player to the new layer and never correct itself when the new player
 // arrives. This second effect runs again on that arrival.
 LaunchedEffect(generation, player) {
  activePlayer = player
  layers[activeIndex].setLayerVisible(true)
  layers[activeIndex].resetVideoSize()
  layers[activeIndex].attachPlayer(player)
  if (previousIndex < 0) layers[activeIndex].bringToFront()
 }

 fun releasePrevious(){
  val previous = previousIndex
  if (previous < 0 || previous == activeIndex) return
  // Do this directly on the View tree. Waiting for the next Compose
  // recomposition left the old SurfaceView window on screen for seconds when
  // the main thread was busy with preloading.
  layers[previous].setLayerVisible(false)
  layers[activeIndex].setLayerVisible(true)
  layers[activeIndex].bringToFront()
  previousIndex = -1
  previousPlayer = null
 }

 // Only the new player's own first-frame callback may drop the previous
 // layer. `rendered` is engine-wide and can still be true from the old
 // channel; using it here released the retained layer before the new player
 // had drawn, exposing a stale buffer from an earlier use of the active layer.
 LaunchedEffect(activePlayer, activeIndex, generation, previousIndex) {
  val previous = previousIndex
  val target = activePlayer
  if (previous < 0 || previous == activeIndex || target == null) return@LaunchedEffect
  val firstFrame = CompletableDeferred<Unit>()
  val listener = object : Player.Listener {
   override fun onRenderedFirstFrame() {
    activeHasFrame = true
    if (!firstFrame.isCompleted) firstFrame.complete(Unit)
   }
  }
  target.addListener(listener)
  try {
   withTimeoutOrNull(30_000) { firstFrame.await() }
   // Timeout deliberately keeps the old layer. The session watchdog will
   // retune; dropping to a stale buffer is worse than a longer hold.
   if (firstFrame.isCompleted) {
    withFrameNanos {}
    withFrameNanos {}
    releasePrevious()
   }
  } finally {
   target.removeListener(listener)
  }
 }

 LaunchedEffect(keepFrame) {
  if (!keepFrame) {
   previousIndex = -1
   previousPlayer = null
  }
 }

 DisposableEffect(root, retained, activeIndex) {
  retained.surfaceRoot = layers[activeIndex]
  onDispose {
   if (retained.surfaceRoot === layers[activeIndex]) retained.surfaceRoot = null
  }
 }

 SideEffect { onPreviousFrame(previousIndex >= 0) }

 Box(Modifier.fillMaxSize().clipToBounds(), contentAlignment = Alignment.Center) {
  AndroidView(
   factory = { layerHost },
   modifier = Modifier.fillMaxSize().clipToBounds(),
   update = {
    // Visibility is part of the hand-off, not only an optimisation. Once the
    // previous layer is dropped, making it GONE removes its SurfaceView window
    // even if the window compositor ignored the sibling reorder. That is the
    // difference between "previousSurface=false" and the old 4K frame still
    // being visible on screen.
    layers.forEachIndexed { index, target ->
     when {
      index == activeIndex -> {
       target.setLayerVisible(true)
       target.attachPlayer(activePlayer)
       target.forceSurface = forceSurface
       target.resizeMode = playerResizeMode(aspect, forceSurface)
       target.videoAspect = sourceAspect
       if (rendered) target.setVideoSize(videoWidth, videoHeight)
       if (previousIndex < 0) target.bringToFront()
      }
      index == previousIndex -> {
       // Do not touch player, aspect or buffer size: this SurfaceView is the
       // retained frame and any reattach can clear it.
       target.setLayerVisible(true)
       target.bringToFront()
      }
      else -> {
       // Keep the old player/surface attached. Detaching here clears the buffer
       // and forces a surface recreation when this layer is reused.
       target.setLayerVisible(false)
      }
     }
    }
    // Bring the active layer to the front once the previous one is gone. The
    // explicit call also covers recompositions where no player property changed.
    if (previousIndex < 0) layers[activeIndex].bringToFront()
   },
  )
 }
}
