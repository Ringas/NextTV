package com.nexttv.core.tv

import android.graphics.Bitmap
import android.graphics.Color

/**
 * 视频帧回读的采样约定：网格取**每格中心**，亮度用 BT.601 加权。
 *
 * 这套「取哪些点、亮度怎么算」原先是三段几乎一样的循环，分别写在
 * 出画体检（probeStats）、空 buffer 判定（allZero）和黑场判定（mostlyBlack）里。
 * 三份抄完的结果是：想调采样密度要改三处，漏一处就会出现「体检说 8×6、
 * 判定说 24×14」这种自相矛盾的日志。
 *
 * 这里只放约定本身，不放阈值——阈值是各判定自己的事，别合并。
 */
internal object FrameSamples {
    /** 网格上第 [index] 个格子的中心坐标。 */
    fun center(index: Int, count: Int, size: Int): Int =
        ((index + 0.5f) / count * size).toInt().coerceIn(0, size - 1)

    /** BT.601 亮度：0..255。 */
    fun luma(pixel: Int): Int =
        (Color.red(pixel) * 299 + Color.green(pixel) * 587 + Color.blue(pixel) * 114) / 1000

    /** 逐格中心遍历，回调拿到的是像素值而不是坐标，调用方不必再算坐标。 */
    inline fun forEachPixel(bitmap: Bitmap, cols: Int, rows: Int, visit: (pixel: Int) -> Unit) {
        for (r in 0 until rows) {
            val y = center(r, rows, bitmap.height)
            for (c in 0 until cols) {
                visit(bitmap.getPixel(center(c, cols, bitmap.width), y))
            }
        }
    }
}