// SPDX-License-Identifier: GPL-3.0-only
package com.nexttv.core.tv

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 只有「双方都是 4K」才允许在起播前释放旧解码器。
 *
 * 旧实现只看 `targetUhd`，于是 1080→4K 也把旧的放掉。旧台是 1080，根本不占
 * MT5879 的 UHD 硬解块，放掉它没有任何收益，却让旧图层失去生产者 ——
 * SurfaceFlinger 0.2–0.3 s 内丢掉最后一帧，而新 4K 首帧要 1–2 s，中间就是
 * 用户看到的「换台黑 1 秒」。
 */
class EarlyDecoderReleaseTest {
    @Test
    fun uhdToUhdMustReleaseEarly() {
        assertTrue(needsEarlyDecoderRelease(true, true))    // 4K -> 4K：单 UHD 解码块
    }

    @Test
    fun hdToUhdMustKeepOutgoingDecoder() {
        // 关键回归点：旧台 1080/720 不占 UHD 块，必须留着保帧。
        assertFalse(needsEarlyDecoderRelease(true, false))  // 1080/720 -> 4K
    }

    @Test
    fun uhdToHdMustKeepOutgoingDecoder() {
        assertFalse(needsEarlyDecoderRelease(false, true))  // 4K -> 1080/720
    }

    @Test
    fun sameClassSdrNeverReleases() {
        assertFalse(needsEarlyDecoderRelease(false, false)) // 720 <-> 1080 同类
    }
}
