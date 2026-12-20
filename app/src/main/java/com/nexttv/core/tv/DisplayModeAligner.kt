// SPDX-License-Identifier: GPL-3.0-only
// Next TV — Compose for TV implementation.
package com.nexttv.core.tv

import com.nexttv.core.log.LogTags

import android.app.Activity
import android.os.Build
import android.util.Log
import kotlin.math.abs
import java.util.Locale

/** 一个物理显示模式（只保留对齐需要的字段，方便单测）。 */
internal data class DisplayModeOption(
    val id: Int,
    val width: Int,
    val height: Int,
    val refreshRate: Float,
)

/**
 * A103 P1：把显示模式对齐到素材帧率。
 *
 * 历史实现只找 1920×1080@50 / 720–1080p 的 50Hz：4K 频道一开播，原生 4K 电视
 * 反而被从 4K 输出切到 1080p50。Surface buffer 钉的是 3840×2160，窗口却是
 * 1920×1080@50，HWC 只能缩放；模式切换本身还会重建 Surface，在 TCL 上最容易
 * 拆掉厂商视频层（黑屏/花屏/10fps）。
 *
 * 现在的规则：
 *  - 4K 只考虑 3840×2160 模式，按实际素材帧率匹配 4K@50/60，绝不降级到 1080p；
 *  - 找不到匹配的 4K 模式就保持电视原生模式（preferredDisplayModeId = 0）；
 *  - TCL Android 11 的视频层对显示模式切换最敏感，直接不切，保持原生模式。
 */
internal object DisplayModeAligner {
    private const val TAG = LogTags.PLANE

    /**
     * TCL Android 11（Q10K 等）的视频层在显示模式切换/几何变更时容易丢 overlay，
     * 默认不切显示模式；其余设备才按帧率对齐 4K@50/60。
     */
    internal fun keepsNativeMode(
        sdk: Int = Build.VERSION.SDK_INT,
        maker: String = "${Build.MANUFACTURER} ${Build.BRAND}",
    ): Boolean = sdk <= Build.VERSION_CODES.R && maker.uppercase(Locale.ROOT).contains("TCL")

    /**
     * 4K 播放时应选的显示模式；返回 null 表示没有匹配的 4K 模式，保持原生模式。
     *
     * 只接受宽度 ≥3840 且高度 ≥2160 的模式；1080p/720p 永远不会被选中。
     * 帧率未知（≤0）时按 50fps 素材优先（CCTV4K/苏州4K 等 4K 频道都是 50fps）。
     */
    fun chooseUhdMode(modes: List<DisplayModeOption>, frameRate: Float): DisplayModeOption? {
        val uhdModes = modes.filter { it.width >= 3840 && it.height >= 2160 && it.refreshRate > 0f }
        if (uhdModes.isEmpty()) return null
        val fps = frameRate.takeIf { it.isFinite() && it > 0f } ?: 50f
        // 直接匹配（50fps→50Hz、60fps→60Hz）；25/30fps 素材按倍频匹配（50/60Hz）。
        val exact = uhdModes.filter { abs(it.refreshRate - fps) < 1f }
        val doubled = uhdModes.filter { abs(it.refreshRate - fps * 2f) < 1f }
        val candidates = exact.ifEmpty { doubled }
        if (candidates.isEmpty()) return null
        // 同刷新率下优先 3840×2160（面板原生），其次取较小的（4096×2160 是 DCI）。
        return candidates.minWithOrNull(
            compareBy<DisplayModeOption> { it.width }.thenBy { it.height }.thenBy { it.id },
        )
    }

    /** @return 一行可直接进日志的结果说明。 */
    fun align(activity: Activity?, uhd: Boolean, frameRate: Float = 0f): String {
        val window = activity?.window ?: return "no-window"
        val attrs = window.attributes
        if (!uhd) {
            if (attrs.preferredDisplayModeId == 0) return "default"
            attrs.preferredDisplayModeId = 0
            runCatching { window.attributes = attrs }
            Log.w(TAG, "display mode restored id=0")
            return "restored"
        }
        if (keepsNativeMode()) {
            if (attrs.preferredDisplayModeId == 0) return "native-keep"
            attrs.preferredDisplayModeId = 0
            runCatching { window.attributes = attrs }
            Log.w(TAG, "display mode kept native (tcl android ${Build.VERSION.RELEASE})")
            return "native-keep"
        }
        val display = runCatching { activity.windowManager.defaultDisplay }.getOrNull() ?: return "no-display"
        val modes: List<DisplayModeOption> = runCatching {
            display.supportedModes.map {
                DisplayModeOption(it.modeId, it.physicalWidth, it.physicalHeight, it.refreshRate)
            }
        }.getOrNull().orEmpty()
        if (modes.isEmpty()) return "no-modes"
        val mode = chooseUhdMode(modes, frameRate)
        if (mode == null) {
            // 没有匹配的 4K 模式：保持电视原生模式，绝不降级到 1080p。
            if (attrs.preferredDisplayModeId != 0) {
                attrs.preferredDisplayModeId = 0
                runCatching { window.attributes = attrs }
                Log.w(TAG, "display mode restored id=0 (no 4k match fps=$frameRate)")
                return "no-4k-mode-restored"
            }
            Log.w(TAG, "display mode kept native (no 4k match fps=$frameRate)")
            return "no-4k-mode"
        }
        // 原生模式已经是目标 4K 模式时不再下发窗口偏好，避免一次无意义的 Surface 重建。
        val currentId = runCatching { display.mode?.modeId }.getOrNull()
        if (attrs.preferredDisplayModeId == mode.id ||
            (attrs.preferredDisplayModeId == 0 && currentId == mode.id)
        ) {
            return "aligned-${mode.id}"
        }
        attrs.preferredDisplayModeId = mode.id
        val ok = runCatching { window.attributes = attrs }.isSuccess
        Log.w(TAG, "display mode aligned id=${mode.id} ${mode.width}x${mode.height}@${mode.refreshRate} fps=$frameRate ok=$ok")
        return if (ok) "aligned-${mode.id}" else "align-failed"
    }
}
