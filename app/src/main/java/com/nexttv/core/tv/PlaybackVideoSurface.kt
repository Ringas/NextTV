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
import kotlinx.coroutines.delay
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
 preferTexture: Boolean = false,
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
 var revealedGeneration by remember { mutableIntStateOf(-1) }

 LaunchedEffect(generation, keepFrame, player) {
  // A burst retarget hands a new media source to the *same* ExoPlayer. Its layer
  // already holds the last frame, so keep it instead of alternating to the other
  // surface: swapping would detach the playing surface and re-create the very
  // hand-off (and black gap) this retarget exists to avoid.
  if (player === activePlayer) {
   revealedGeneration = generation
   return@LaunchedEffect
  }
  val plan = surfacePlan(keepFrame, activeIndex, activeHasFrame, previousIndex)
  activeHasFrame = false
  revealedGeneration = -1
  if (plan.detachAll) {
   // Single-layer path (emulator / keep-frame off): both layers forget their
   // player and go GONE, then layer 0 is reused. Releasing only the peer left
   // the new player attached to a GONE layer after a retain session.
   previousIndex = -1
   previousPlayer?.let { if (it !== activePlayer) it.release() }
   previousPlayer = null
   layers.forEach { it.releaseLayer() }
   activeIndex = plan.activeIndex
  } else {
   // The layer that stays on screen already held the previous picture before this
   // zap: the outgoing tune failed or is still pending, so `previousIndex` is the
   // retained layer and its player must survive. Releasing it here detached the
   // surface and produced the black flash that preceded every slow channel.
   val keepRetainedPlayer = previousIndex >= 0 && plan.previousIndex == previousIndex && previousIndex != activeIndex
   if (keepRetainedPlayer) {
    if (activePlayer != null && activePlayer !== player && activePlayer !== previousPlayer) activePlayer?.release()
   } else {
    previousPlayer?.let { if (it !== activePlayer && it !== player) it.release() }
    previousPlayer = activePlayer
   }
   previousIndex = plan.previousIndex
   activeIndex = plan.activeIndex
  }
  if (activeIndex in layers.indices) layers[activeIndex].resetVideoSize()
  activePlayer = player
 }

 // Bind on player identity as well as generation. tuneSerial changes before the
 // new ExoPlayer instance exists, so a generation-only effect can attach the
 // old player to the new layer and never correct itself when the new player
 // arrives. This second effect runs again on that arrival.
 LaunchedEffect(generation, player) {
  activePlayer = player

  // Never hide the new layer. An INVISIBLE TextureView/SurfaceView never reports
  // a first frame, so hiding it until it renders is a deadlock: entering 4K
  // (bitmap retain) or leaving 4K (surface retain) both froze on the old picture
  // until the app was restarted. The retained layer is kept on top by z-order
  // instead, which hides the empty new surface just as well but lets it render.
  val previous = previousIndex
  if (previous >= 0 && previous != activeIndex) {
   layers[previous].showRetained()
   layers[previous].bringToFront()
  }
  layers[activeIndex].prepareLayer(hideUntilFrame = false)
  layers[activeIndex].resetVideoSize()
  // Host policy first, attach second: attaching before the TextureView/SurfaceView
  // decision forced a mid-stream host swap on every tune.
  layers[activeIndex].configure(forceSurface, preferTexture, playerResizeMode(aspect, forceSurface), sourceAspect)
  layers[activeIndex].attachPlayer(player)
 }

 // Only the new player's own first-frame callback may drop the previous
 // layer. `rendered` is engine-wide and can still be true from the old
 // channel; using it here released the retained layer before the new player
 // had drawn, exposing a stale buffer from an earlier use of the active layer.
 // `rendered` is a key: a fast 720p channel can paint before this effect has
 // re-attached its listener, and a missed callback used to leave the retained
 // layer on screen forever (the new channel played behind a frozen picture).
 LaunchedEffect(activePlayer, activeIndex, generation, rendered) {
  val target = activePlayer ?: return@LaunchedEffect

  val firstFrame = CompletableDeferred<Unit>()
  val listener = object : Player.Listener {
   override fun onRenderedFirstFrame() {
    // A late callback from the outgoing player must not reveal the new layer.
    if (target !== activePlayer) return
    activeHasFrame = true
    if (!firstFrame.isCompleted) firstFrame.complete(Unit)
   }
  }
  target.addListener(listener)
  // The session already knows this generation painted; the listener above only
  // covers callbacks that arrive later.
  if (rendered && target === activePlayer) firstFrame.complete(Unit)
  try {
   val gotFrame = withTimeoutOrNull(30_000) { firstFrame.await() } != null
   if (gotFrame && target === activePlayer) {
    // First frame really exists in the new layer. Reveal it, then give the
    // hardware composer several frames to promote the new buffer before the
    // retained layer is removed. Two frames was not enough on TCL Android 11
    // where the previous surface could disappear one beat early.
    revealedGeneration = generation

    layers[activeIndex].revealLayer()
    // Drop the retained layer from here instead of relying on a second effect:
    // that effect is keyed on `revealedGeneration`, and on an idle player page
    // the recomposition that should restart it does not always arrive, which
    // left a paused ExoPlayer plus its decoder alive until the *next* zap.
    val previous = previousIndex
    if (previous >= 0 && previous != activeIndex) {
     // Let the composer promote the new buffer first (TCL Android 11 dropped the
     // old surface one beat early with two frames); a plain delay is used so it
     // never depends on frame production.
     delay(180)
     if (previousIndex == previous && revealedGeneration == generation) {
      layers[previous].releaseLayer()
      previousIndex = -1
      previousPlayer?.let { if (it !== target) it.release() }
      previousPlayer = null
     }
    }
   }
   // Timeout deliberately keeps the old layer. The session watchdog will
   // retune; a long hold is better than flashing a stale/empty buffer.
  } finally {
   target.removeListener(listener)
  }
 }

 LaunchedEffect(keepFrame) {
  // Turns off mid-session when 4K software decode makes retain unsafe. Whatever
  // was playing may still sit on layer 1; move it to layer 0 instead of hiding
  // the only surface that holds the picture (that was a sustained black screen).
  if (!keepFrame && (activeIndex != 0 || previousIndex >= 0)) {
   val current = activePlayer
   layers.forEach { it.releaseLayer() }
   activeIndex = 0
   previousIndex = -1
   previousPlayer?.let { if (it !== current) it.release() }
   previousPlayer = null
   revealedGeneration = -1
   activeHasFrame = false
   if (current != null) {
    layers[0].prepareLayer(hideUntilFrame = false)
    layers[0].resetVideoSize()
    layers[0].configure(forceSurface, preferTexture, playerResizeMode(aspect, forceSurface), sourceAspect)
    layers[0].attachPlayer(current)
   }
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
    // Order matters: keep the retained layer on top and fully configured
    // before the new layer is touched. On TCL the hardware composer can
    // flash black if an empty active surface is composited even briefly
    // above (or instead of) the previous frame.
    val previous = previousIndex
    if (previous >= 0 && previous < layers.size && previous != activeIndex) {
     val retainedLayer = layers[previous]
     retainedLayer.showRetained()
     if (revealedGeneration != generation) retainedLayer.bringToFront()
    }
    layers.forEachIndexed { index, target ->
     when {
      index == activeIndex -> {
       // Always visible: the retained layer above is what hides an empty buffer.
       if (revealedGeneration == generation) target.revealLayer() else target.prepareLayer(hideUntilFrame = false)
       target.configure(forceSurface, preferTexture, playerResizeMode(aspect, forceSurface), sourceAspect)
       target.attachPlayer(activePlayer)
       if (rendered) target.setVideoSize(videoWidth, videoHeight)
      }
      index == previous -> Unit // already handled above
      else -> target.releaseLayer()
     }
    }
   },
  )
 }
}
