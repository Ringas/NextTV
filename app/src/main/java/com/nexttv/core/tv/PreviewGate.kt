// SPDX-License-Identifier: GPL-3.0-only
package com.nexttv.core.tv

import android.os.SystemClock

/**
 * 首页卡片预览的网关闸门。
 *
 * 实测（直连 192.168.9.115:1905 逐条记录响应体）：任意约 9 秒滑窗内只放行 5 个
 * 「不同频道」的解析，第 6 个起回 147 B 中文 JSON「短时间内连续请求了 N 个不同频道…
 * 已暂停解析」；触发后要静默约 5 秒才恢复，期间每发一次都在给暂停续命。
 *
 * 一屏有十来张可见卡片，旧实现每张卡各发一次解析，等于一个滑窗把额度吃光，
 * 紧接着用户按键换台反而被拒。这里按后台档给预览记 [LIMIT] 条额度，并且落台后
 * [QUIET_AFTER_TUNE_MS] 内一条都不发；领不到就安静跳过这一张，绝不排队。
 */
internal object PreviewGate {
    const val WINDOW_MS = 9_000L
    const val LIMIT = 2
    const val QUIET_AFTER_TUNE_MS = 6_000L

    private val grants = ArrayDeque<Pair<String, Long>>()
    private var tuneAt = 0L

    var skipped = 0
        private set

    /** 同一频道在窗口内重复请求不占新额度（与网关按频道身份计数的方式一致）。 */
    fun acquire(channelId: String, now: Long = SystemClock.elapsedRealtime()): Boolean {
        if (now - tuneAt < QUIET_AFTER_TUNE_MS) { skipped++; return false }
        while (grants.isNotEmpty() && now - grants.first().second >= WINDOW_MS) grants.removeFirst()
        if (grants.any { it.first == channelId }) return true
        if (grants.size >= LIMIT) { skipped++; return false }
        grants.addLast(channelId to now)
        return true
    }

    /** 用户刚落台：把额度留给正在起播的那一路，预览让路。 */
    fun onTune(now: Long = SystemClock.elapsedRealtime()) { tuneAt = now }

    fun reset() { grants.clear(); tuneAt = 0L; skipped = 0 }
}