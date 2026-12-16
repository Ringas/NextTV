// SPDX-License-Identifier: GPL-3.0-only
// Next TV — Compose for TV implementation.
package com.nexttv.core.tv

import java.util.Locale

/**
 * A227：在**解码器绑定 Surface 之前**判断这条线路是不是超高清。
 *
 * 这是 A103 那条结论的另一半：4K 的 Surface 必须在 `attachPlayer()` 之前就钉成
 * 3840×2160（或 7680×4320），否则解码器会先按 1080p 绑一次、之后再改，厂商视频层
 * 在这条错误配置上直接失效，只剩 GPU 合成（9–10 fps），改尺寸那一刻还会黑一下。
 *
 * A103 当时只靠「这条线路历史解出过 4K」来预判，历史为空（新源第一次播 CCTV4K）
 * 就退回 1080p——本轮电视日志正是这样：
 * `surfaceCreated pinned=none → 首帧 → pin learned 3840x2160 → configure`.
 *
 * 这里补两个不依赖历史的确定性信号：
 * 1. 清单里声明的分辨率（`x-resolution` / 台名里的 2160p、4K）；
 * 2. 台名 / 线路名里写明的 4K / 8K / UHD。
 *
 * 只影响"钉多大的 Surface"，**不参与频道身份与合并**（CCTV4K 与 CCTV4 仍然是两张卡）。
 */
internal object UhdPinHint {
    val UHD_4K: Pair<Int, Int> = 3840 to 2160
    val UHD_8K: Pair<Int, Int> = 7680 to 4320

    /** @return 需要预钉的像素，null 表示这条线路没有超高清迹象。 */
    fun resolve(channelName: String?, routeName: String?, declaredResolution: String? = null): Pair<Int, Int>? {
        declared(declaredResolution)?.let { return it }
        val text = "${channelName.orEmpty()} ${routeName.orEmpty()}".lowercase(Locale.ROOT)
        if (text.isBlank()) return null
        if ("8k" in text || "4320" in text) return UHD_8K
        if ("4k" in text || "uhd" in text || "2160" in text) return UHD_4K
        return null
    }

    private fun declared(declared: String?): Pair<Int, Int>? {
        val text = declared?.trim()?.lowercase(Locale.ROOT).orEmpty()
        if (text.isEmpty()) return null
        val match = Regex("(\\d{3,5})\\s*[x×*]\\s*(\\d{3,5})").find(text)
        if (match != null) {
            val width = match.groupValues[1].toIntOrNull() ?: 0
            val height = match.groupValues[2].toIntOrNull() ?: 0
            if (width >= 7680 || height >= 4320) return UHD_8K
            if (width >= 3840 || height >= 2160) return UHD_4K
            return null
        }
        if ("8k" in text || "4320p" in text) return UHD_8K
        if ("4k" in text || "uhd" in text || "2160p" in text) return UHD_4K
        return null
    }
}