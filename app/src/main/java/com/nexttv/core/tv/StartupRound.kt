package com.nexttv.core.tv

/**
 * 分轮快速失败（起播与预热方案 规则 2）。
 *
 * 一次起播不再用「一个固定超时」等到底，而是按轮次递进：
 * 第 1 轮 0.7 s → 第 2 轮 1.2 s → 第 3 轮 2.5 s → 之后回到完整耐心。
 * 窗口还会跟着当天网关表现自动放宽/收紧：取最近十几次首包耗时的中位数 × 2.5，
 * 夹在 0.7～2.5 s 之间。网关今天整体慢，第一轮就自动变宽，不会把好线路当坏线路。
 *
 * 这里只有纯计算与一个很短的采样窗口，不碰网络、不碰播放器，方便单测。
 */
internal object StartupRound {
    /** 快速失败一共三轮，三轮都等不到就交回「完整耐心」的看门狗。 */
    const val MAX_ROUNDS = 3

    private const val SAMPLE_CAP = 16
    private const val MIN_WINDOW_MS = 700L
    private const val MAX_WINDOW_MS = 2_500L

    /** 三轮的基准窗口：0.7 s / 1.2 s / 2.5 s。 */
    private val BASE_WINDOWS_MS = longArrayOf(700L, 1_200L, 2_500L)

    private val samples = ArrayDeque<Long>()

    /** 记一次首包耗时（毫秒），用于自适应窗口。0 或负值直接忽略。 */
    @Synchronized
    fun recordFirstByte(ms: Long) {
        if (ms <= 0L) return
        samples.addLast(ms)
        while (samples.size > SAMPLE_CAP) samples.removeFirst()
    }

    /**
     * 当天的第一轮窗口：中位数 × 2.5，夹在 0.7～2.5 s。
     * 样本不足三条时不下结论，直接用基准 0.7 s。
     */
    @Synchronized
    fun adaptiveWindow(): Long {
        if (samples.size < 3) return BASE_WINDOWS_MS[0]
        val sorted = samples.sorted()
        val median = sorted[sorted.size / 2]
        return (median * 5 / 2).coerceIn(MIN_WINDOW_MS, MAX_WINDOW_MS)
    }

    /**
     * 第 [round] 轮的等待窗口（round 从 0 开始）。
     * 第一轮用自适应值，后两轮按同一比例放大但不超过基准的 2.5 s 上限；
     * 超出轮次返回 [Long.MAX_VALUE]，表示「不再快速失败」。
     */
    fun windowFor(round: Int): Long {
        if (round <= 0) return adaptiveWindow()
        if (round >= MAX_ROUNDS) return Long.MAX_VALUE
        val scale = adaptiveWindow()
        val scaled = BASE_WINDOWS_MS[round] * scale / BASE_WINDOWS_MS[0]
        return scaled.coerceIn(BASE_WINDOWS_MS[round], MAX_WINDOW_MS)
    }

    @Synchronized
    fun sampleCount(): Int = samples.size

    @Synchronized
    fun reset() {
        samples.clear()
    }
}