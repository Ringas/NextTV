// SPDX-License-Identifier: GPL-3.0-only
package com.nexttv

import com.nexttv.core.tv.bitrateCardText
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 码率卡的四档文案。
 *
 * 这里守的是「说过的话不能自相矛盾」：以前「清单没有 BANDWIDTH」和「画面没出来」都写
 * 「未出画」，于是在真的在播的画面上出现「未出画」；反过来也不能把实测速率冒充成清单码率。
 */
class BitrateCardTextTest {

    @Test
    fun `manifest bitrate wins over measured speed`() {
        assertEquals("8.0" to "Mbps · 当前轨道", bitrateCardText(8_000_000, null, 2_000_000_000L, rendered = true, uhdBlocked = false))
    }

    @Test
    fun `peak is appended when known`() {
        assertEquals("6.5" to "Mbps · 峰值 7.2", bitrateCardText(6_500_000, 7_200_000, null, rendered = true, uhdBlocked = false))
    }

    @Test
    fun `missing manifest bitrate falls back to measured speed`() {
        val (value, context) = bitrateCardText(0, null, 12_000_000L, rendered = true, uhdBlocked = false)
        assertEquals("12.0", value)
        assertEquals("Mbps · 实测", context)
    }

    @Test
    fun `no bitrate and no measurement is labelled as source omission`() {
        assertEquals("—" to "源未标注", bitrateCardText(0, null, null, rendered = true, uhdBlocked = false))
    }

    @Test
    fun `nothing rendered stays not-yet-drawn`() {
        assertEquals("—" to "未出画", bitrateCardText(0, null, null, rendered = false, uhdBlocked = false))
        // UHD 被拦下时即便有实测速率也不能报数：画面根本没出来。
        assertEquals("—" to "未出画", bitrateCardText(0, null, 12_000_000L, rendered = false, uhdBlocked = true))
    }
}