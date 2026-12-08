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
 /** [tuneSerial] of [player]; older means the session is still capturing the
  *  outgoing frame and the player does not belong to this generation yet. */
 playerGeneration: Int = -1,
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
 /** Retained picture still has no successor after both watchdog stages; ask the
  *  session for a route/hop instead of revealing an empty layer. */
 onHandoffTimeout: (Int) -> Unit = {},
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
   // 冷启动就让 L1 常热，而不是 GONE。
   //
   // GONE 的层在重新显示时会销毁并异步重建 SurfaceView 的 Surface；syncHost() 看到
   // holder 无效只能空等 surfaceCreated()，而这个回调在 TCL 上往往早于 attachPlayer
   // 触发，新解码器于是永远拿不到输出面（一帧都不吐）。表现就是「第一次换台卡在上一台」。
   // 常热层：Surface 常驻、复用时零重建，直接有面可用。
   // debug.nexttv.keepvisible=0 可退回旧的 GONE 行为做 A/B。
   if (sysPropInt("debug.nexttv.keepvisible", 0) != 0) layers[1].releaseLayer() else layers[1].visibility = View.GONE
  }
 }
 var activeSlot by remember { mutableIntStateOf(0) }
 var lastGeneration by remember { mutableIntStateOf(-1) }
 var retaining by remember { mutableStateOf(false) }
 var handedOffGen by remember { mutableIntStateOf(-1) }
 var watchdogFiredGen by remember { mutableIntStateOf(-1) }
 /** 观众此刻真正在看着的那一代画面（最近一次成功 reveal 的 tuneSerial）。
  *  只有 frameGen 与它相等的层才允许当「上一台」被保留 —— 这是防止把更早
  *  频道的画面当成本台上一画面的唯一依据。 */
 var paintedGen by remember { mutableIntStateOf(-1) }

 // PixelCopy root: 必须指向「此刻真的在屏、而且是那一代」的那一层。
 // 以前按 activeSlot/retaining 直接猜，猜错就会把更早频道的画面抓成位图兜底
 // （位图会一直盖到新台出画，用户看到的就是别的频道）。
 DisposableEffect(root, retained, activeSlot, retaining, paintedGen) {
  val first = if (retaining) layers[1 - activeSlot] else layers[activeSlot]
  val second = if (retaining) layers[activeSlot] else layers[1 - activeSlot]
  val prefer = when {
   paintedGen >= 0 && first.frameGen == paintedGen -> first
   paintedGen >= 0 && second.frameGen == paintedGen -> second
   else -> null
  }
  retained.surfaceRoot = prefer
  onDispose { if (retained.surfaceRoot === prefer) retained.surfaceRoot = null }
 }

 val resize = playerResizeMode(aspect, forceSurface)

 // Bind / dual handoff when the tune generation or player changes.
 LaunchedEffect(generation, playerGeneration, player, dualHandoff, keepFrame, forceSurface, preferTexture, aspect, sourceAspect, inPlaceReuse) {
  // 会话在换台时先抓旧帧、再建新播放器；这段窗口里 `player` 还是上一台那个
  // 已暂停的实例。把它绑到新层上会把旧画面从保留层偷走（单槽开始前闪黑）。
  // 等 playerGeneration 追上 generation 再绑。
  if (playerGeneration >= 0 && playerGeneration != generation) return@LaunchedEffect
  val useDual = dualHandoff && keepFrame && !preferTexture
  // keepSurfaceHandoff 由 PlaybackSession 在真正 retune 之后才置位，往往晚于这一次
  // composition：generation 没变，但双槽该开了。early-return 会把这一路永久卡在单槽，
  // 单槽 = prepareLayer/resetVideoSize = 旧画面被清，用户看到「先闪黑再出保留帧」。
  // 所以「已经绑过、但还没进双槽」时要继续往下走，把双槽补上。
  if (generation == lastGeneration && !(useDual && !retaining && layers[activeSlot].painted)) {
   // Same tune: keep the active slot bound if the player instance changed mid-tune.
   val active = layers[activeSlot]
   active.configure(forceSurface, preferTexture, resize, sourceAspect)
   // 同一轮换台里换 player（重试/换线路）：这一层屏上可能还压着旧台画面，
   // 清 surface 就等于把它抹黑，所以按保帧意图透传。
   active.attachPlayer(player, keepBuffer = keepFrame)
   return@LaunchedEffect
  }
  // 保留层的合法性只认身份：这一块层屏上的帧必须属于 paintedGen —— 也就是
  // 观众此刻真正在看的那一代。以前只看 painted（「这一层有过一帧」的布尔量），
  // 换台慢/被打断/落台失败时那块层会带着更早频道的画面继续 painted=true，
  // 下一跳就把它当「上一台」保下来 —— 用户看到的正是「切 4K 时保留的是前面
  // 那个非 4K 台」。身份不匹配时宁可不保留（台标卡顶上），也绝不显示别的频道。
  // 还有一条同等重要：**帧不能跨过没出画的那一跳继续存活**。
  //
  // paintedGen 只在真正 reveal 时更新。若某一跳的新台根本没出画（4K 源慢、403、
  // 被自动跳台打断），paintedGen 就落后于 lastGeneration（上一次 bind 的代），
  // 屏上留着的其实是**两台之前**那个频道的画面。这时若还拿它当「上一台」保留，
  // 用户看到的正是「CCTV17 → CCTV16(4K 没出画) → CCTV15 中间又闪回 CCTV17」。
  // 判据：只有「上一跳 bind 的那一代 == 现在正在显示的那一代」才可信。
  val staleFrame = lastGeneration >= 0 && paintedGen != lastGeneration
  if (staleFrame) {
   android.util.Log.w(
    "NextTVSwitch",
    "stale frame dropped gen=$generation painted=$paintedGen last=$lastGeneration -> 台标卡兜底",
   )
  }
  val trustGen = if (staleFrame) -1 else paintedGen
  val retainSlot = retainableSlot(trustGen, layers[0].frameGen, layers[1].frameGen)
  if (useDual && retainSlot < 0) {
   android.util.Log.w(
    "NextTVSwitch",
    "dual no-trust gen=$generation painted=$trustGen l0=${layers[0].frameGen} l1=${layers[1].frameGen} -> 让台标卡兜底，不保留旧帧",
   )
   SurfaceTrace.set("dual-notrust gen=$generation")
  }
  if (useDual && retainSlot >= 0) {
   val prevSlot = retainSlot
   val nextSlot = 1 - prevSlot
   activeSlot = nextSlot
   retaining = true
   val outgoing = layers[prevSlot]
   val incoming = layers[nextSlot]
   // Z 序默认**一律不动**。
   //
   // 改 setZOrderMediaOverlay 会让这块 SurfaceView 的 SurfaceControl 重新挂载，
   // 冻结帧随之丢失：实测第二跳（保留层是 L1）过渡三帧全黑（mean 2.4），而第一跳
   // （保留层是 L0）正常 —— 差别只在 outgoing 恰好是哪一块。层「常热 + 背景透明」
   // 之后不再需要 Z 序：无 buffer 的层什么都不画，有画面的那块自然透出来／盖住。
   // `debug.nexttv.mediaoverlay=1` 可回退到原来的 mediaOverlay 行为做 A/B。
   val useMediaOverlay = sysPropInt("debug.nexttv.mediaoverlay", 0) != 0
   if (useMediaOverlay) incoming.setMediaOverlay(false)
   // 层序默认也不动（同理：moveLayerTo 是 removeView+addView，会销毁 Surface）。
   // `debug.nexttv.raiseref=1` 可回退做 A/B。
   if (sysPropInt("debug.nexttv.raiseref", 0) != 0) incoming.sendToBack()
   incoming.prepareLayer(hideUntilFrame = false)
   incoming.configure(forceSurface, preferTexture, resize, sourceAspect)
   incoming.attachPlayer(player)
   // Pin the buffer as soon as the extractor reports the format, not only after
   // the first frame: resizing the holder during decode made the first frames
   // use a layout-sized buffer and glitch afterwards.
   if (videoWidth > 0 && videoHeight > 0) incoming.setVideoSize(videoWidth, videoHeight)
   // Outgoing: do not rebind the player — only keep the last buffer composed.
   outgoing.showRetained()
   if (useMediaOverlay) outgoing.setMediaOverlay(true)
   onPreviousFrame(true)
   android.util.Log.w(
    "NextTVSwitch",
    "dual bind gen=$generation out=L$prevSlot(fg=${outgoing.frameGen}) in=L$nextSlot(fg=${incoming.frameGen}) painted=$paintedGen player=${System.identityHashCode(player)}",
   )
   SurfaceTrace.set("dual out=$prevSlot in=$nextSlot gen=$generation")
  } else {
   val prevSlot = activeSlot
   retaining = false
   onPreviousFrame(false)
   val idle = layers[1 - prevSlot]
   if (idle.visibility != View.GONE) idle.releaseLayer()
   val active = layers[prevSlot]
   if (sysPropInt("debug.nexttv.mediaoverlay", 0) != 0) active.setMediaOverlay(false)
   // 单槽保帧（SDR↔SDR 同分辨率类，行业惯用法）：不碰 layer，让暂停的旧播放器
   // 最后一帧留在 Surface buffer 上，新播放器 attach 到同一层，首帧顶上即换台完成。
   // prepareLayer() 里的 resetVideoSize() 会让 SurfaceView 丢掉这帧 buffer —— 那正是
   // r26 之前单槽被改成全双槽的原因，但双槽只为跨类/跨 HDR needed；同类中是误伤。
   // 冷启动（lastGeneration<0）没有旧帧可保，仍要 prepareLayer 初始化。
   // inPlaceReuse（UHD→UHD 就地复用）同样不碰 layer，让冻结的 UHD buffer 留到出画。
   // 单槽保帧同样要过身份校验：这块层屏上的帧必须就是观众正在看的那一代，
   // 否则 prepareLayer 把陈旧的别的频道画面清掉，交给台标卡兜底。
   val singleSlotRetain=keepFrame&&!useDual&&trustGen>=0&&layers[prevSlot].frameGen==trustGen
   if (!(inPlaceReuse && !retaining && lastGeneration >= 0) && !singleSlotRetain) {
    active.prepareLayer(hideUntilFrame = false)
   }
   active.configure(forceSurface, preferTexture, resize, sourceAspect)
   // 单槽保帧的核心：这一层屏上就是上一台的画面，attach 新 player 时**不能**
   // clearVideoSurfaceView —— 一清，SurfaceFlinger 立刻丢掉最后一帧，
   // 新台首帧要 1 s 后才来，中间就是用户看到的「所有层级换台都黑 1 秒」。
   active.attachPlayer(player, keepBuffer = singleSlotRetain)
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
   // 先让新层在层级上盖到旧层之上（它已经画好首帧），等两帧确认新画面在屏，
   // 再撤旧层。原来的「先撤旧层再露新层」中间有 1~2 帧两头都不在屏，观感是
   // 「保留帧在新台出现前闪一下黑」。
   // r28：交接不再动 Z 序。bringToFront 会让 SurfaceView 重新挂载 surface，
   // 丢掉刚合成的首帧 buffer，表现为「保留帧在新台出现前闪一下黑」。
   // 双槽里新层本就在下面且已画好首帧；这里只揭可见性，不改层级顺序。
   val outgoing = layers[1 - activeSlot]
   incoming.revealLayer(skipBringToFront = true, gen = generation)
   // 这一代现在才是「观众在看的画面」。保留层校验、PixelCopy 取源都以它为准。
   paintedGen = generation
   withFrameNanos {}
   withFrameNanos {}
   outgoing.releaseLayer()
   retaining = false
   onPreviousFrame(false)
   android.util.Log.w("NextTVSwitch", "dual reveal gen=$generation slot=$activeSlot")
  } else {
   incoming.revealLayer(gen = generation)
   paintedGen = generation
  }
  if (videoWidth > 0 && videoHeight > 0) incoming.setVideoSize(videoWidth, videoHeight)
  handedOffGen = generation
 }

 // Watchdog: if dual handoff never paints, do not stay stuck on the previous
 // channel. But do NOT trade a stuck frame for a black frame.
 //
 // r34 之前这里是一次性「撤旧层 + force visible」：旧层的保留画面被撤掉，新层
 // 还没有 buffer，中间必然是一段纯黑（手机实测 dual watchdog 后 0.3–1.0 s 全黑），
 // 也就是用户描述的第 1 类闪黑「先闪黑、再出保留帧」。
 //
 // 现在改成两段：
 //  - 第一段（1×watchdogMs）：只把新层重新 sync 一次（configure/attachPlayer 都
 //    是幂等的，不动 layer/缓冲），旧层及其 media-overlay 原样不动 —— 观众继续
 //    看上一台，画面不断。
 //  - 第二段（再 1×watchdogMs）：仍不出画也不撤旧层，交给会话层换线路/跳台。
 LaunchedEffect(generation, dualHandoff, rendered, retaining, watchdogMs) {
  if (!dualHandoff || !retaining || rendered) return@LaunchedEffect
  repeat(2) { stage ->
   delay(watchdogMs)
   if (rendered || generation != lastGeneration || !retaining) return@LaunchedEffect
   if (stage == 0) {
    // 第一段：只重同步新层，旧画面（含 media-overlay）保持不动，绝不出现黑场。
    // 不能 releaseLayer()/prepareLayer()：那会把正在起播的 4K 解码器从输出面上
    // 解绑并清空缓冲，一个马上要出首帧的播放器被重新挂载后往往再也不出帧。
    // configure 与 attachPlayer 都是幂等的：host 已绑好时它们只做检查。
    runCatching {
     val incoming = layers[activeSlot]
     incoming.configure(forceSurface, preferTexture, resize, sourceAspect)
     incoming.attachPlayer(player)
    }
    watchdogFiredGen = generation
    android.util.Log.w("NextTVSwitch", "dual watchdog gen=$generation slot=$activeSlot -> stage1 resync (keep retained)")
   } else {
    // 第二段：仍不出画。旧层绝不撤——撤掉保留帧只会换来一张纯黑。把「这一跳
    // 不行了」交给会话层去换线路/跳台；新 generation 到来时 bind 会自然接替。
    onHandoffTimeout(generation)
    android.util.Log.w("NextTVSwitch", "dual watchdog gen=$generation slot=$activeSlot -> stage2 timeout (keep retained)")
    return@LaunchedEffect
   }
  }
 }

 Box(Modifier.fillMaxSize().clipToBounds(), contentAlignment = Alignment.Center) {
  AndroidView(
   factory = { layerHost },
   modifier = Modifier.fillMaxSize().clipToBounds(),
   update = {
    val active = layers[activeSlot]
    active.configure(forceSurface, preferTexture, resize, sourceAspect)
    // Never re-bind the outgoing retained slot from update(), and never bind a
    // player from an older tune generation.
    //
    // 还必须等这一代在 bind LaunchedEffect 里处理完（generation == lastGeneration）。
    // 否则会有一个致命的竞态：换台那一帧 generation 已经变了，但 retaining 还是
    // 上一次的 false、rendered 还是上一台的 true，于是 activeSlot 指的正是**保留层**，
    // 这里就把新播放器绑到保留层上 —— 它唯一的冻结帧被新播放器的空输出顶掉，
    // 屏上直接变黑，随后 bind 又把这一层 release 掉。用户看到的「17→16→15 中间
    // 换成黑/串台」就是这个顺序。bind 之前一律不在这里补绑。
    if (
     generation == lastGeneration &&
     (!retaining || rendered) &&
     (playerGeneration < 0 || playerGeneration == generation)
    ) {
     active.attachPlayer(player)
    }
    if (videoWidth > 0 && videoHeight > 0) {
     active.setVideoSize(videoWidth, videoHeight)
    }
   },
  )
 }
}
