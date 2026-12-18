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
import androidx.compose.runtime.LaunchedEffect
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
 * A103：把"视频层自愈"接到播放会话上的一根线。
 *
 * 会话只负责判断"4K 塌了"，真正的重建动作必须在持有 SurfaceView 的这一层做，
 * 而且三档代价从低到高，都不产生任何上游请求。[recover] 返回一行可直接进日志
 * 的说明。
 */
internal class VideoPlaneBridge {
 var recover: ((tier: Int) -> String)? = null
 /**
  * 4K「有声无画」的像素回读入口。费用不低（会打断厂商 overlay），
  * 所以只由 [PlaybackSession] 的 UhdBlankGuard 在怀疑时调用一次。
  */
 var probeBlank: ((done: (blank: Boolean) -> Unit) -> Unit)? = null

 fun recoverPlane(tier: Int): String = recover?.invoke(tier) ?: "no-host"

 fun probeVideoBlank(done: (blank: Boolean) -> Unit) {
  val probe = probeBlank
  if (probe == null) done(false) else probe(done)
 }
}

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

/** Content scale for still images drawn over the video frame; live video is handled by [AspectRatioVideoLayout]. */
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
 * Two alternating SurfaceViews hand a player over between channels. The
 * "keep last picture" switch has been removed, so the plan below always takes
 * the single-layer path: both layers detach and layer 0 is reused, which means
 * a zap goes through black and the new channel paints as soon as it can.
 */
@Composable internal fun PlaybackVideoSurface(
 player: Player,
 aspect: Int,
 sourceAspect: Float,
 generation: Int,
 rendered: Boolean,
 videoWidth: Int = 0,
 videoHeight: Int = 0,
 videoFrameRate: Float = 0f,
 forceSurface: Boolean = false,
 preferTexture: Boolean = false,
 /** A103：已确认的超高清尺寸，attach 之前就钉住 holder。 */
 pinSize: Pair<Int, Int>? = null,
 bridge: VideoPlaneBridge? = null,
) {
 val context = LocalContext.current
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

 LaunchedEffect(generation, player) {
  // A burst retarget hands a new media source to the *same* ExoPlayer. Its layer
  // already holds the last frame, so keep it instead of alternating to the other
  // surface: swapping would detach the playing surface and re-create the very
  // hand-off (and black gap) this retarget exists to avoid.
  if (player === activePlayer) {
   revealedGeneration = generation
   return@LaunchedEffect
  }
  val plan = surfacePlan(false, activeIndex, activeHasFrame, previousIndex)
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
  if (activeIndex in layers.indices) layers[activeIndex].resetVideoSize(if (forceSurface) pinSize else null)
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
  layers[activeIndex].resetVideoSize(if (forceSurface) pinSize else null)
  // Host policy first, attach second: attaching before the TextureView/SurfaceView
  // decision forced a mid-stream host swap on every tune.
  layers[activeIndex].configure(forceSurface, preferTexture, playerResizeMode(aspect, forceSurface), sourceAspect, pin = pinSize)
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
    // A101：不再在播放路径上回读像素。
    // 1.4.60 是没有这一步的：PixelCopy 要从硬件视频层把像素拷回 CPU，TCL 的
    // 视频层一旦被这样读一次就会退出厂商 overlay（日志里能对上
    // `Wrapper_Video_MISVP_Close` + `GRM ReleaseAllResource`），之后解码器只交
    // 10 fps 的帧、渲染端成串丢帧——卡顿和音画不同步都从这里来。这是每次换台
    // 都付的代价，所以不分分辨率一起被拖累。假出画改由首帧事件的其它证据兜底。
   }
   // Timeout deliberately keeps the old layer. The session watchdog will
   // retune; a long hold is better than flashing a stale/empty buffer.
  } finally {
   target.removeListener(listener)
  }
 }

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
       target.configure(forceSurface, preferTexture, playerResizeMode(aspect, forceSurface), sourceAspect, pin = pinSize)
       target.setFrameRateHint(videoFrameRate)
       target.attachPlayer(activePlayer)
       if (rendered) target.setVideoSize(videoWidth, videoHeight)
       // A103：把这一层的自愈能力交给会话，三档代价递增、全部本地动作。
       bridge?.recover = { tier ->
        // 自愈只对硬件 4K 通路有意义。模拟器/软解走 TextureView，重绑 SurfaceView
        // 会把画面切到一个 GONE 的宿主上，等于把好画面弄黑。
        if (!forceSurface) "skip texture-host"
        else {
         val pin = when {
          pinSize != null -> pinSize
          videoWidth > 0 && videoHeight > 0 -> videoWidth to videoHeight
          else -> null
         }
         val ok = when (tier) {
          1 -> target.rePinSize(pin)
          2 -> target.reBindSurface(activePlayer)
          else -> target.rebuildSurface(activePlayer)
         }
         "tier=$tier ok=$ok pin=${pin?.let { "${it.first}x${it.second}" } ?: "none"}"
        }
       }
       // 4K「有声无画」回读：只在会话判定可疑时被调一次，正常播放不触发。
       bridge?.probeBlank = { done -> target.probeBlank(done) }
      }
      index == previous -> Unit // already handled above
      else -> target.releaseLayer()
     }
    }
   },
  )
 }
}
