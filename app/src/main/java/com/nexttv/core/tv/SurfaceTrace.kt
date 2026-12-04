// SPDX-License-Identifier: GPL-3.0-only
package com.nexttv.core.tv

/**
 * Last few video-layer hand-off events, surfaced through the runtime
 * diagnostics dump. Logcat is stripped by R8 in release builds, so the only
 * reliable window into the surface state on a device is dumpsys.
 */
internal object SurfaceTrace {
    @Volatile
    private var text: String = "-"

    fun set(value: String) {
        text = value
    }

    fun append(value: String) {
        text = "$text|$value"
        if (text.length > 220) text = text.takeLast(220)
    }

    val value: String get() = text
}
