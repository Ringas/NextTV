// SPDX-License-Identifier: GPL-3.0-only
package com.nexttv.core.tv

import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.TextureView
import android.util.Log
import android.view.View
import android.widget.FrameLayout
import androidx.media3.common.Player
import kotlin.math.roundToInt

/**
 * Two video hosts in one frame.
 *
 * SurfaceView owns a separate composition layer, so a 48-200 ms Compose layout
 * spike in the channel rail or EPG no longer drops video frames. The trade-off
 * is that SurfaceView cannot stretch a 4:3 source to a 16:9 window, so 填充
 * keeps the old TextureView path (identity transform = stretch). All other
 * modes use SurfaceView sized to the source video and cropped by the frame's
 * black masks.
 *
 * The holder's buffer is pinned to the decoded width/height. HS/HLG 4K streams
 * on TCL otherwise allocate a 1920x1080 buffer and let the composer stretch it,
 * which makes Media3's 3840x2160 content crop disagree with the buffer.
 */
internal class AspectRatioVideoLayout(context: Context) : FrameLayout(context) {
    /** Debug label ("L0"/"L1") used by the tune trace. */
    var label: String = "L?"
    private val dbg = "NextTVL"
    companion object {
        const val RESIZE_FIT = 0
        const val RESIZE_FILL = 1
        const val RESIZE_ZOOM = 2
    }

    private val surface = SurfaceView(context).apply {
        holder.setFormat(PixelFormat.OPAQUE)
        isFocusable = false
        isFocusableInTouchMode = false
    }
    private val texture = TextureView(context).apply {
        isOpaque = true
        isFocusable = false
        isFocusableInTouchMode = false
        visibility = View.GONE
    }
    private var attachedPlayer: Player? = null
    private var hostMode:Boolean?=null
    private var videoWidth=0
    private var videoHeight=0
    /** 只有收到新播放器自己的首帧后才允许显示，避免空 Surface 盖住保留画面。 */
    private var revealed=false
    /**
     * 这一层屏上那张画面属于哪一次换台（tuneSerial）。-1 表示这一层没有可信画面。
     *
     * 为什么必须有身份：`painted` 只能回答「这层有没有过一帧」，回答不了「是哪一台
     * 的帧」。换台慢或被跳台打断时，一块旧层会带着**两台之前**的画面继续挂着
     * painted=true；下一次换台按 painted 挑保留层，就会把那个别的频道的画面当成
     * 「上一台的画面」保下来 —— 用户看到的正是「切 4K 时保留的是前面那个非 4K 台」。
     * 有了 frameGen，保留层必须和「观众此刻真正在看的那一代」相等才准用，
     * 否则宁可没有保留帧（交给台标卡），也绝不显示别的频道。
     */
    var frameGen=-1
        private set

    /** 这一层当前是否真的有一帧画面（不是被 prepareLayer/resetVideoSize 清空的空 buffer）。 */
    val painted:Boolean get()=frameGen>=0

    var resizeMode = RESIZE_FIT
        set(value) {
            if (field == value) return
            field = value
            syncHost()
            requestLayout()
        }

    var videoAspect = 0f
        set(value) {
            val next = value.takeIf { it.isFinite() && it > 0f } ?: 0f
            if (field == next) return
            field = next
            requestLayout()
        }

    /**
     * 4K must not go through TextureView: that is an extra GPU copy of a 3840×2160
     * buffer every frame. Keep the SurfaceView path even in 填充 mode; the caller
     * switches 填充 to crop for UHD so the codec surface can still fill the frame.
     */
    var forceSurface = false
        set(value) {
            if (field == value) return
            field = value
            syncHost()
            requestLayout()
        }

    /**
     * Prefer TextureView even outside 填充 mode. Emulators and software decode
     * paths composite TextureView reliably; dual/pinned SurfaceView often
     * reports onRenderedFirstFrame while the window stays black.
     */
    var preferTexture = false
        set(value) {
            if (field == value) return
            field = value
            syncHost()
            requestLayout()
        }

    init {
        // 透明而不是黑：两块层都要能「无 buffer 时什么都不画」，让下层透出来。
        // 真正的黑底由 layerHost 提供，所以透明不会露出桌面。
        setBackgroundColor(Color.TRANSPARENT)
        clipChildren = false
        surface.holder.addCallback(object : SurfaceHolder.Callback {
            override fun surfaceCreated(holder: SurfaceHolder) {
                // 用 W 而不是 I：这台 TCL 上 NextTVL 的 Info 级不进 logcat，而「surface
                // 什么时候创建」正是常热方案要盯的关键事件。
                Log.w(dbg, "$label surfaceCreated valid=${holder.surface.isValid} hostMode=$hostMode attached=${attachedPlayer?.let { System.identityHashCode(it) }}")
                // A SurfaceView can be recreated (density/frame change) without
                // Media3 knowing. Re-attach now that the surface is real; a player
                // attached before recreation would otherwise never get a frame.
                if (hostMode == true) return
                hostMode = null
                syncHost()
            }
            override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {}
            override fun surfaceDestroyed(holder: SurfaceHolder) {
                Log.w(dbg, "$label surfaceDestroyed attached=${attachedPlayer?.let { System.identityHashCode(it) }}")
            }
        })
        addView(surface, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        addView(texture, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
    }

    /**
     * Pin the Surface buffer to the real decoded frame on the hardware UHD path.
     * Without this a HDR 4K channel gets a screen-sized buffer and a 4K content
     * crop on the same layer. Software decode (emulator / forced soft) must not
     * use setFixedSize(3840×2160): several x86/Google stacks then report a first
     * frame while compositing pure black.
     */
    /**
     * Apply the host policy and geometry in one step, before a player is attached.
     *
     * The previous code attached first and flipped `preferTexture`/`forceSurface`
     * afterwards, so every tune paid a mid-stream host swap (SurfaceView →
     * TextureView) right at the moment the first frames arrive. On software and
     * emulator paths that swap is where the picture went black.
     */
    fun configure(force: Boolean, preferTextureHost: Boolean, resize: Int, aspect: Float) {
        // Idempotent: AndroidView.update runs on every recomposition (clock tick,
        // OSD, focus change). Re-applying the host policy each time forced a
        // requestLayout on the SurfaceView stack, which the composer answers with
        // a dropped/black layer on some TVs.
        if (hostPolicyMatches(force, preferTextureHost, resize, aspect)) return
        forceSurface = force
        preferTexture = preferTextureHost
        resizeMode = resize
        videoAspect = aspect
        syncHost()
    }

    private fun hostPolicyMatches(force: Boolean, preferTextureHost: Boolean, resize: Int, aspect: Float): Boolean {
        val nextAspect = aspect.takeIf { it.isFinite() && it > 0f } ?: 0f
        return forceSurface == force && preferTexture == preferTextureHost &&
            resizeMode == resize && videoAspect == nextAspect
    }

    fun setVideoSize(width: Int, height: Int) {
        if (width <= 0 || height <= 0) return
        if (videoWidth == width && videoHeight == height) return
        videoWidth = width
        videoHeight = height
        if (forceSurface) {
            runCatching { surface.holder.setFixedSize(width, height) }
        } else {
            runCatching { surface.holder.setSizeFromLayout() }
        }
        requestLayout()
    }

    /**
     * A recycled layer must not inherit the previous channel's fixed buffer.
     * Binding a 4K decoder to a stale 1280x720 holder produced a running codec
     * with no first frame on the phone. Reset to the layout size before the new
     * player attaches; the real videoSize is pinned only after it is known.
     */
    fun resetVideoSize() {
        if (videoWidth == 0 && videoHeight == 0) return
        videoWidth = 0
        videoHeight = 0
        runCatching { surface.holder.setSizeFromLayout() }
        requestLayout()
    }

    /**
     * Prepare a recycled layer for a new decoder.
     *
     * [hideUntilFrame] is for retained-frame hand-off only: the new layer stays
     * [View.INVISIBLE] so an empty SurfaceView cannot flash over the previous
     * picture (View.alpha is ignored on many TV HWCs, including TCL).
     *
     * Cold start / no retained layer must stay VISIBLE. Decoding into an
     * invisible SurfaceView then revealing it produces a sustained black frame
     * on several emulator and software-decode paths even after
     * onRenderedFirstFrame.
     */
    fun prepareLayer(hideUntilFrame: Boolean = false) {
        // 诊断：被回收过的层重新上场时，如果它还挂着上一世（更早频道）的画面，
        // 这里必须留痕 —— 用户实测「17→16→15 中间又闪出 17 的画面」，就是这块
        // 陈旧 buffer 在保留帧消失后露脸。
        if (frameGen >= 0) Log.w(dbg, "$label prepareLayer DROPS stale frame fg=$frameGen vis=$visibility")
        // 背景必须保持透明：这块层拿到首帧之前是「空 Surface」，如果它有黑色背景，
        // 就会把下面那层真正有画面的保留层整块盖成黑 —— 实测 17→16→15 的第二跳
        // 过渡帧全黑（mean 2.4）就是这么来的。透明背景让无 buffer 的层什么都不画，
        // 下层的保留帧自然透出来；两块都透明时透出的就是 layerHost 的黑底。
        setBackgroundColor(Color.TRANSPARENT)
        // 换代必须先还尺寸：上一台（尤其 4K）把 holder 钉成 3840×2160 之后，
        // 下一台 720p 的码流会先写进这块 4K 缓冲，直到 setVideoSize 才改回来。
        // 中间那 1-3 帧就是「起播花屏、随后自愈」：内容对、几何/缓冲错。
        // resetVideoSize() 一直存在却从来没人调用，所以这条路径从来没生效过。
        resetVideoSize()
        revealed = false
        frameGen = -1
        visibility = if (hideUntilFrame) View.INVISIBLE else View.VISIBLE
        // 常热期间这块层被停在屏幕外（见 releaseLayer），现在要接管画面，先挪回来。
        surface.translationX = 0f
        surface.alpha = 1f
        texture.alpha = 1f
        applyHostVisibility()
    }

    /**
     * SurfaceView Z-order relative to the window. Used by dual-slot HDR handoff:
     * the incoming layer is raised with [mediaOverlay]=true only at reveal time,
     * so View.bringToFront alone is not the sole control (unreliable on TCL HWC).
     */
    fun setMediaOverlay(enabled: Boolean) {
        runCatching { surface.setZOrderMediaOverlay(enabled) }
        if (!enabled) runCatching { surface.setZOrderOnTop(false) }
    }

    /**
     * 把这一层压到宿主容器的最底层。
     *
     * 合成顺序由子 View 顺序决定（后加的在上），`setZOrderMediaOverlay` 只管「相对窗口」，
     * 管不了两个 SurfaceView 谁压谁。保留层如果恰好是 L0、新层是 L1，新层就会盖住
     * 保留层：空 buffer 是纯黑，残留上一世画面就是串台。
     *
     * 这里移动的是**刚 prepareLayer、还没有任何帧**的 incoming 层，不会丢画面；
     * 反面做法（把保留层提到最上）实测会让它丢掉冻结帧，而且会留下永久的层序翻转、
     * 把下一跳也搞黑 —— 所以只动 incoming。
     */
    fun sendToBack() = moveLayerTo(0)

    /** 回收后回到规范顺序（L0 在前、L1 在后），避免层序被之前的移动永久翻转。 */
    private fun restoreCanonicalOrder() = moveLayerTo(if (label == "L0") 0 else 1)

    private fun moveLayerTo(index: Int) {
        val container = parent as? android.view.ViewGroup ?: return
        val current = container.indexOfChild(this)
        if (current == index || current < 0) return
        Log.w(dbg, "$label moveLayer $current->$index fg=$frameGen")
        container.removeView(this)
        container.addView(this, index.coerceIn(0, container.childCount))
    }

    /** Show the layer only after its new player has produced a frame.
     *  [gen] 记录这一帧属于哪一次换台，供下一跳判断「能不能当上一台保留」。 */
    fun revealLayer(skipBringToFront: Boolean = false, gen: Int = -1) {
        val container = parent as? android.view.ViewGroup
        val alreadyOnTop = revealed && visibility == View.VISIBLE && container != null &&
            container.indexOfChild(this) == container.childCount - 1
        revealed = true
        frameGen = gen
        visibility = View.VISIBLE
        // 常热期间层停在屏外，出画这一刻必须挪回屏内，否则新画面一帧都看不到。
        surface.translationX = 0f
        surface.alpha = 1f
        texture.alpha = 1f
        applyHostVisibility()
        // Dual-slot path also uses setMediaOverlay; bringToFront remains a fallback
        // for single-layer SDR keeps. Avoid re-ordering every recomposition.
        if (!alreadyOnTop && !skipBringToFront) bringToFront()
    }

    /**
     * Keep a previous frame on screen while the next player warms up.
     * Visibility (not alpha) is the only reliable control on TV HWCs.
     * Does not attach/detach players — the retained slot must keep its binding.
     */
    fun showRetained() {
        revealed = true
        // 刻意不动 frameGen：这一层保持它「画的是第几代」的身份。下一跳要靠它
        // 校验「这块层真的是上一台」，而不是随便一块曾经有过画面的层。
        Log.w(dbg, "$label showRetained fg=$frameGen vis=$visibility hostMode=$hostMode")
        visibility = View.VISIBLE
        // 保留层上一跳被 releaseLayer 挪到屏幕外过，这里必须挪回来，否则旧帧虽然还在
        // buffer 里，整块 Surface 却在屏外 —— 换台过程中用户看到的会是纯黑。
        surface.translationX = 0f
        surface.alpha = 1f
        texture.alpha = 1f
        applyHostVisibility()
        // 不再在这里 setMediaOverlay(false)：bind 里紧接着会把它提到 overlay 上，
        // 两次 Z 序切换会让 SurfaceView 重新挂载两次，旧帧缓冲区丢掉 1~2 帧。
    }

    /**
     * Drop the retained layer after the hand-off. Keeping a second 4K Surface
     * alive forces an extra composited layer, so the steady state returns to
     * one video layer. Always clear a pinned 4K buffer so the next attach
     * (often 1080p) does not inherit a black fixed-size surface.
     */
    fun releaseLayer() {
        Log.w(dbg, "$label releaseLayer attached=${attachedPlayer?.let { System.identityHashCode(it) }} vis=$visibility fg=$frameGen")
        dropPlayer()
        revealed = false
        frameGen = -1
        // Z 序只在 mediaOverlay 模式下才需要复位；normal 模式从没改过它，这里再调
        // 一次反而会让 Surface 重新挂载、把刚保住的帧丢掉。
        if (sysPropInt("debug.nexttv.mediaoverlay", 0) != 0) setMediaOverlay(false)
        texture.alpha = 1f
        videoWidth = 0
        videoHeight = 0
        runCatching { surface.holder.setSizeFromLayout() }
        if (sysPropInt("debug.nexttv.keepvisible", 0) != 0) {
            // 「层常热」：不把这块层设成 GONE。
            //
            // 这是 17→16→15 串台 / 4K 换台停在上一台的真因：GONE 会销毁 SurfaceView
            // 的 Surface，下次显示时重建是异步的。syncHost() 看到 holder 无效就空等
            // surfaceCreated()，可这个回调在 TCL 上早已 fire 过（甚至在 attachPlayer
            // 之前），于是新播放器始终没有输出面 —— 一帧都不吐。SurfaceFlinger 里那块
            // 层拿不到新 buffer，屏上就永远停着上一台的冻结帧；偶尔残留的旧 buffer
            // 露出更早的频道，就是用户看到的「中间闪出 CCTV17」。
            //
            // 保持 VISIBLE 后 Surface 常驻、复用时不重建，新解码器直接有面可用。
            //
            // 但**必须同时把这块层挪出屏幕**：holder 是 PixelFormat.OPAQUE，无 buffer 的
            // SurfaceView 由 SurfaceFlinger 按不透明黑块合成，不是透明的。实测两块层都
            // VISIBLE 时 `#1` 的 visibleRegion 是整屏 1920×1080、`#0` 被完全遮挡，屏上
            // 就是纯黑（screencap mean=0.0）。alpha=0 在 TCL 的 HWC 上被忽略（本文件早
            // 就记着这点），所以用 translation 把整块 Surface 移到屏幕外：Surface 对象和
            // 它的 buffer 都还在（复用时不重建），但一个像素都不参与合成。
            // debug.nexttv.keepvisible=0 可退回 GONE 行为做 A/B。
            setBackgroundColor(Color.TRANSPARENT)
            surface.alpha = 1f
            surface.translationX = -10_000f
            visibility = View.VISIBLE
            applyHostVisibility()
            // 刻意不调 restoreCanonicalOrder()：moveLayerTo 是 removeView+addView，
            // 会把 SurfaceView detach 再 attach，等于又销毁一次 Surface —— 正好抵消
            // 常热的意义。层序由每跳的 incoming.sendToBack() 维持，不会永久翻转。
        } else {
            setBackgroundColor(Color.TRANSPARENT)
            surface.alpha = 1f
            surface.translationX = 0f
            visibility = View.GONE
            // 只有在「本跳真的移动过层序」时才需要复位。常态下（raiseref=0）层序本来
            // 就对，这里再调一次 moveLayerTo = removeView+addView，会把这块 SurfaceView
            // detach 再 attach：Surface 被销毁重建，重建成的新 Surface 层会排到最上面，
            // 正好盖住另一块刚出画的层 —— 实测 reveal 后整屏纯黑（screencap mean=0.0）。
            if (sysPropInt("debug.nexttv.raiseref", 0) != 0) restoreCanonicalOrder()
        }
    }

    /** Which host child is the active video sink; independent of layer show/hide. */
    private fun applyHostVisibility() {
        if (hostMode == true) {
            surface.visibility = View.GONE
            texture.visibility = View.VISIBLE
        } else {
            texture.visibility = View.GONE
            surface.visibility = View.VISIBLE
        }
    }

    // A layer that goes GONE and is shown again re-creates its SurfaceView
    // Surface asynchronously. syncHost() then sees an invalid holder, returns and
    // waits for surfaceCreated(). On several stacks (LDPlayer/x86, TCL) that
    // callback has already fired *before* the new player was attached, so the
    // player stays bound to nothing: STATE_READY with a known videoSize, yet no
    // frame ever reaches the screen while the retained peer keeps the previous
    // picture on top - the "every other zap is frozen" symptom.
    private var hostRetryCount = 0
    private val ensureHost = object : Runnable {
        override fun run() {
            if (hostMode != null) return
            if (++hostRetryCount > 120) return
            syncHost()
            if (hostMode == null) postDelayed(this, 32L)
        }
    }

    private fun scheduleHostRetry() {
        hostRetryCount = 0
        removeCallbacks(ensureHost)
        post(ensureHost)
    }

    /**
     * @param keepBuffer 保帧路径必须传 true：**绝不对旧 player 调
     *   clearVideoSurfaceView**。那一步会让 Surface 失去唯一的生产者，
     *   SurfaceFlinger 随即丢弃队里最后一帧，观感就是「换台黑 1 秒」——
     *   旧台画面在 0.2–0.3 s 内消失，而新台首帧要 1 s 后才来。
     *   旧 player 此时已经 pause（不再吐帧），新 player 用 setVideoSurfaceView
     *   接管同一个 Surface，首帧入队即顶替旧帧，中间没有空窗。
     *   只在「这块 layer 要被彻底回收」（releaseLayer / 冷启动）时才允许清。
     */
    fun attachPlayer(player: Player?, keepBuffer: Boolean = false) {
        Log.w(dbg, "$label attach ${player?.let { System.identityHashCode(it) }} cur=${attachedPlayer?.let { System.identityHashCode(it) }} valid=${surface.holder.surface.isValid} hostMode=$hostMode vis=$visibility keep=$keepBuffer")
        if (attachedPlayer === player) {
            syncHost()
            if (hostMode == null) scheduleHostRetry()
            return
        }
        if (keepBuffer) {
            // 不 detach：旧 player 的输出绑定原样留着，它的最后一帧继续在合成里。
            // hostMode 置空只是为了下面 syncHost() 重新把新 player 绑上来。
            hostMode = null
        } else {
            detachHost()
        }
        attachedPlayer = player
        hostMode = null
        syncHost()
        if (hostMode == null) scheduleHostRetry()
    }

    /**
     * Forget the player entirely. Used when a layer is retired or re-created: a
     * retired layer that keeps its player can still be the only holder of the
     * output surface, and the next channel then renders into a GONE view.
     */
    fun dropPlayer() {
        detachHost()
        attachedPlayer = null
        hostMode = null
    }

    private fun detachHost() {
        // The previous layer is deliberately left attached when a channel switch
        // keeps its last frame. Its player may already be released by then.
        runCatching { attachedPlayer?.clearVideoSurfaceView(surface) }
        runCatching { attachedPlayer?.clearVideoTextureView(texture) }
        hostMode = null
    }

    /** 填充 uses TextureView because a codec surface cannot stretch independently. */
    private fun syncHost() {
        val player = attachedPlayer ?: return
        // forceSurface always wins (true hardware UHD pin). Otherwise preferTexture
        // (emulator) or classic 填充 TextureView path.
        val wantTexture = !forceSurface && (preferTexture || resizeMode == RESIZE_FILL)
        // A destroyed/recreated SurfaceView is not usable yet. Leave the player
        // attached and let surfaceCreated() call back into syncHost() when valid.
        if (!wantTexture && !surface.holder.surface.isValid) {
            Log.w(dbg, "$label syncHost WAIT-SURFACE player=${System.identityHashCode(player)}")
            return
        }
        if (hostMode == wantTexture) {
            applyHostVisibility()
            return
        }
        hostMode = wantTexture
        Log.w(dbg, "$label syncHost BIND player=${System.identityHashCode(player)} texture=$wantTexture")
        if (wantTexture) {
            runCatching { player.clearVideoSurfaceView(surface) }
            texture.setTransform(null)
            runCatching { player.setVideoTextureView(texture) }
        } else {
            runCatching { player.clearVideoTextureView(texture) }
            runCatching { player.setVideoSurfaceView(surface) }
        }
        applyHostVisibility()
        requestLayout()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        val width = measuredWidth
        val height = measuredHeight
        if (width <= 0 || height <= 0) return
        val size = surfaceSize(width, height)
        surface.measure(
            MeasureSpec.makeMeasureSpec(size.first, MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(size.second, MeasureSpec.EXACTLY),
        )
        texture.measure(
            MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(height, MeasureSpec.EXACTLY),
        )
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        val width = right - left
        val height = bottom - top
        if (width <= 0 || height <= 0) return
        texture.layout(0, 0, width, height)
        val size = surfaceSize(width, height)
        val x = (width - size.first) / 2
        val y = (height - size.second) / 2
        surface.layout(x, y, x + size.first, y + size.second)
    }

    /**
     * Keep the surface itself at the source aspect. Media3 fills a surface that
     * matches the video aspect, and the parent frame's masks crop the overflow.
     */
    private fun surfaceSize(width: Int, height: Int): Pair<Int, Int> {
        val aspect = videoAspect
        if (aspect <= 0f || resizeMode == RESIZE_FILL) return width to height
        val container = width.toFloat() / height.toFloat()
        return if (resizeMode == RESIZE_FIT) {
            if (aspect > container) width to (width / aspect).roundToInt().coerceAtLeast(1)
            else (height * aspect).roundToInt().coerceAtLeast(1) to height
        } else {
            if (aspect > container) (height * aspect).roundToInt().coerceAtLeast(1) to height
            else width to (width / aspect).roundToInt().coerceAtLeast(1)
        }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        requestLayout()
    }

    override fun onDetachedFromWindow() {
        detachHost()
        super.onDetachedFromWindow()
    }
}
