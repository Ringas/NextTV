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
import kotlinx.coroutines.delay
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
 * Lab switch for the UHD->UHD handoff, read from `debug.nexttv.uhdhandoff`:
 *  0 = dual slot + release outgoing decoder (the 1.4.28 shape)
 *  1 = release outgoing decoder and reuse the SAME layer in place, hoping the
 *      frozen UHD buffer survives in the hardware plane until the new one paints
 *  2 = keep the outgoing decoder alive (dual), let GRM preempt it
 * Default is 1 because MT5879 only drives one UHD video plane: an extra layer
 * makes the incoming 4K decoder run without ever producing a frame.
 */
internal fun uhdHandoffMode(): Int = sysPropInt("debug.nexttv.uhdhandoff", 1)

/** Read an android system property without pulling in reflection plumbing. */
internal fun sysPropInt(key: String, fallback: Int): Int = runCatching {
 val c = Class.forName("android.os.SystemProperties")
 val get = c.getMethod("get", String::class.java, String::class.java)
 (get.invoke(null, key, fallback.toString()) as? String)?.trim()?.toIntOrNull() ?: fallback
}.getOrDefault(fallback)

/** Dual-slot handoff: wait this long for a first frame before falling back. */
private const val DUAL_HANDOFF_WATCHDOG_MS = 1_600L

/**
 * Video surface host.
 *
 * Default path: one [AspectRatioVideoLayout]. Last buffer stays until the next
 * player attaches (SDR / non-HDR keep-frame).
 *
 * Dual path ([dualHandoff]=true, 4K HLG leave): two alternating slots. The
 * outgoing slot is never re-bound until after the incoming slot has painted;
 * the new player is attached only to the incoming slot. Reveal uses
 * [AspectRatioVideoLayout.setMediaOverlay] so View.bringToFront is not the sole
 * Z-order control (that path previously froze every other zap on TCL).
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
 dualHandoff: Boolean = false,
 /** How long the retained peer may cover the incoming slot before we give up on
  *  the frame and force the incoming layer visible. 4K HEVC on MT5879 needs
  *  ~6 s to first frame (18 MB segments), so the 1.6 s default would drop the
  *  previous 4K picture long before the new one can paint. */
 watchdogMs: Long = DUAL_HANDOFF_WATCHDOG_MS,
 /** Reuse the current slot in place without resetting it (UHD->UHD lab mode 1). */
 inPlaceReuse: Boolean = false,
 onPreviousFrame: (Boolean) -> Unit = {},
) {
 val context = LocalContext.current
 val root = LocalView.current
 val layers = remember(context) {
  arrayOf(
   AspectRatioVideoLayout(context).apply { label = "L0" },
   AspectRatioVideoLayout(context).apply { label = "L1" },
  )
 }
 val layerHost = remember(context) {
  FrameLayout(context).apply {
   setBackgroundColor(Color.BLACK)
   clipChildren = true
   addView(layers[0], FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
   addView(layers[1], FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
   layers[1].visibility = View.GONE
  }
 }
 var activeSlot by remember { mutableIntStateOf(0) }
 var lastGeneration by remember { mutableIntStateOf(-1) }
 var retaining by remember { mutableStateOf(false) }
 var handedOffGen by remember { mutableIntStateOf(-1) }
 var watchdogFiredGen by remember { mutableIntStateOf(-1) }

 // PixelCopy root: prefer the slot that still holds the previous picture.
 DisposableEffect(root, retained, activeSlot, retaining) {
  val prefer = if (retaining) layers[1 - activeSlot] else layers[activeSlot]
  retained.surfaceRoot = prefer
  onDispose { if (retained.surfaceRoot === prefer) retained.surfaceRoot = null }
 }

 val resize = playerResizeMode(aspect, forceSurface)

 // Bind / dual handoff when the tune generation or player changes.
 LaunchedEffect(generation, player, dualHandoff, keepFrame, forceSurface, preferTexture, aspect, sourceAspect, inPlaceReuse) {
  if (generation == lastGeneration) {
   // Same tune: keep the active slot bound if the player instance changed mid-tune.
   val active = layers[activeSlot]
   active.configure(forceSurface, preferTexture, resize, sourceAspect)
   active.attachPlayer(player)
   return@LaunchedEffect
  }
  val useDual = dualHandoff && keepFrame && !preferTexture
  if (useDual) {
   // 连切时 activeSlot 指的那一块可能还没出首帧（buffer 是空的）。保留它等于
   // 把石墨底露出来：实测 20 连切 642 帧里 208 帧全黑、每次 2~3 帧一闪。
   // 因此保留层要选「真正有画面」的那一块，另一块才拿来绑新播放器。
   val flashing = activeSlot
   val peer = 1 - flashing
   val prevSlot = if (layers[flashing].painted || !layers[peer].painted) flashing else peer
   val nextSlot = 1 - prevSlot
   activeSlot = nextSlot
   retaining = true
   val outgoing = layers[prevSlot]
   val incoming = layers[nextSlot]
   // Incoming must stay VISIBLE under the retained peer. Several TV stacks
   // (including TCL 4K HLG) never deliver frames to an INVISIBLE SurfaceView,
   // which made 4K→4K dual handoff look like "the other 4K is always black".
   // Outgoing uses media-overlay so it stays on top until reveal.
   incoming.setMediaOverlay(false)
   incoming.prepareLayer(hideUntilFrame = false)
   incoming.configure(forceSurface, preferTexture, resize, sourceAspect)
   incoming.attachPlayer(player)
   // Outgoing: do not rebind the player — only keep the last buffer composed on top.
   outgoing.showRetained()
   outgoing.setMediaOverlay(true)
   onPreviousFrame(true)
   android.util.Log.w(
    "NextTVSwitch",
    "dual bind gen=$generation out=L$prevSlot in=L$nextSlot player=${System.identityHashCode(player)}",
   )
   SurfaceTrace.set("dual out=$prevSlot in=$nextSlot gen=$generation")
  } else {
   val prevSlot = activeSlot
   retaining = false
   onPreviousFrame(false)
   val idle = layers[1 - prevSlot]
   if (idle.visibility != View.GONE) idle.releaseLayer()
   val active = layers[prevSlot]
   active.setMediaOverlay(false)
   // inPlaceReuse: do NOT touch the layer (no prepareLayer, no alpha/visibility
   // reset) so the frozen UHD buffer stays composed while the new decoder warms
   // up. prepareLayer() calls resetVideoSize() which makes the SurfaceView drop
   // the queued buffer -> graphite card.
   if (!(inPlaceReuse && !retaining && lastGeneration >= 0)) {
    active.prepareLayer(hideUntilFrame = false)
   }
   active.configure(forceSurface, preferTexture, resize, sourceAspect)
   active.attachPlayer(player)
   android.util.Log.w(
    "NextTVSwitch",
    "single bind gen=$generation slot=$prevSlot dual=$dualHandoff keep=$keepFrame player=${System.identityHashCode(player)}",
   )
   SurfaceTrace.set("single a$prevSlot gen=$generation")
  }
  lastGeneration = generation
  handedOffGen = -1
  watchdogFiredGen = -1
 }

 // Reveal incoming and drop outgoing after the first painted frame.
 LaunchedEffect(generation, rendered, retaining, activeSlot) {
  if (!rendered || generation != lastGeneration) return@LaunchedEffect
  if (handedOffGen == generation) return@LaunchedEffect
  val incoming = layers[activeSlot]
  if (retaining) {
   // 交接顺序：先撤旧层，再露新层。
   // 旧层在 bind 时被 setMediaOverlay(true) 提到了新层之上，它一 GONE，
   // 已经画好首帧、一直保持 VISIBLE 的新层就会原样露出来 —— 不需要再动
   // 新层的 Z 序。之前这里是「先 setMediaOverlay(true) 抬新层 → 露新层 →
   // 撤旧层 → setMediaOverlay(false) 放回」，最后那次 Z 序回退会让
   // SurfaceView 重新挂载一次 surface，丢掉刚画上的 buffer：普清换台偶发
   // 的那 1~3 帧「频闪」（实测 12.79 fps 下 382~384 帧全黑、385 帧恢复）
   // 就是这一步造成的。Z 序只在 bind 时设置，reveal 阶段一次都不碰。
   val outgoing = layers[1 - activeSlot]
   outgoing.releaseLayer()
   // 旧层已经 GONE，新层本来就在下面且已画好首帧；这里再 bringToFront 会把
   // SurfaceView 重新挂进 ViewGroup，仍可能丢掉刚合成的 buffer。
   incoming.revealLayer(skipBringToFront = true)
   retaining = false
   onPreviousFrame(false)
   android.util.Log.w("NextTVSwitch", "dual reveal gen=$generation slot=$activeSlot")
  } else {
   incoming.revealLayer()
  }
  if (videoWidth > 0 && videoHeight > 0) incoming.setVideoSize(videoWidth, videoHeight)
  handedOffGen = generation
 }

 // Watchdog: if dual handoff never paints, force the incoming layer visible so
 // we do not stay stuck on the previous channel (direction-key reuse regression).
 LaunchedEffect(generation, dualHandoff, rendered, retaining, watchdogMs) {
  if (!dualHandoff || !retaining || rendered) return@LaunchedEffect
  delay(watchdogMs)
  if (rendered || generation != lastGeneration || watchdogFiredGen == generation) return@LaunchedEffect
  watchdogFiredGen = generation
  val incoming = layers[activeSlot]
  val outgoing = layers[1 - activeSlot]
  // 必须先把 outgoing 层彻底让出来：只把 incoming 抬到 overlay 上、旧层还挂着
  // overlay 的话，MT5879 上两块 video 面同时要 overlay，新面会一直不出帧
  // （2026-12-05 11:01 实测：CGTN 1080 在 4K 之后 6 s 仍是纯黑）。
  runCatching { outgoing.releaseLayer() }
  incoming.prepareLayer(hideUntilFrame = false)
  incoming.configure(forceSurface, preferTexture, resize, sourceAspect)
  incoming.attachPlayer(player)
  incoming.setMediaOverlay(true)
  incoming.revealLayer()
  retaining = false
  onPreviousFrame(false)
  android.util.Log.w("NextTVSwitch", "dual watchdog gen=$generation slot=$activeSlot -> force visible")
 }

 SideEffect {
  // While retaining, the previous slot is a real pixel source.
  if (retaining) onPreviousFrame(true)
 }

 Box(Modifier.fillMaxSize().clipToBounds(), contentAlignment = Alignment.Center) {
  AndroidView(
   factory = { layerHost },
   modifier = Modifier.fillMaxSize().clipToBounds(),
   update = {
    val active = layers[activeSlot]
    active.configure(forceSurface, preferTexture, resize, sourceAspect)
    // Never re-bind the outgoing retained slot from update().
    if (!retaining || rendered) {
     active.attachPlayer(player)
    }
    if (rendered && videoWidth > 0 && videoHeight > 0) {
     active.setVideoSize(videoWidth, videoHeight)
    }
   },
  )
 }
}
