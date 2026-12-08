// SPDX-License-Identifier: GPL-3.0-only
package com.nexttv.core.tv

/**
 * 自动跳台与判死时限的唯一口径。
 *
 * 目标只有一个：**用户按了一台播不了，就自动给他播相邻能播的台，全程不弹卡、
 * 不退回首页、不占住他下一次按键。**
 *
 * 为此把两件以前混在一起的事分开：
 *
 *  - 「判死一条线路/一个频道」是内部动作，只花时间，不产生任何 UI；
 *  - 「报错」只在真的走完全部候选、确实没路可走时才发生。
 *
 * 跳台分两段，理由是可测的：网关是 9 s / 5 个不同频道的硬窗口，用户自己按的那
 * 一下已经占 1 条，所以一个窗口里最多再开 4 个频道。如果把这 4 条一次用完，
 * 用户下一次按键就要等 3–6 s —— 那是比多等一跳更糟的体感。于是：
 *
 *  - [HOP_FAST_LIMIT] 跳在按键窗口内完成，只占 4 条中的 3 条，**永远留 1 条**给
 *    用户的下一次按键；
 *  - 剩下 [HOP_TOTAL_LIMIT] - [HOP_FAST_LIMIT] 跳改成「巡航」：必须等用户停手
 *    [HOP_CRUISE_DELAY_MILLIS] 之后才继续，那时等待不落在他的手指上。
 */
internal object AutoRecoveryPolicy {
    /** 一次故障最多跳到第几个邻居（含巡航段）。 */
    const val HOP_TOTAL_LIMIT = 5
    /** 按键窗口内允许的即时跳台数；1 次用户换台 + 3 跳 = 4 条，留 1 条给用户。 */
    const val HOP_FAST_LIMIT = 3
    /** 最后一次按键之后多久算「用户已经停手」，可以进入巡航段。 */
    const val HOP_CRUISE_DELAY_MILLIS = 2_500L
    /** 第一跳之前的短延迟：先给同频道的下一条线路一个机会。 */
    const val HOP_DELAY_MILLIS = 300L
    /** 跳台抢不到额度时最多等几轮；每轮由窗口滑动给出的剩余时间决定。 */
    const val HOP_QUOTA_RETRIES = 2
    /** 连续这么多个同源频道失败即认定订阅源故障，停止跳台并说明原因。 */
    const val SOURCE_FUSE_CHANNELS = 5

    // ---------------- 判死时限（内部动作，不是报错） ----------------
    //
    // 实测：正常台首字节 0.10–0.45 s、首帧 0.4–1.4 s；慢台 4.9 s 出画仍属正常。
    // 所以「没有字节」可以判得很早，「有字节但在慢慢来」必须让它继续。

    /**
     * 连首字节都没有多久才算这条线路此刻不通。
     *
     * 原来是 2 s。手机实测这条 40 Mbps 网关源在「刚跳完一个台、窗口里还有预热」
     * 的瞬间，首字节会拖到 2.2–2.9 s（20:51:51 CCTV11、20:52:02 CCTV10 都是这样），
     * 2 s 判死会把它当成坏线，紧接着换线路/换台，反而把一次正常换台拖成 20 s 的
     * 「跳过 4 个台」。首字节从 302 跳转之后才开始计时，因此 3 s 仍足够早。
     */
    const val FIRST_BYTE_DEADLINE_MILLIS = 3_000L
    /** 首字节到了但之后完全不涨：2 s 没有新数据同样是死。 */
    const val NO_PROGRESS_DEADLINE_MILLIS = 3_000L
    /** 数据一直在进、但迟迟不出画：8 s 才判死（大立电视台 4.96 s 必须能播完）。 */
    const val FIRST_FRAME_DEADLINE_MILLIS = 8_000L

    /**
     * A gateway that fronts a real line answers an error body instead of media
     * when several sessions are opened at once: measured on the TCL test source,
     * 30 different channels requested inside 1.8 s had 22 of them switched to a
     * plain-text refusal, and a single request seconds later played again.
     * So a source-payload failure is a temporary refusal, not a dead channel -
     * retry the same channel in place before showing anything to the viewer.
     */
    val SOURCE_RETRY_DELAYS_MILLIS = longArrayOf(900L, 1_800L)

    /**
     * The gateway states its own recovery time: "已暂停解析；停止探测约 5 秒后自动
     * 恢复". Retrying earlier simply burns the retry budget inside that window, so
     * a throttle answer waits it out once instead of backing off twice.
     */
    const val THROTTLE_RETRY_DELAY_MILLIS = 5_300L

    /** 一次故障里跳台走到哪一段。 */
    enum class HopPhase {
        /** 按键窗口内的即时跳，额度上永远给用户留一条。 */
        FAST,
        /** 快跳额度用完，但用户可能还在按：不说话，等停手。 */
        WAIT,
        /** 用户已经停手：继续跳，界面显示进度。 */
        CRUISE,
        /** 到顶了，停止。 */
        NONE,
    }

    fun isGatewayThrottleText(text: String): Boolean =
        text.contains("暂停解析") || text.contains("连续请求")

    /**
     * 网关/转发层「忙」的回执：HTTP 5xx、429，或我们自己的文案「播放源服务器异常」。
     *
     * 这类失败不是「这个台不存在」。手机实测（r34，20:51–20:52）一次连按里
     * CCTV11/CCTV10/CCTV9 依次收到 503，跳台阶梯把它们当成坏台一路跳到 CCTV8，
     * 22 秒、跳过 4 个台 —— 而同一个 URL 用 curl 单独请求立刻 200。
     * 也就是：**5xx 是并发太高的临时回执，必须原位等，不能跳台**。
     */
    private val SERVER_BUSY = Regex("""HTTP\s*(429|5\d\d)|服务器异常|请求过于频繁""")

    fun isServerBusyText(text: String): Boolean = SERVER_BUSY.containsMatchIn(text)

    /** 5xx 原位重试的间隔：第一次 1.2 s，第二次 2.4 s，之后才允许走跳台阶梯。 */
    const val SERVER_BUSY_RETRY_DELAY_MILLIS = 1_200L
    const val SERVER_BUSY_MAX_RETRIES = 2

    fun canRetryUnplayableSource(retries: Int, throttled: Boolean = false): Boolean =
        if (throttled) retries.coerceAtLeast(0) < 1
        else retries.coerceAtLeast(0) < SOURCE_RETRY_DELAYS_MILLIS.size

    fun sourceRetryDelayMillis(retries: Int, throttled: Boolean = false): Long =
        if (throttled) THROTTLE_RETRY_DELAY_MILLIS
        else SOURCE_RETRY_DELAYS_MILLIS[retries.coerceIn(0, SOURCE_RETRY_DELAYS_MILLIS.lastIndex)]

    /** True when the viewer has stopped zapping long enough for a cruise hop. */
    fun settledAfterManualZap(now: Long, lastManualZapAt: Long): Boolean =
        lastManualZapAt <= 0L || now - lastManualZapAt >= HOP_CRUISE_DELAY_MILLIS

    /**
     * 这一段跳台要不要立刻发。
     *
     * [hops] 是本轮故障已经跳过的台数，[idleMillis] 是最后一次按键距今多久。
     */
    /**
     * 快跳阶段允许的跳台数，随「换台预加载」档位下调。
     *
     * 原注释的公式「1 次用户换台 + 3 跳 = 4 条，留 1 条给用户」只在预热关闭时
     * 成立。预热开启时窗口已被「在播 1 + 预热 N」占住，3 快跳会把用户下一次
     * 按键挤到 10 s 窗口之外。所以按档位收紧快跳、把多出来的跳台让给巡航段：
     *
     * - mode 0（预热关）：3 跳，窗口只有 1 条在播；
     * - mode 1/2（单频道）：2 跳，窗口还有 1 条预热；
     * - mode 3（双频道）：1 跳，窗口已有 2 条预热。
     *
     * 每种档位下「在播 + 预热 + 快跳」都不超过 4 条，前台始终留 1 条。
     */
    fun fastLimit(preloadMode: Int): Int = when (preloadMode.coerceIn(0, 3)) {
        0 -> HOP_FAST_LIMIT
        1, 2 -> HOP_FAST_LIMIT - 1
        else -> 1
    }

    fun hopPhase(hops: Int, idleMillis: Long, preloadMode: Int = 0): HopPhase = when {
        hops >= HOP_TOTAL_LIMIT -> HopPhase.NONE
        hops < fastLimit(preloadMode) -> HopPhase.FAST
        idleMillis >= HOP_CRUISE_DELAY_MILLIS -> HopPhase.CRUISE
        else -> HopPhase.WAIT
    }

    /** 过渡卡上的进度文案：只在巡航段出现，快跳段保持「正在切换」。 */
    fun hopSubtitle(hops: Int): String =
        "正在寻找可用频道 ${(hops + 1).coerceAtMost(HOP_TOTAL_LIMIT)}/$HOP_TOTAL_LIMIT"
}
