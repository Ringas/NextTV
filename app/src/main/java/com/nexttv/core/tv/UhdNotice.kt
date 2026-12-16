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
     * 模拟器上超高清「报出画但屏幕全黑」是渲染层的已知限制（软解出帧、Surface 不显示），
     * 不是线路坏，也不是按键没生效。给一句说明，别让人对着黑屏猜。
     */
    const val EMULATOR_NO_PICTURE = "模拟器出不了超高清画面，换台或换清晰度"

    /** 「这台设备解不出这个超高清画质」。 */
    fun deviceUnsupported(height: Int): String =
        if (isEightK(height)) "这台设备解不出 8K，换个台吧" else "这台设备解不出 4K，换个台或换清晰度"
}