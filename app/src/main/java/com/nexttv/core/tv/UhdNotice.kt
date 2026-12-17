package com.nexttv.core.tv

/**
 * 4K / 8K 起播时的三句话（观众看到的人话，不是技术码）。
 *
 * 背景：能力不足的设备在 4K HEVC 上可能解码器起不来或出不了首帧，8K 更是很多
 * 设备根本没有解码器。以前这段时间屏幕上一句话都没有，观众以为按键没生效。
 * 这里固定三档提示：
 *
 * 1. [waiting]：还在起播，先给一句「慢，正在等」，不让黑屏变成无信息；
 * 2. [routeSlow]：这一条线路明显没反应，准备换一条（马上会被新状态覆盖）；
 * 3. [deviceUnsupported]：硬解和允许的软解都试过仍出不了画面，如实说这台设备
 *    解不出来。
 */
internal object UhdNotice {
    /** 超高清起播超过这么久还没画面，就先给一句等待提示。 */
    const val WAIT_NOTICE_MS = 8_000L

    private const val UHD_8K_HEIGHT = 4000

    fun isEightK(height: Int): Boolean = height >= UHD_8K_HEIGHT

    /** 「4K 起播较慢，请稍候」。 */
    fun waiting(height: Int): String =
        if (isEightK(height)) "8K 起播较慢，请稍候" else "4K 起播较慢，请稍候"

    /** 「这条线路起播太慢，正在换一条」。 */
    fun routeSlow(height: Int): String =
        if (isEightK(height)) "8K 线路较慢，正在切换" else "4K 线路较慢，正在切换"

    /**
     * 「这台设备解不出这个超高清画质」。4K / 8K 和所有设备都用同一句：
     * 观众只需要知道「这台放不出超高清」和「换台或换线路可以走」，不必分辨是
     * 硬解失败、软解失败还是根本没有 8K 解码器。
     */
    const val DEVICE_UNSUPPORTED = "该设备不支持超高清，请换台或换线路"

    fun deviceUnsupported(height: Int): String = DEVICE_UNSUPPORTED

    /** 按线路清单、频道名、已解析格式和实际视频尺寸综合判断 8K/4K/非超高清。 */
    fun uhdHeight(
        routePixels: Long,
        name: String,
        formatWidth: Int = 0,
        formatHeight: Int = 0,
        videoWidth: Int = 0,
        videoHeight: Int = 0,
        knownUhd: Boolean = false,
    ): Int {
        val width = maxOf(formatWidth, videoWidth)
        val height = maxOf(formatHeight, videoHeight)
        val name8k = name.contains("8K", ignoreCase = true)
        return when {
            routePixels >= 7680L * 4320L || name8k || width >= 7680 || height >= 4000 -> 4000
            routePixels >= 3840L * 2160L || width >= 3840 || height >= 2160 || knownUhd -> 2160
            else -> 0
        }
    }
}

/**
 * A122：自动跳台时压屏的一句话。
 *
 * 这个台所有线路都废了、正在自动播放下一个时，观众需要知道画面为什么自己跳了。
 * 用常规字色、不加底板（不是错误卡），跳到的那台一出画就撤下。
 */
internal const val AUTO_HOP_NOTE = "当前频道播放异常，已自动切换下一频道"