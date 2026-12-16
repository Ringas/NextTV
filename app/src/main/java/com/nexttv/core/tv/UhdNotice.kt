package com.nexttv.core.tv

/**
 * 4K / 8K 起播时的三句话（观众看到的人话，不是技术码）。
 *
 * 背景：模拟器和能力边缘的盒子在 4K HEVC 上会「假成功」——ExoPlayer 报告在播，
 * 屏幕却全黑；8K 更是根本没有解码器。以前这段时间屏幕上一句话都没有，观众
 * 以为按键没生效。这里固定三档提示：
 *
 * 1. [waiting]：还在起播，先给一句「慢，正在等」，不让黑屏变成无信息；
 * 2. [routeSlow]：这一条线路明显没反应，准备换一条（马上会被新状态覆盖）；
 * 3. [deviceUnsupported]：都试过了还是没画面，如实说这台设备解不出来。
 */
internal object UhdNotice {
    /** 超高清起播超过这么久还没画面，就先给一句等待提示。 */
    const val WAIT_NOTICE_MS = 8_000L

    private const val UHD_8K_HEIGHT = 4000

    fun isEightK(height: Int): Boolean = height >= UHD_8K_HEIGHT

    /** 「4K 起播比较慢，正在等」。 */
    fun waiting(height: Int): String =
        if (isEightK(height)) "8K 起播比较慢，正在等" else "4K 起播比较慢，正在等"

    /** 「这条线路起播太慢，正在换一条」。 */
    fun routeSlow(height: Int): String =
        if (isEightK(height)) "这条 8K 线路太慢，正在换一条" else "这条 4K 线路太慢，正在换一条"

    /**
     * 「这台设备解不出这个超高清画质」。4K / 8K、真机 / 模拟器都用同一句：
     * 观众只需要知道「这台放不出超高清」和「换台或换线路可以走」，不必分辨是
     * 软解渲染不出画面（模拟器）还是根本没有 8K 解码器（电视）。
     */
    const val DEVICE_UNSUPPORTED = "该设备不支持超高清，请换台或换线路"

    /** 模拟器上超高清「报出画但屏幕全黑」用的也是同一句。 */
    const val EMULATOR_NO_PICTURE = DEVICE_UNSUPPORTED

    fun deviceUnsupported(height: Int): String = DEVICE_UNSUPPORTED
}

/**
 * A122：自动跳台时压屏的一句话。
 *
 * 这个台所有线路都废了、正在自动播放下一个时，观众需要知道画面为什么自己跳了。
 * 用常规字色、不加底板（不是错误卡），跳到的那台一出画就撤下。
 */
internal const val AUTO_HOP_NOTE = "当前频道播放异常，自动播放下一个"