// SPDX-License-Identifier: GPL-3.0-only
package com.nexttv.core.tv

import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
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
 * modes use SurfaceView sized to the source aspect and cropped by the frame's
 * black masks.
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
        addView(surface, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        addView(texture, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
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
        attachedPlayer?.clearVideoSurfaceView(surface)
        attachedPlayer?.clearVideoTextureView(texture)
        hostMode = null
    }

    /** 填充 uses TextureView because a codec surface cannot stretch independently. */
    private fun syncHost() {
        val player = attachedPlayer ?: return
        val wantTexture = resizeMode == RESIZE_FILL && !forceSurface
        if (hostMode == wantTexture) return
        hostMode = wantTexture
        if (wantTexture) {
            player.clearVideoSurfaceView(surface)
            surface.visibility = View.GONE
            texture.visibility = View.VISIBLE
            texture.setTransform(null)
            player.setVideoTextureView(texture)
        } else {
            player.clearVideoTextureView(texture)
            texture.visibility = View.GONE
            surface.visibility = View.VISIBLE
            player.setVideoSurfaceView(surface)
        }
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
