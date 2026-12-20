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

/**
 * 浅色主题下这张台标需不需要彩色底板。
 *
 * 两种台标不能一视同仁：白字透明 PNG 压在白卡上会消失，必须给底板；而自带整块
 * 底板（白底/黑底）的台标本身就有对比，再套一层彩色底板就变成卡片上一圈色边。
 * 所以只有「亮 + 有透明边」才算需要。判定只看不透明像素。
 */
internal fun Bitmap.artworkNeedsPlate(bright: Int = 190, plateCoverage: Float = .85f): Boolean {
    var hits = 0
    var kept = 0
    var sum = 0
    FrameSamples.forEachPixel(this, 12, 12) { pixel ->
        if (Color.alpha(pixel) >= 32) {
            kept++
            val luma = FrameSamples.luma(pixel)
            sum += luma
            if (luma >= bright) hits++
        }
    }
    val sampled = 144
    if (kept < sampled * .02f) return false
    if (kept >= sampled * plateCoverage) return false
    // 亮像素占"有内容像素"的多数才算亮：只要有几个白点的彩色台标不算。
    return hits * 2 >= kept && sum / kept >= bright * .8
}

/**
 * 台标自带的底板色（边框一圈以同一种颜色为多数时返回它，否则返回 null）。
 *
 * 用途是让「台标四周那圈呼吸边」不再显形：多数台标本身就是一块不透明的 16:9 图
 * （黑底白字、白底彩标），铺在深色面板上正好吻合，铺在浅色卡片上就会多出一圈白边。
 * 与其按主题猜，不如量它自己的边框：台标是什么底色，卡片那块就用什么底色。
 *
 * 只看边框而不是四角——四角常被圆角、角标吃掉，边框才是「这块图的底色」。
 * 边框透明（透明 PNG）或颜色分散（渐变、满幅图案）时不做猜测，交给调用方按主题兜底。
 */
internal fun Bitmap.artworkPlateColor(): androidx.compose.ui.graphics.Color? {
    val samples = ArrayList<Int>(48)
    fun push(pixel: Int) {
        if (Color.alpha(pixel) >= 224) samples.add(pixel)
    }
    val steps = 10
    for (i in 0 until steps) {
        val x = FrameSamples.center(i, steps, width)
        push(getPixel(x, 0))
        push(getPixel(x, height - 1))
    }
    for (j in 0 until steps) {
        val y = FrameSamples.center(j, steps, height)
        push(getPixel(0, y))
        push(getPixel(width - 1, y))
    }
    if (samples.size < 8) return null
    // 24 一档量化后取最多的那一簇，避免压缩噪点把同一种黑拆成几十种黑。
    val buckets = samples.groupBy { (Color.red(it) / 24 shl 16) or (Color.green(it) / 24 shl 8) or (Color.blue(it) / 24) }
    val best = buckets.maxByOrNull { it.value.size }?.value ?: return null
    if (best.size * 100 / samples.size < 55) return null
    val r = best.sumOf { Color.red(it) } / best.size
    val g = best.sumOf { Color.green(it) } / best.size
    val b = best.sumOf { Color.blue(it) } / best.size
    return androidx.compose.ui.graphics.Color(r, g, b)
}
