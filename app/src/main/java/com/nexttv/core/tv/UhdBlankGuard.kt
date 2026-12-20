// SPDX-License-Identifier: GPL-3.0-only
package com.nexttv.core.tv

/**
 * 4K/8K「有声音、没画面」的判定规则。
 *
 * 这块 SoC（TCL / MStar）上 4K 有一种失败形态很难抓：解码器正常初始化、
 * 正常回调 onRenderedFirstFrame、音频照常出声，屏幕上却一直是全黑。首帧事件
 * 和首帧看门狗都认为「播成功了」，于是没有任何拦截，观众只能看着黑屏听声。
 *
 * 像素回读本身有代价（A101：TCL 视频层被读一次会退出厂商 overlay，之后掉帧），
 * 所以规则必须收紧到「只在值得怀疑时读、读到画面就收手」：
 *
 *  - 只有超高清，且当前是**硬解**——软解慢归慢，至少确定能出画，不该被误杀；
 *  - 只在出画之后（首帧已到）且播放器确实在播（未缓冲）：否则那是卡流，不是黑屏；
 *  - 只在 [WINDOW_MS] 里等机会：撞上缓冲就等下一轮，过窗就收手；
 *  - 最多读 [MAX_PROBES] 次，第一次读到非黑就立刻停；
 *  - 两次都黑才判死，一次黑只当采样噪声。
 */
internal object UhdBlankGuard {
    /** 出画后先等这么久再读：4K 首帧到画面铺满画面还差几帧。 */
    const val FIRST_DELAY_MS = 4_000L
    /** 两次回读之间的间隔，足够让一次正常刷新落地。 */
    const val INTERVAL_MS = 2_500L
    /** 最多读两次：再多就只是为了确认，代价由观众的画面承担。 */
    const val MAX_PROBES = 2
    /** 单次回读的超时：读不回来按「有画面」处理，绝不靠超时判死。 */
    const val PROBE_TIMEOUT_MS = 1_500L
    /**
     * 整个哨兵的时间窗。4K 高码率会周期性缓冲，赶上缓冲就等下一轮；
     * 但窗口必须有上限，否则一路盯着一个坏流看十几秒也没意义。
     */
    const val WINDOW_MS = 15_000L

    /** 与渲染器、[UhdNotice] 同一口径：判据只有 [isUhdVideo] 一处。 */
    fun isUhd(height: Int, width: Int): Boolean = isUhdVideo(width, height)

    fun eligible(height: Int, width: Int, softwareDecoder: Boolean): Boolean =
        isUhd(height, width) && !softwareDecoder

    /**
     * 值得读像素的前提：要播、已就绪、且不在缓冲。
     *
     * 早先这里还要求「播放位置在推进」，实测在直播 4K 上会漏判：位置在
     * 直播窗口里可能整段不动（手机上实测 6608ms 恒定），于是哨兵直接退出，
     * 真黑屏反而拦不到。卡流由「未缓冲」区分，不需要位置做证据。
     */
    fun playing(playWhenReady: Boolean, ready: Boolean, buffering: Boolean): Boolean =
        playWhenReady && ready && !buffering

    fun confirmed(blankProbes: Int): Boolean = blankProbes >= MAX_PROBES
}