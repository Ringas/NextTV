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
 deferAttach: Boolean = false,
 onPreviousFrame: (Boolean) -> Unit = {},
) {
 val context = LocalContext.current
 val root = LocalView.current
 // 真实 SurfaceView 窗口做离屏解码目标：MT5879 的 OMX 解码器只认
 // SurfaceControl 支撑的 BufferQueue，SurfaceTexture / ImageReader 都会在
 // nativeWindowConnect 阶段被拒（-22 / DECODER_INIT_FAILED）。它只有 16x16 且
 // 加在大画面层下面，被大画面自身缓存的上一帧完全遮住，用户看不见。
 val offsetView = remember(context) {
  android.view.SurfaceView(context).apply {
   setZOrderMediaOverlay(false)
   holder.setFixedSize(640, 360)
  }
 }
 val layer = remember(context) { AspectRatioVideoLayout(context).apply { label = "L0" } }
 // 同一个 gen 只绑一次离屏面：重复 setVideoSurface 会让 ExoPlayer 拆掉刚连上的
 // 解码器再重连，第二次 nativeWindowConnect 直接报 already connected -22。
 var deferGen by remember { mutableIntStateOf(-1) }
 val layerHost = remember(context) {
  FrameLayout(context).apply {
   setBackgroundColor(Color.BLACK)
   clipChildren = true
   addView(offsetView, FrameLayout.LayoutParams(16, 16, android.view.Gravity.TOP or android.view.Gravity.START))
   addView(layer, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
  }
 }

 // One surface for every tune. Hiding it (GONE) and showing it again makes the
 // platform destroy and re-create the Surface, and on x86/TCL stacks the new
 // player then never paints while the peer keeps the previous buffer composed
 // on top - the "every other zap stays on the old channel" regression. A single
 // surface that is never detached also keeps its last buffer, which is exactly
 // the keep-previous-picture behaviour we want, for every resolution (4K
 // included: PixelCopy reads black there, the surface does not).
 DisposableEffect(root, retained) {
  retained.surfaceRoot = layer
  onDispose { if (retained.surfaceRoot === layer) retained.surfaceRoot = null }
 }

 // HDR 换出（HLG → SDR）时旧画面只剩这一块可见 surface 上的最后一帧缓冲。
 // 新 player 一旦 attach 上来，缓冲队列重连 + dataspace 变更会把它清掉，旧画面就没了。
 // 所以这段先让新 player 在离屏 surface 上解出首帧，期间可见层一次都不碰；
 // 拿到首帧后再接管（此时只丢一帧交接空窗，而不是 1 秒空白）。
 LaunchedEffect(generation, player, forceSurface, preferTexture, aspect, sourceAspect, deferAttach, rendered) {
  if (deferAttach && player != null && !rendered) {
   if (deferGen == generation) return@LaunchedEffect
   val surface = withTimeoutOrNull(700) {
    while (!offsetView.holder.surface.isValid) delay(20)
    offsetView.holder.surface
   }
   if (surface == null) {
    android.util.Log.w("NextTVSwitch", "defer skip gen=$generation no-offscreen-surface")
   } else {
    val ok = runCatching { player.setVideoSurface(surface) }.isSuccess
    deferGen = generation
    android.util.Log.w("NextTVSwitch", "defer attach gen=$generation ok=$ok size=surfaceview keepOld=true")
    SurfaceTrace.set("defer a0 p1 gen=$generation")
    return@LaunchedEffect
   }
  }
  if (deferAttach) {
   runCatching { player?.setVideoSurface(null) }
   android.util.Log.w("NextTVSwitch", "defer handoff gen=$generation -> visible")
  }
  SurfaceTrace.set("single a0 p-1 gen=$generation reatt=${player !== null}")
  android.util.Log.w("NextTVSwitch", "attach visible gen=$generation defer=$deferAttach rendered=$rendered player=${player!=null}")
  layer.prepareLayer(hideUntilFrame = false)
  layer.configure(forceSurface, preferTexture, playerResizeMode(aspect, forceSurface), sourceAspect)
  layer.attachPlayer(player)
 }

 // Keep the retained overlay honest: there is no second layer any more, so the
 // player page must never treat "previous surface" as a source of pixels.
 SideEffect { onPreviousFrame(false) }

 Box(Modifier.fillMaxSize().clipToBounds(), contentAlignment = Alignment.Center) {
  AndroidView(
   factory = { layerHost },
   modifier = Modifier.fillMaxSize().clipToBounds(),
   update = {
    if (deferAttach && !rendered) return@AndroidView
    layer.configure(forceSurface, preferTexture, playerResizeMode(aspect, forceSurface), sourceAspect)
    layer.attachPlayer(player)
    if (rendered) layer.setVideoSize(videoWidth, videoHeight)
   },
  )
 }
}
