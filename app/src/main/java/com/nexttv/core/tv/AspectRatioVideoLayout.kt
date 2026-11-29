// SPDX-License-Identifier: GPL-3.0-only
package com.nexttv.core.tv

import android.content.Context
import android.graphics.Color
import android.graphics.Matrix
import android.view.TextureView
import android.widget.FrameLayout
import androidx.media3.common.Player
import kotlin.math.roundToInt

/**
 * One full-size TextureView; resize policy is applied with a transform matrix.
 *
 * Resizing the TextureView child itself changes its SurfaceTexture, which made
 * Media3 tear down and recreate the video decoder during startup. Keeping the
 * view at screen size and scaling the texture keeps one surface for one player.
 */
internal class AspectRatioVideoLayout(context: Context) : FrameLayout(context) {
    companion object {
        const val RESIZE_FIT = 0
        const val RESIZE_FILL = 1
        const val RESIZE_ZOOM = 2
    }

    private val surface = TextureView(context).apply {
        isOpaque = true
        isFocusable = false
        isFocusableInTouchMode = false
    }
    private var attachedPlayer: Player? = null

    var resizeMode = RESIZE_FIT
        set(value) {
            if (field == value) return
            field = value
            applyTransform()
        }

    var videoAspect = 0f
        set(value) {
            val next = value.takeIf { it.isFinite() && it > 0f } ?: 0f
            if (field == next) return
            field = next
            applyTransform()
        }

    init {
        setBackgroundColor(Color.BLACK)
        addView(surface, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
    }

    fun attachPlayer(player: Player?) {
        if (attachedPlayer === player) return
        attachedPlayer?.clearVideoTextureView(surface)
        attachedPlayer = player
        player?.setVideoTextureView(surface)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        applyTransform()
    }

    /** The texture is always screen-sized; scale it to the requested frame. */
    private fun applyTransform() {
        val viewWidth = width
        val viewHeight = height
        val aspect = videoAspect
        if (viewWidth <= 0 || viewHeight <= 0 || aspect <= 0f) {
            surface.setTransform(null)
            return
        }
        val containerAspect = viewWidth.toFloat() / viewHeight.toFloat()
        val targetWidth: Int
        val targetHeight: Int
        if (resizeMode == RESIZE_FILL) {
            targetWidth = viewWidth
            targetHeight = viewHeight
        } else if (resizeMode == RESIZE_FIT) {
            if (aspect > containerAspect) {
                targetWidth = viewWidth
                targetHeight = (viewWidth / aspect).roundToInt().coerceAtLeast(1)
            } else {
                targetHeight = viewHeight
                targetWidth = (viewHeight * aspect).roundToInt().coerceAtLeast(1)
            }
        } else {
            if (aspect > containerAspect) {
                targetHeight = viewHeight
                targetWidth = (viewHeight * aspect).roundToInt().coerceAtLeast(1)
            } else {
                targetWidth = viewWidth
                targetHeight = (viewWidth / aspect).roundToInt().coerceAtLeast(1)
            }
        }
        val matrix = Matrix()
        matrix.setScale(
            targetWidth.toFloat() / viewWidth,
            targetHeight.toFloat() / viewHeight,
            viewWidth / 2f,
            viewHeight / 2f,
        )
        surface.setTransform(matrix)
    }

    override fun onDetachedFromWindow() {
        attachedPlayer?.clearVideoTextureView(surface)
        super.onDetachedFromWindow()
    }
}
