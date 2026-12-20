// SPDX-License-Identifier: GPL-3.0-only
package com.nexttv.core.tv

import com.nexttv.core.log.LogTags

import android.os.SystemClock

/**
 * 首页卡片预览的网关闸门。
 *
 * 一屏有十来张可见卡片，旧实现每张卡各发一次解析，等于一个滑窗把额度吃光，
 * 紧接着用户按键换台反而被拒。所以预览要限量：领不到额度就安静跳过这一张，
 * 绝不排队。
 *
 * **额度不写死**。早先这里固定「9 秒 2 条」，数字来自 1905 网关的实测（任意约
 * 9 秒滑窗只放行 5 个不同频道，第 6 个起回一段中文 JSON「…已暂停解析」）。换
 * 一份源，那套额度就只是猜的。现在分成两层：
 *
 * - 正常态给 [BASE_LIMIT] 条额度——这是「别把一屏全发出去」的保守初值，不是
 *   某家上游的额度；
 * - 一旦上游真的把我们推回来（429/503，或网关自报「已暂停解析」，两者都会走
 *   [GatewayCooldown.mute]），预览立刻降一档并静默 [THROTTLE_PAUSE_MS]；之后
 *   每安静 [RECOVER_AFTER_MS] 才加回一档，最多回到 [BASE_LIMIT]。
 *
 * 也就是说额度**跟着上游反馈走**：源宽松就宽、源紧绷就紧，不需要事先知道对方
 * 几条。落台后 [QUIET_AFTER_TUNE_MS] 内一条都不发，把额度留给正在起播的那一路。
 */
internal object PreviewGate {
    const val WINDOW_MS = 9_000L

    /** 正常态的并发额度：只是「别一屏全发」的保守初值，上限也是它。 */
    const val BASE_LIMIT = 2

    /** 兼容旧名。 */
    const val LIMIT = BASE_LIMIT

    const val QUIET_AFTER_TUNE_MS = 6_000L

    /** 被推回来之后的静默：网关自报 4–5 s 恢复，这里留一倍余量。 */
    const val THROTTLE_PAUSE_MS = 12_000L

    /** 安静这么久才加回一档额度。 */
    const val RECOVER_AFTER_MS = 45_000L

    /** 同一波拒绝只降一档：一次 429 风暴不该把预览一路砍到 0。 */
    private const val THROTTLE_DEDUPE_MS = 1_000L

    private val grants = ArrayDeque<Pair<String, Long>>()
    private var tuneAt = 0L
    private var limit = BASE_LIMIT
    private var pauseUntil = 0L
    private var lastThrottleAt = Long.MIN_VALUE
    private var nextRecoveryAt = Long.MAX_VALUE

    var skipped = 0
        private set

    /** 当前额度（日志与自检用）。 */
    fun currentLimit(): Int = limit

    /** 同一频道在窗口内重复请求不占新额度（与网关按频道身份计数的方式一致）。 */
    fun acquire(channelId: String, now: Long = SystemClock.elapsedRealtime()): Boolean {
        recover(now)
        if (now < pauseUntil) { skipped++; return false }
        // 网关正在全局冷却（是我们自己把额度撞满的）：预览一条都不发，别给它续命。
        if (GatewayCooldown.cooling()) { skipped++; return false }
        if (now - tuneAt < QUIET_AFTER_TUNE_MS) { skipped++; return false }
        while (grants.isNotEmpty() && now - grants.first().second >= WINDOW_MS) grants.removeFirst()
        if (grants.any { it.first == channelId }) return true
        if (grants.size >= limit) { skipped++; return false }
        grants.addLast(channelId to now)
        return true
    }

    /**
     * 上游把我们推回来了（429/503，或网关自报限流正文）。
     * 由 [GatewayCooldown.mute] 统一转进来，预览不必自己认正文。
     */
    fun onThrottle(now: Long = SystemClock.elapsedRealtime()) {
        if (lastThrottleAt != Long.MIN_VALUE && now - lastThrottleAt < THROTTLE_DEDUPE_MS) return
        lastThrottleAt = now
        pauseUntil = now + THROTTLE_PAUSE_MS
        nextRecoveryAt = now + RECOVER_AFTER_MS
        val next = (limit - 1).coerceAtLeast(0)
        if (next != limit) {
            limit = next
            runCatching { android.util.Log.w(LogTags.PREVIEW, "preview limit=$limit（上游推回来了，降一档）") }
        }
    }

    /** 用户刚落台：把额度留给正在起播的那一路，预览让路。 */
    fun onTune(now: Long = SystemClock.elapsedRealtime()) { tuneAt = now }

    fun reset() {
        grants.clear()
        tuneAt = 0L
        limit = BASE_LIMIT
        pauseUntil = 0L
        lastThrottleAt = Long.MIN_VALUE
        nextRecoveryAt = Long.MAX_VALUE
        skipped = 0
    }

    private fun recover(now: Long) {
        if (now < nextRecoveryAt) return
        if (limit < BASE_LIMIT) {
            limit++
            runCatching { android.util.Log.i(LogTags.PREVIEW, "preview limit=$limit（安静 ${RECOVER_AFTER_MS / 1000}s，加回一档）") }
        }
        nextRecoveryAt = if (limit < BASE_LIMIT) now + RECOVER_AFTER_MS else Long.MAX_VALUE
    }
}