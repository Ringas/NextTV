// SPDX-License-Identifier: GPL-3.0-only
package com.nexttv.core.tv

import android.os.SystemClock
import java.util.concurrent.ConcurrentHashMap

/**
 * 上游「线」的归属。
 *
 * 1905 网关把几家上游包装成同一个 host 下的不同路径，光看域名分不开，看路径才分得
 * 干净（2026-12-19 实测 interface.m3u 227 条线路、156 个频道）：
 *  - `/relay/…`   央视频官方 ysp CDN，转封装成 HLS
 *  - `/<纯数字>`  咪咕等原始短链，302 跳到 miguvideo 边缘节点
 *  - `/proxy/…`   各地卫视代理
 *
 * 三家的限流互不相干：relay 撞 ysp 的 403 时，咪咕那条照样能播。直连第三方域名的
 * 线路按 host 本身分族，同域共用一套额度。
 */
internal object LineFamily {
    const val RELAY = "gw-relay"
    const val NUMERIC = "gw-id"
    const val PROXY = "gw-proxy"
    const val OTHER = "other"

    fun of(url: String): String {
        val uri = runCatching { java.net.URI(url) }.getOrNull() ?: return OTHER
        val path = uri.path.orEmpty()
        val host = uri.host.orEmpty()
        val trimmed = path.trim('/')
        return when {
            path.startsWith("/relay/", true) -> RELAY
            path.startsWith("/proxy/", true) -> PROXY
            trimmed.isNotEmpty() && trimmed.all { it.isDigit() } -> NUMERIC
            host.isNotBlank() -> host.lowercase()
            else -> OTHER
        }
    }
}

/**
 * 按线族记账的冷却簿。
 *
 * 与 [GatewayCooldown] 的分工：那是「网关自己忙」（全局，所有请求一起停），这是
 * 「某一家上游拒了我们」（分族，只停那一家）。用全局冷却会连累另一家还能播的线，
 * 所以必须分开记。
 */
internal class FamilyCooldowns(private val clock: () -> Long = { SystemClock.elapsedRealtime() }) {
    private val until = ConcurrentHashMap<String, Long>()

    fun mute(family: String, ms: Long) {
        if (family.isBlank() || ms <= 0L) return
        val target = clock() + ms
        until.merge(family, target) { a, b -> maxOf(a, b) }
    }

    fun remainingMs(family: String): Long =
        ((until[family] ?: 0L) - clock()).coerceAtLeast(0L)

    fun cooling(family: String): Boolean = remainingMs(family) > 0L

    /** 所有线族里最长的剩余冷却，用于「全都在冷却」时决定等多久。 */
    fun maxRemainingMs(): Long =
        until.values.maxOfOrNull { it - clock() }?.coerceAtLeast(0L) ?: 0L

    fun reset() = until.clear()
}

internal val FamilyCooldown = FamilyCooldowns()