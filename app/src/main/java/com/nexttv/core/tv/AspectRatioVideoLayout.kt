// SPDX-License-Identifier: GPL-3.0-only
package com.nexttv.core.tv

import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.TextureView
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

    init {
        setBackgroundColor(Color.BLACK)
        clipChildren = false
        surface.holder.addCallback(object : SurfaceHolder.Callback {
            override fun surfaceCreated(holder: SurfaceHolder) {
                // A SurfaceView can be recreated (density/frame change) without
                // Media3 knowing. Re-attach now that the surface is real; a player
                // attached before recreation would otherwise never get a frame.
                if (hostMode == true) return
                hostMode = null
                syncHost()
            }
            override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {}
            override fun surfaceDestroyed(holder: SurfaceHolder) {}
        })
        addView(surface, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        addView(texture, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
    }

    /**
     * Pin the Surface buffer to the real decoded frame. Without this a HDR 4K
     * channel gets a screen-sized buffer and a 4K content crop on the same layer.
     */
    fun setVideoSize(width: Int, height: Int) {
        if (width <= 0 || height <= 0) return
        if (videoWidth == width && videoHeight == height) return
        videoWidth = width
        videoHeight = height
        runCatching { surface.holder.setFixedSize(width, height) }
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
     * Prepare a recycled layer for a new decoder without compositing it.
     *
     * Use [View.INVISIBLE] (not VISIBLE + alpha 0). Many TV hardware composers
     * (notably TCL) ignore View.alpha on SurfaceView because the buffer lives
     * in a separate layer; a "transparent" empty surface still drew solid black
     * for one frame on every channel switch. INVISIBLE keeps the Surface
     * buffer alive for the codec while excluding the view from composition.
     */
    fun prepareLayer() {
        revealed = false
        visibility = View.INVISIBLE
        surface.alpha = 1f
        texture.alpha = 1f
        applyHostVisibility()
    }

    /** Show the layer only after its new player has produced a frame. */
    fun revealLayer() {
        revealed = true
        visibility = View.VISIBLE
        surface.alpha = 1f
        texture.alpha = 1f
        applyHostVisibility()
        bringToFront()
    }

    /**
     * Keep a previous frame on screen while the next player warms up.
     * Visibility (not alpha) is the only reliable control on TV HWCs.
     */
    fun showRetained() {
        revealed = true
        visibility = View.VISIBLE
        surface.alpha = 1f
        texture.alpha = 1f
        applyHostVisibility()
    }

    /**
     * Drop the retained layer after the hand-off. Keeping a second 4K Surface
     * alive forces an extra composited layer, so the steady state returns to
     * one video layer.
     */
    fun releaseLayer() {
        revealed = false
        visibility = View.GONE
        surface.alpha = 1f
        texture.alpha = 1f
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

    fun attachPlayer(player: Player?) {
        if (attachedPlayer === player) {
            syncHost()
            return
        }
        detachHost()
        attachedPlayer = player
        syncHost()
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
        val wantTexture = resizeMode == RESIZE_FILL && !forceSurface
        // A destroyed/recreated SurfaceView is not usable yet. Leave the player
        // attached and let surfaceCreated() call back into syncHost() when valid.
        if (!wantTexture && !surface.holder.surface.isValid) return
        if (hostMode == wantTexture) {
            applyHostVisibility()
            return
        }
        hostMode = wantTexture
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
