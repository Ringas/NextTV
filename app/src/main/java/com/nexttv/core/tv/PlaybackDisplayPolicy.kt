// SPDX-License-Identifier: GPL-3.0-only
package com.nexttv.core.tv

import android.content.Context
import android.hardware.display.DisplayManager
import android.os.Build
import android.view.Display
import android.view.WindowManager
import kotlin.math.ceil

internal data class VideoDisplayLimit(val width: Int, val height: Int, val maxFrameRate: Int)

/**
 * What HDR the panel actually declares. This decides whether HLG/HDR10 content
 * can be shown as HDR or only as a tone-mapped SDR picture; it is recorded on
 * every tune so a colour complaint can be answered from the log instead of
 * guessed. A route cannot be classified by HDR on its own: the playlist carries
 * no HDR flag, only a declared resolution.
 */
internal fun displayHdrLabel(context: Context): String {
    // HdrCapabilities 是 API 24 才有的；Android 6.0 一律当 SDR。
    val types = if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) emptySet<Int>() else runCatching {
        val display = (context.getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager)
            ?.getDisplay(Display.DEFAULT_DISPLAY)
        display?.hdrCapabilities?.supportedHdrTypes?.toSet().orEmpty()
    }.getOrDefault(emptySet())
    val labels = buildList {
        if (android.view.Display.HdrCapabilities.HDR_TYPE_HDR10 in types) add("hdr10")
        if (android.view.Display.HdrCapabilities.HDR_TYPE_HLG in types) add("hlg")
        if (android.view.Display.HdrCapabilities.HDR_TYPE_HDR10_PLUS in types) add("hdr10+")
        if (android.view.Display.HdrCapabilities.HDR_TYPE_DOLBY_VISION in types) add("dv")
    }
    return labels.joinToString("/").ifEmpty { "none" }
}

/**
 * 当前 Android UI 层显示模式（如 1920x1080@60），仅用于日志 uiDisp 与播放详情的「UI 模式」。
 *
 * 它 **不代表视频输出分辨率**：TCL/MTK 这类机型面板是 4K（vendor.display-size=3840x2160），
 * 但 DisplayManager 只暴露 1080p 模式，4K 视频由厂商 video plane 直接送屏（HWC overlay），
 * 绕开 GPU 合成。实测证据：播放 4K 时 UI 仍是 1920x1080，而 SurfaceFlinger 里视频层
 * geomBufferSize=[0 0 3840 2160]、composition type=DEVICE、surface frameRate=50。
 * 所以看到 1080p 不要当成「4K 没生效」或「画面不清晰」。
 */
internal fun currentDisplayModeLabel(context: Context): String {
    val mode = runCatching {
        (context.getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager)
            ?.getDisplay(Display.DEFAULT_DISPLAY)
            ?.mode
    }.getOrNull() ?: return "unknown"
    return displayModeText(mode.physicalWidth, mode.physicalHeight, mode.refreshRate)
}

/** 4K and above. Keep this definition in one place so probes/preload/surface agree. */
internal fun isUhdVideo(width: Int, height: Int): Boolean =
    height >= 2160 || width >= 3840

/**
 * Matches the host actually chosen in [PlaybackVideoSurface] / [AspectRatioVideoLayout]:
 * emulator or software decode → TextureView; 填充 without pinned UHD surface → TextureView;
 * otherwise SurfaceView.
 */
internal fun playbackRenderHostLabel(aspect: Int, uhd: Boolean, softwareDecoder: Boolean): String {
    val emulator = LaunchPolicy.isEmulator()
    val forceSurface = uhd && !emulator && !softwareDecoder
    val preferTexture = emulator
    val wantTexture = !forceSurface && (preferTexture || aspect == ASPECT_FILL)
    return if (wantTexture) "TextureView" else "SurfaceView"
}

/**
 * Highest display mode the TV advertises, not the UI's logical dp size.
 *
 * Android TV often runs its UI at 1080p while the panel supports 4K. Using
 * [android.util.DisplayMetrics] would therefore keep a fixed 1080p ceiling and
 * defeat 4K playback. [android.view.Display.getSupportedModes] exposes the real
 * physical modes; fall back to the current display only when a device does not
 * report any modes.
 */
internal fun videoDisplayLimit(context: Context): VideoDisplayLimit {
    // PlaybackSession holds an application context; Context.getDisplay() is
    // often null there. Resolve the physical TV display via DisplayManager.
    val display = runCatching {
        (context.getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager)
            ?.getDisplay(Display.DEFAULT_DISPLAY)
            ?: (context.getSystemService(Context.WINDOW_SERVICE) as WindowManager).defaultDisplay
    }.getOrNull()
    val modes = runCatching { display?.supportedModes?.toList().orEmpty() }.getOrDefault(emptyList())
    val best = modes.maxWithOrNull(
        compareBy<android.view.Display.Mode>(
            { it.physicalWidth.toLong() * it.physicalHeight.toLong() },
            { it.physicalWidth.toLong() },
        ),
    )
    val metrics = context.resources.displayMetrics
    val width = best?.physicalWidth?.takeIf { it > 0 } ?: metrics.widthPixels.coerceAtLeast(1)
    val height = best?.physicalHeight?.takeIf { it > 0 } ?: metrics.heightPixels.coerceAtLeast(1)
    val maxRefresh = modes.map { it.refreshRate }.filter { it > 0f }.maxOrNull() ?: 60f
    return VideoDisplayLimit(
        width = width,
        height = height,
        maxFrameRate = ceil(maxRefresh).toInt().coerceIn(24, 240),
    )
}

/** 4K 解码输出塌陷（解码输入满帧率但输出只有 9–10fps、渲染端成批丢帧）时的处置动作。 */
internal enum class UhdCollapseAction { NONE, PLANE_RECOVERY, DOWNGRADE }

/**
 * 4K 解码输出塌陷的处置规则：前 3 次只做本地视频层自愈（不拉流），
 * 3 次后仍塌陷则自动降档到次一档线路（如 4K→1080p），每次换台最多降一次。
 */
internal object UhdCollapsePolicy {
    const val BURST_FRAMES = 40
    const val BURST_WINDOW_MS = 3_000L
    const val COOLDOWN_MS = 8_000L
    const val MIN_BUFFERED_MS = 3_000L
    const val MAX_PLANE_RECOVERIES = 3

    fun isCollapseBurst(droppedFrames: Int, elapsedMs: Long): Boolean =
        droppedFrames >= BURST_FRAMES && elapsedMs <= BURST_WINDOW_MS

    fun decide(
        uhd: Boolean,
        foreground: Boolean,
        replay: Boolean,
        bufferedMs: Long,
        sinceLastMs: Long,
        planeRecoveries: Int,
        alreadyDowngraded: Boolean,
    ): UhdCollapseAction {
        if (!uhd || !foreground || replay) return UhdCollapseAction.NONE
        if (sinceLastMs < COOLDOWN_MS) return UhdCollapseAction.NONE
        if (bufferedMs < MIN_BUFFERED_MS) return UhdCollapseAction.NONE
        if (planeRecoveries < MAX_PLANE_RECOVERIES) return UhdCollapseAction.PLANE_RECOVERY
        if (alreadyDowngraded) return UhdCollapseAction.NONE
        return UhdCollapseAction.DOWNGRADE
    }
}
