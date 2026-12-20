// SPDX-License-Identifier: GPL-3.0-only
package com.nexttv

import android.graphics.Bitmap
import android.graphics.Color
import com.nexttv.core.tv.artworkNeedsPlate
import com.nexttv.core.tv.artworkPlateColor
import androidx.compose.ui.graphics.toArgb
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * 「浅色主题下这张台标需不需要彩色底板」的判据。
 *
 * 判错的代价是双向的：白台标不留底板就看不见；彩色台标留了底板就会在卡片上多出一圈
 * 色边（这正是本轮要修的那个观感问题）。
 */
@RunWith(RobolectricTestRunner::class)
class BrightArtworkTest {

    private fun bitmap(fill: (Int, Int) -> Int): Bitmap {
        val bmp = Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888)
        for (y in 0 until 32) for (x in 0 until 32) bmp.setPixel(x, y, fill(x, y))
        return bmp
    }

    @Test
    fun `white on transparent counts as bright`() {
        // 只画中间一块白色文字，其余透明——最常见的台标形态。
        val bmp = bitmap { x, y -> if (x in 8..24 && y in 12..20) Color.WHITE else Color.TRANSPARENT }
        assertTrue(bmp.artworkNeedsPlate())
    }

    @Test
    fun `saturated colour logo does not count as bright`() {
        val bmp = bitmap { _, _ -> Color.rgb(0xC0, 0x1B, 0x22) }
        assertFalse(bmp.artworkNeedsPlate())
    }

    @Test
    fun `white plate with coloured mark is not bright overall`() {
        // 白底 + 中间彩色标记：平均亮度被彩色区拉低，不该占一整块彩色底板。
        val bmp = bitmap { x, y -> if (x in 6..26 && y in 6..26) Color.rgb(0x1D, 0x4F, 0x9E) else Color.WHITE }
        assertFalse(bmp.artworkNeedsPlate())
    }

    @Test
    fun `fully transparent logo is never bright`() {
        assertFalse(bitmap { _, _ -> Color.TRANSPARENT }.artworkNeedsPlate())
    }
}
/** 台标自带底板色的量取：这决定「卡片那块用什么底色铺满」。 */
@RunWith(RobolectricTestRunner::class)
class ArtworkPlateColorTest {

    private fun bitmap(fill: (Int, Int) -> Int): Bitmap {
        val bmp = Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888)
        for (y in 0 until 32) for (x in 0 until 32) bmp.setPixel(x, y, fill(x, y))
        return bmp
    }

    @Test
    fun `black plate logo reports its own black`() {
        val bmp = bitmap { x, y -> if (x in 10..22 && y in 12..20) Color.WHITE else Color.BLACK }
        val plate = bmp.artworkPlateColor()
        assertNotNull(plate)
        assertEquals(Color.BLACK, plate!!.toArgb())
    }

    @Test
    fun `transparent logo reports nothing`() {
        assertNull(bitmap { x, y -> if (x in 8..24 && y in 12..20) Color.WHITE else Color.TRANSPARENT }.artworkPlateColor())
    }

    @Test
    fun `gradient corners are not treated as a plate`() {
        val bmp = bitmap { x, _ -> Color.rgb(x * 7, 40, 200 - x * 3) }
        assertNull(bmp.artworkPlateColor())
    }
}
