// SPDX-License-Identifier: GPL-3.0-only
package com.nexttv.core.tv

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 保留层必须带身份。
 *
 * 回归点：r37 之前按 `painted`（这层有没有过一帧）挑保留层，换台慢/失败/被打断时
 * 旧层会带着两台之前那个频道的画面继续 painted=true，切 4K 时就把那个非 4K 台的
 * 画面当「上一台」保了下来。现在只有 frameGen == 观众正在看的那一代才准许保留，
 * 否则返回 -1（交给台标卡）。
 */
class RetainableSlotTest {

    @Test
    fun `cold start has no trusted generation`() {
        assertEquals(-1, retainableSlot(-1, -1, -1))
        assertEquals(-1, retainableSlot(-1, 0, 5))
    }

    @Test
    fun `the layer holding the watched generation wins`() {
        // 观众在看第 7 代：不管它在 L0 还是 L1，都必须选中它。
        assertEquals(0, retainableSlot(7, 7, -1))
        assertEquals(1, retainableSlot(7, -1, 7))
        // 另一层还留着更早的一代，不影响选择。
        assertEquals(1, retainableSlot(7, 6, 7))
        assertEquals(0, retainableSlot(7, 7, 6))
    }

    @Test
    fun `stale frames are never retained even when the layer still looks painted`() {
        // 关键回归：两层都“有画面”，但都不是观众正在看的那一代
        // （典型场景：第 7 跳 4K 卡住没出帧，屏上还是第 5 台的非 4K 画面）。
        assertEquals(-1, retainableSlot(7, 5, 4))
        assertEquals(-1, retainableSlot(7, -1, -1))
    }

    @Test
    fun `generation zero is a real identity, not a sentinel`() {
        // 第 0 代是冷启动的第一台，必须和 -1（无帧）区分开。
        assertEquals(0, retainableSlot(0, 0, -1))
        assertEquals(1, retainableSlot(0, -1, 0))
        assertEquals(-1, retainableSlot(0, -1, -1))
    }
}
