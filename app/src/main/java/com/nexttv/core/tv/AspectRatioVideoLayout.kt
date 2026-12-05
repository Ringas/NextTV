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
     * 这一层当前是否真的有一帧画面（不是被 prepareLayer/resetVideoSize 清空的空 buffer）。
     * 连切时用它决定「保留哪一块」：刚 bind 完还没出首帧的层是空的，拿它当保留层
     * 就是把石墨底露出来（实测 20 连切里 208/642 帧全黑）。
     */
    var painted=false
        private set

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
        setBackgroundColor(Color.BLACK)
        clipChildren = false
        surface.holder.addCallback(object : SurfaceHolder.Callback {
            override fun surfaceCreated(holder: SurfaceHolder) {
                Log.i(dbg, "$label surfaceCreated valid=${holder.surface.isValid} hostMode=$hostMode attached=${attachedPlayer?.let { System.identityHashCode(it) }}")
                // A SurfaceView can be recreated (density/frame change) without
                // Media3 knowing. Re-attach now that the surface is real; a player
                // attached before recreation would otherwise never get a frame.
                if (hostMode == true) return
                hostMode = null
                syncHost()
            }
            override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {}
            override fun surfaceDestroyed(holder: SurfaceHolder) {
                Log.i(dbg, "$label surfaceDestroyed attached=${attachedPlayer?.let { System.identityHashCode(it) }}")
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
        // 换代必须先还尺寸：上一台（尤其 4K）把 holder 钉成 3840×2160 之后，
        // 下一台 720p 的码流会先写进这块 4K 缓冲，直到 setVideoSize 才改回来。
        // 中间那 1-3 帧就是「起播花屏、随后自愈」：内容对、几何/缓冲错。
        // resetVideoSize() 一直存在却从来没人调用，所以这条路径从来没生效过。
        resetVideoSize()
        revealed = false
        painted = false
        visibility = if (hideUntilFrame) View.INVISIBLE else View.VISIBLE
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

    /** Show the layer only after its new player has produced a frame. */
    fun revealLayer(skipBringToFront: Boolean = false) {
        val container = parent as? android.view.ViewGroup
        val alreadyOnTop = revealed && visibility == View.VISIBLE && container != null &&
            container.indexOfChild(this) == container.childCount - 1
        revealed = true
        painted = true
        visibility = View.VISIBLE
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
        visibility = View.VISIBLE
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
        Log.i(dbg, "$label releaseLayer attached=${attachedPlayer?.let { System.identityHashCode(it) }} vis=$visibility")
        dropPlayer()
        revealed = false
        painted = false
        setMediaOverlay(false)
        visibility = View.GONE
        surface.alpha = 1f
        texture.alpha = 1f
        videoWidth = 0
        videoHeight = 0
        runCatching { surface.holder.setSizeFromLayout() }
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

    fun attachPlayer(player: Player?) {
        Log.i(dbg, "$label attach ${player?.let { System.identityHashCode(it) }} cur=${attachedPlayer?.let { System.identityHashCode(it) }} valid=${surface.holder.surface.isValid} hostMode=$hostMode vis=$visibility")
        if (attachedPlayer === player) {
            syncHost()
            if (hostMode == null) scheduleHostRetry()
            return
        }
        detachHost()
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
            Log.i(dbg, "$label syncHost WAIT-SURFACE player=${System.identityHashCode(player)}")
            return
        }
        if (hostMode == wantTexture) {
            applyHostVisibility()
            return
        }
        hostMode = wantTexture
        Log.i(dbg, "$label syncHost BIND player=${System.identityHashCode(player)} texture=$wantTexture")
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
