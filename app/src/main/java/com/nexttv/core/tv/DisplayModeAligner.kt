// SPDX-License-Identifier: GPL-3.0-only
// Next TV — Compose for TV implementation.
package com.nexttv.core.tv

import android.app.Activity
import android.util.Log
import kotlin.math.abs

/**
 * A103 P1：把显示模式对齐到素材帧率。
 *
 * CCTV4K / 苏州4K 这类频道是 50fps，而这台电视默认停在 1920×1080@60（modeId=2）。
 * 50fps 内容跑在 60Hz 上必然 3:2 抖动，和"解码塌陷"是两件事：前者修好了频率也不
 * 会自己消失。这里只改窗口偏好，不碰取流、不碰解码，离开播放页立刻恢复默认。
 */
internal object DisplayModeAligner {
    private const val TAG = "NextTvPlane"

    /** @return 一行可直接进日志的结果说明。 */
    fun align(activity: Activity?, uhd: Boolean): String {
        val window = activity?.window ?: return "no-window"
        val attrs = window.attributes
        if (!uhd) {
            if (attrs.preferredDisplayModeId == 0) return "default"
            attrs.preferredDisplayModeId = 0
            runCatching { window.attributes = attrs }
            Log.w(TAG, "display mode restored id=0")
            return "restored"
        }
        val display = runCatching { activity.windowManager.defaultDisplay }.getOrNull() ?: return "no-display"
        val modes: Array<android.view.Display.Mode> = runCatching { display.supportedModes }.getOrNull() ?: emptyArray()
        if (modes.isEmpty()) return "no-modes"
        // 先找 1920×1080@50，找不到再退"任意 1080p 上下的 50Hz"，最后才放弃。
        val exact = modes.firstOrNull {
            it.physicalWidth == 1920 && it.physicalHeight in 1080..1088 && abs(it.refreshRate - 50f) < 1f
        }
        val any50 = modes.firstOrNull {
            it.physicalWidth in 1280..1920 && it.physicalHeight in 720..1088 && abs(it.refreshRate - 50f) < 1f
        }
        val mode = exact ?: any50 ?: return "no-50hz"
        if (attrs.preferredDisplayModeId == mode.modeId) return "aligned-${mode.modeId}"
        attrs.preferredDisplayModeId = mode.modeId
        val ok = runCatching { window.attributes = attrs }.isSuccess
        Log.w(TAG, "display mode aligned id=${mode.modeId} ${mode.physicalWidth}x${mode.physicalHeight}@${mode.refreshRate} ok=$ok")
        return if (ok) "aligned-${mode.modeId}" else "align-failed"
    }
}