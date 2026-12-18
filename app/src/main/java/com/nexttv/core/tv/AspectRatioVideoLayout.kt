// SPDX-License-Identifier: GPL-3.0-only
package com.nexttv.core.tv

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Rect
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.PixelCopy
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

        private const val SAMPLE_W = 240
        private const val SAMPLE_H = 135

        /**
         * 这台设备的视频层回读是否已被证明「读不到」。
         *
         * TCL 的 4K 走厂商独立 video plane，PixelCopy 从 SurfaceView 拷回来的
         * 是不透明的纯零（`a=255..255 luma=0..0 first=#ff000000`），而屏幕上
         * 画面是正常的。真实视频即便黑场也带黑电平（limited range 下 16）和
         * 编码噪声，采样亮度最大值不会是 0；整片 0 只可能来自空 buffer 或合成
         * 填充。一旦读到整片 0，就认定本机回读不可信：不再把黑当结论，也不再
         * 付第二次回读的代价（A101：回读会让 TCL 视频层退出厂商 overlay）。
         */
        @Volatile
        private var probeUnreadable = false

        /**
         * 采 24x14 个点算亮度。阈值定在 2%：电视台画面几乎不可能全黑，纯黑场也
         * 很少连续出现；反过来把阈值抬高会把台标、字幕当画面放过，假出画就漏了。
         */
        /**
         * 回读像素的体检数据：alpha 与亮度各取 min/max，外加第一个采样点。
         *
         * 用来区分两种「全黑」：
         *  - 真实黑场：视频确实出了像素，只是内容是黑的 → alpha=255，亮度落在黑电平附近；
         *  - 读不到：SurfaceView 上没有可读像素（TCL 4K 走厂商 video plane 就是这种），
         *    PixelCopy 拿到的是空 buffer → alpha=0 / 全 0。
         * 只记日志，不参与判定。
         */
        private fun probeStats(bitmap: Bitmap): String {
            val cols = 8
            val rows = 6
            var alphaMin = 255
            var alphaMax = 0
            var lumaMin = 255
            var lumaMax = 0
            var lumaSum = 0L
            var first = 0
            var n = 0
            for (r in 0 until rows) {
                val y = ((r + 0.5f) / rows * bitmap.height).toInt().coerceIn(0, bitmap.height - 1)
                for (c in 0 until cols) {
                    val x = ((c + 0.5f) / cols * bitmap.width).toInt().coerceIn(0, bitmap.width - 1)
                    val p = bitmap.getPixel(x, y)
                    if (n == 0) first = p
                    val a = Color.alpha(p)
                    val luma = (Color.red(p) * 299 + Color.green(p) * 587 + Color.blue(p) * 114) / 1000
                    alphaMin = minOf(alphaMin, a); alphaMax = maxOf(alphaMax, a)
                    lumaMin = minOf(lumaMin, luma); lumaMax = maxOf(lumaMax, luma)
                    lumaSum += luma
                    n++
                }
            }
            val avg = if (n > 0) lumaSum / n else 0L
            return "a=$alphaMin..$alphaMax luma=$lumaMin..$lumaMax avg=$avg first=#${Integer.toHexString(first)}"
        }

        /**
         * 采样点是否整片为 0：亮度最大值都是 0，说明拿到的是空 buffer 而不是画面。
         * 与 [mostlyBlack] 的区别：黑场有黑电平（limited range 下 16）和噪声，
         * 不会一路 0 到底。
         */
        private fun allZero(bitmap: Bitmap): Boolean {
            val cols = 8
            val rows = 6
            for (r in 0 until rows) {
                val y = ((r + 0.5f) / rows * bitmap.height).toInt().coerceIn(0, bitmap.height - 1)
                for (c in 0 until cols) {
                    val x = ((c + 0.5f) / cols * bitmap.width).toInt().coerceIn(0, bitmap.width - 1)
                    val p = bitmap.getPixel(x, y)
                    val luma = (Color.red(p) * 299 + Color.green(p) * 587 + Color.blue(p) * 114) / 1000
                    if (luma != 0) return false
                }
            }
            return true
        }

        private fun mostlyBlack(bitmap: Bitmap): Boolean {
            val cols = 24
            val rows = 14
            var lit = 0
            var total = 0
            for (r in 0 until rows) {
                val y = ((r + 0.5f) / rows * bitmap.height).toInt().coerceIn(0, bitmap.height - 1)
                for (c in 0 until cols) {
                    val x = ((c + 0.5f) / cols * bitmap.width).toInt().coerceIn(0, bitmap.width - 1)
                    val p = bitmap.getPixel(x, y)
                    val luma = (Color.red(p) * 299 + Color.green(p) * 587 + Color.blue(p) * 114) / 1000
                    if (luma > 24) lit++
                    total++
                }
            }
            return total > 0 && lit * 100 / total < 2
        }
    }

    private val surfaceCallback = object : SurfaceHolder.Callback {
        override fun surfaceCreated(holder: SurfaceHolder) {
            // A SurfaceView can be recreated (density/frame change) without
            // Media3 knowing. Re-attach now that the surface is real; a player
            // attached before recreation would otherwise never get a frame.
            // A229：SurfaceView 自己会沿用 requested size 创建新 Surface，
            // 这里不再重复 setFixedSize（同尺寸几何请求会打断厂商视频层）。
            android.util.Log.w("NextTvPlane", "surfaceCreated pinned=${pinnedSize?.let { "${it.first}x${it.second}" } ?: "none"} applied=${appliedPin?.let { "${it.first}x${it.second}" } ?: "none"}")
            if (hostMode == true) return
            hostMode = null
            syncHost()
            applyFrameRateHint(force = true)
        }
        override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {}
        override fun surfaceDestroyed(holder: SurfaceHolder) {
            android.util.Log.w("NextTvPlane", "surfaceDestroyed pinned=${pinnedSize?.let { "${it.first}x${it.second}" } ?: "none"}")
        }
    }

    private fun createSurface() = SurfaceView(context).apply {
        holder.setFormat(PixelFormat.OPAQUE)
        isFocusable = false
        isFocusableInTouchMode = false
        holder.addCallback(surfaceCallback)
    }

    private var surface = createSurface()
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

    /** A103：本条线路已确认的超高清尺寸，钉住 holder，换线路也不松手。 */
    private var pinnedSize: Pair<Int, Int>? = null
    /** 视频帧率提示：只影响视频层呈现节奏，不改电视整体显示模式。 */
    private var frameRateHint = 0f
    private var appliedFrameRate: Float? = null
    /**
     * A229：最近一次真正下发给 holder 的固定尺寸（null = 布局尺寸）。
     * 同一尺寸只下发一次——configure()/syncHost()/surfaceCreated()/setVideoSize()
     * 过去会在起播最敏感的几十毫秒里重复下发同尺寸 setFixedSize。
     */
    private var appliedPin: Pair<Int, Int>? = null

    /** 所有 holder 几何请求的唯一出口：同尺寸不重复下发。 */
    private fun applyPin(size: Pair<Int, Int>?, reason: String) {
        if (size == null) {
            if (appliedPin == null) return
            appliedPin = null
            runCatching { surface.holder.setSizeFromLayout() }
            android.util.Log.w("NextTvPlane", "pin layout ← $reason")
            return
        }
        if (appliedPin == size) return
        appliedPin = size
        runCatching { surface.holder.setFixedSize(size.first, size.second) }
        android.util.Log.w("NextTvPlane", "pin ${size.first}x${size.second} → $reason")
    }

    init {
        setBackgroundColor(Color.BLACK)
        clipChildren = false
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
    /**
     * 给视频层一个帧率提示（API 30+ 的 Surface.setFrameRate）。
     *
     * 不切 Android 显示模式，也不重建 SurfaceView：只是告诉系统/电视芯片
     * “这条视频是 50fps/25fps”，让视频合成按源帧率匹配节奏，避免 50fps
     * 硬塞进 60Hz 时出现节奏不均。电视不支持时接口本身是空操作。
     */
    fun setFrameRateHint(rate: Float) {
        val next = if (rate.isFinite() && rate > 0f) rate else 0f
        if (frameRateHint == next) return
        frameRateHint = next
        android.util.Log.i("ZapDisplay", "setFrameRateHint=$next")
        applyFrameRateHint(force = true)
    }

    private fun applyFrameRateHint(force: Boolean = false) {
        if (hostMode == true) {
            android.util.Log.i("ZapDisplay", "skip frameRate hint=$frameRateHint host=texture")
            return
        }
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return
        val target = surface.holder.surface
        if (!target.isValid) {
            android.util.Log.i("ZapDisplay", "defer frameRate hint=$frameRateHint invalid surface")
            appliedFrameRate = null
            return
        }
        if (!force && appliedFrameRate == frameRateHint) return
        runCatching {
            if (frameRateHint > 0f) {
                target.setFrameRate(frameRateHint, android.view.Surface.FRAME_RATE_COMPATIBILITY_FIXED_SOURCE)
            } else if (appliedFrameRate != null) {
                // clearFrameRate() 是 API 34 才有的；Android 11 只能把帧率提示归零。
                if (Build.VERSION.SDK_INT >= 34) target.clearFrameRate()
                else target.setFrameRate(0f, android.view.Surface.FRAME_RATE_COMPATIBILITY_DEFAULT)
            }
        }.onSuccess {
            appliedFrameRate = frameRateHint
            android.util.Log.i("ZapDisplay", "surface frameRate=${frameRateHint} host=surface")
        }.onFailure {
            android.util.Log.w("ZapDisplay", "surface frameRate=${frameRateHint} failed=${it.message}")
        }
    }

    fun configure(force: Boolean, preferTextureHost: Boolean, resize: Int, aspect: Float, pin: Pair<Int, Int>? = null) {
        val nextPin = pin?.takeIf { force && it.first > 0 && it.second > 0 }
        // 幂等：AndroidView.update 每次重组都会调（时钟、OSD、焦点变化）。每次都
        // 重新应用宿主策略会强制 SurfaceView 栈 requestLayout，部分电视的合成器
        // 会因此掉层或黑屏（1.4.60 的修复）。
        if (hostPolicyMatches(force, preferTextureHost, resize, aspect) && pinnedSize == nextPin) return
        pinnedSize = nextPin
        forceSurface = force
        preferTexture = preferTextureHost
        resizeMode = resize
        videoAspect = aspect
        // A103 主修：在播放器接手之前把 holder 钉成已确认的超高清尺寸。
        // setVideoSize() 只在 onVideoSizeChanged 之后跑，那时解码器已经按
        // 1080p 绑过一次 surface（setPortMode … err -1010），4K 帧从此只能走
        // GPU 合成（9–10fps）。预钉之后解码器第一次绑 surface 就是 4K buffer。
        if (nextPin != null) {
            // A103 主修：在播放器接手之前把 holder 钉成已确认的超高清尺寸。
            // setVideoSize() 只在 onVideoSizeChanged 之后跑，那时解码器已经按
            // 1080p 绑过一次 surface（setPortMode … err -1010），4K 帧从此只能走
            // GPU 合成（9–10fps）。预钉之后解码器第一次绑 surface 就是 4K buffer。
            applyPin(nextPin, "configure")
        } else {
            // 从超高清切到普通/软解线路时把固定尺寸还回布局尺寸。
            applyPin(null, "configure")
        }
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
        // 对齐 1.4.60（提交 04d6854）的硬件 UHD 路径：硬解 4K 时把 Surface buffer
        // 钉成解码尺寸（3840x2160），缩放和 HLG 色调映射交给 HWC 在合成阶段做。
        // 不钉的话 buffer 是视图尺寸（1920x1080），解码器每帧都要把 4K 输出缩进
        // 1080p buffer，这条路径在 mt5879 上会持续丢帧。软解/模拟器不钉（x86 栈
        // 会报首帧但合成全黑）。1080p 及以下仍走布局尺寸，保持原行为。
        if (forceSurface) {
            // A227/A229：尺寸已经在 configure() 里预钉成同一个值时不再下发；
            // 真正需要变更时也只经由 applyPin 下发一次。
            pinnedSize = width to height
            applyPin(width to height, "setVideoSize")
        } else {
            pinnedSize = null
            applyPin(null, "setVideoSize")
        }
        // 这里不能再调 syncHost()：setVideoSize 是解码器刚报出格式的瞬间，
        // 此时换宿主等于在出帧前把 surface 从解码器手里抽走，表现就是永远等不到
        // 首帧（A92/A93 的回归）。宿主策略只由 configure()/attachPlayer() 决定。
        requestLayout()
    }

    /**
     * Capping the codec surface at the 1920×1080 panel was tried and reverted:
     * OMX.MS.HEVC.Decoder on mt5879 does not scale on output. It accepts the
     * smaller window, produces frames, and every one of them reads back black,
     * so the 4K channel failed the blank-frame check on the TV. Keep the buffer
     * pinned to the decoded size.
     */

    /**
     * A recycled layer must not inherit the previous channel's fixed buffer.
     * Binding a 4K decoder to a stale 1280x720 holder produced a running codec
     * with no first frame on the phone. Reset to the layout size before the new
     * player attaches; the real videoSize is pinned only after it is known.
     */
    fun resetVideoSize(pin: Pair<Int, Int>? = null) {
        val nextPin = pin?.takeIf { forceSurface && it.first > 0 && it.second > 0 }
        videoWidth = 0
        videoHeight = 0
        if (nextPin != null) {
            // A103：已确认 4K 的频道换线路时不退回 1080p。旧逻辑在这里
            // setSizeFromLayout()，holder 先被设回布局尺寸、随后才钉回 4K，
            // 中间那一次错误配置就是 MS_OMX_HEVCDEC Error Code 的来源。
            pinnedSize = nextPin
            applyPin(nextPin, "reset")
        } else {
            if (pinnedSize == null && appliedPin == null) { requestLayout(); return }
            pinnedSize = null
            applyPin(null, "reset")
        }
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
        revealed = false
        visibility = if (hideUntilFrame) View.INVISIBLE else View.VISIBLE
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
     * 首帧回调之后回读一小块像素，确认屏幕上是否真的有画面。
     *
     * 有些解码器（雷电模拟器的 4K HEVC、能力边缘的盒子）会正常初始化、正常回
     * onRenderedFirstFrame，但硬件根本没出像素：ExoPlayer 认为播放成功，用户看到
     * 的却是全黑。这种"假出画"在日志里和正常起播一模一样，只能靠回读像素识别。
     *
     * 只抓中心 240x135：整帧 4K ARGB 要 33MB，每台都抓一次会把播放器拖进 GC。
     * 回调参数 true 表示判定为全黑；任何取图失败都按"有画面"处理，避免把
     * 取不到像素当成黑屏去误杀正常台。
     */
    fun probeBlank(done: (Boolean) -> Unit) {
        if (probeUnreadable) {
            done(false)
            return
        }
        if (hostMode == true) {
            val bitmap = runCatching { texture.getBitmap(SAMPLE_W, SAMPLE_H) }.getOrNull()
            if (bitmap == null) {
                done(false)
                return
            }
            val zero = allZero(bitmap)
            if (zero) probeUnreadable = true
            val blank = !zero && mostlyBlack(bitmap)
            val stats = probeStats(bitmap)
            runCatching { Log.w("ZapProbe", "host=texture blank=$blank zero=$zero $stats") }
            bitmap.recycle()
            done(blank)
            return
        }
        val view = surface
        // PixelCopy.request 是 API 26 才有的；写 N(24) 会让 Android 7.0/7.1 直接 NoSuchMethodError。
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
            done(false)
            return
        }
        val frame = runCatching { view.holder.surfaceFrame }.getOrNull()
        if (frame == null || frame.width() <= 0 || frame.height() <= 0) {
            done(false)
            return
        }
        val w = minOf(SAMPLE_W, frame.width())
        val h = minOf(SAMPLE_H, frame.height())
        val left = frame.left + (frame.width() - w) / 2
        val top = frame.top + (frame.height() - h) / 2
        val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        runCatching {
            PixelCopy.request(
                view,
                Rect(left, top, left + w, top + h),
                bitmap,
                { result ->
                    if (result == PixelCopy.SUCCESS) {
                        val zero = allZero(bitmap)
                        if (zero) probeUnreadable = true
                        val blank = !zero && mostlyBlack(bitmap)
                        val stats = probeStats(bitmap)
                        runCatching { Log.w("ZapProbe", "host=surface result=$result blank=$blank zero=$zero $stats") }
                        bitmap.recycle()
                        done(blank)
                    } else {
                        runCatching { Log.w("ZapProbe", "host=surface result=$result blank=false") }
                        bitmap.recycle()
                        done(false)
                    }
                },
                Handler(Looper.getMainLooper()),
            )
        }.onFailure {
            bitmap.recycle()
            done(false)
        }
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
     * one video layer. Always clear a pinned 4K buffer so the next attach
     * (often 1080p) does not inherit a black fixed-size surface.
     */
    fun releaseLayer() {
        dropPlayer()
        revealed = false
        visibility = View.GONE
        surface.alpha = 1f
        texture.alpha = 1f
        videoWidth = 0
        videoHeight = 0
        pinnedSize = null
        frameRateHint = 0f
        if (appliedFrameRate != null) {
            runCatching {
                // clearFrameRate 是 34 才有，setFrameRate 是 30 才有；30 以下什么都不用清。
                if (Build.VERSION.SDK_INT >= 34) surface.holder.surface.clearFrameRate()
                else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    surface.holder.surface.setFrameRate(0f, android.view.Surface.FRAME_RATE_COMPATIBILITY_DEFAULT)
                }
            }
        }
        appliedFrameRate = null
        applyPin(null, "release")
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
        hostMode = null
        syncHost()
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
        // 4K 必须留在 SurfaceView（与 1.4.60 一致）：TextureView 会让每帧 3840x2160
        // 的 buffer 多走一次 GPU 拷贝；4K 的填充模式由 playerResizeMode 改成裁切，
        // 这样 codec surface 也能填满画面。
        val wantTexture = !forceSurface && (preferTexture || resizeMode == RESIZE_FILL)
        // A destroyed/recreated SurfaceView is not usable yet. Leave the player
        // attached and let surfaceCreated() call back into syncHost() when valid.
        if (!wantTexture && !surface.holder.surface.isValid) return
        if (!wantTexture) {
            // A229：尺寸已经由 configure()/reset 下发过时这里不再重复 setFixedSize。
            applyPin(pinnedSize, "syncHost")
        }
        android.util.Log.w("NextTvPlane", "syncHost texture=$wantTexture pinned=${pinnedSize?.let { "${it.first}x${it.second}" } ?: "none"}")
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
            applyFrameRateHint(force = true)
        }
        applyHostVisibility()
        requestLayout()
    }

    /**
     * A103 自愈第 1 档：重打一次尺寸，让视频层重新申请窗口。
     * 只动 holder，不碰播放器、不重新拉流。
     */
    fun rePinSize(pin: Pair<Int, Int>? = null): Boolean {
        val size = pin ?: pinnedSize ?: (videoWidth to videoHeight).takeIf { it.first > 0 && it.second > 0 }
        if (size == null) return false
        // A229：不再 setSizeFromLayout() + setFixedSize() 连做两次几何变更——
        // 那两次变更落在播放中的厂商视频层上，在 TCL 上会把 overlay 拆掉。
        // holder 已经钉在这个尺寸上时什么也不做（同尺寸重复下发本来就是空操作）。
        if (appliedPin == size) return true
        val ok = runCatching {
            applyPin(size, "rePin")
            requestLayout()
            appliedPin == size
        }.getOrDefault(false)
        if (ok) pinnedSize = size
        return ok
    }

    /**
     * A103 自愈第 2 档：把 surface 从播放器上摘下来再挂回去。media3 内部只重配
     * 渲染器，不产生任何新的 HTTP 请求，也不需要重建解码器。
     */
    fun reBindSurface(player: Player? = null): Boolean {
        val target = player ?: attachedPlayer ?: return false
        if (!surface.holder.surface.isValid) return false
        return runCatching {
            target.setVideoSurface(null)
            target.setVideoSurfaceView(surface)
            hostMode = false
            applyHostVisibility()
            true
        }.getOrDefault(false)
    }

    /**
     * A103 自愈第 3 档：换一个全新的 SurfaceView 交回同一个播放器。
     * 这是最后一根保险丝——只有它会在本地重建窗口，仍然不动播放器、不拉流。
     */
    fun rebuildSurface(player: Player? = null): Boolean {
        val target = player ?: attachedPlayer ?: return false
        val old = surface
        detachHost()
        runCatching { removeView(old) }
        val fresh = createSurface()
        surface = fresh
        appliedPin = null
        addView(fresh, 0, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        pinnedSize?.let { applyPin(it, "rebuild") }
        hostMode = null
        attachedPlayer = target
        syncHost()
        android.util.Log.w("NextTvPlane", "rebuildSurface new view pinned=${pinnedSize?.let { "${it.first}x${it.second}" } ?: "none"}")
        return true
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
