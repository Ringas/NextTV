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
        val head = trimmed.substringBefore('/').lowercase()
        return when {
            path.startsWith("/relay/", true) -> RELAY
            path.startsWith("/proxy/", true) -> PROXY
            trimmed.isNotEmpty() && trimmed.all { it.isDigit() } -> NUMERIC
            host.isBlank() -> OTHER
            head.isBlank() -> host.lowercase()
            // 同一个 host 下的不同首段往往是不同上游：1905 网关的 /hnntv-13、
            // /fengshows-info.flv、/iqilu-sdtv 各走各的 CDN，只按 host 分族会把
            // 它们串成一家，一家被拒就连坐另外几家——那正是这套机制要避免的事。
            else -> host.lowercase() + "/" + head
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

/**
 * 「上游拒绝了我们」的统一入口。
 *
 * 两条路径都要走这里，否则会各认各的：真正起播时的 [StreamResolver]，和竞速
 * 探活时的 [RouteRacer]。2026-12-19 电视实测就是这么漏的——竞速探活只把网关那句
 * 「链接请求失败」判成 gatewayBusy（不判死），却没记族冷却，于是 relay 每切一个
 * 台都被重新探一次，永远学不到它自己说的「17 秒后再来」。
 */
internal object UpstreamGate {
    /**
     * 认得出来就记一笔，返回本次记录的冷却毫秒数。
     *
     * 网关自己忙（批量探测限流）走 [GatewayCooldown] 的全局闸门；上游拒绝某一
     * 家才按线族记账。两者互斥，不能互相顶替。
     */
    fun note(url: String, body: String): Long? {
        if (GatewayCooldown.isThrottleBody(body)) {
            GatewayCooldown.mute(GatewayCooldown.THROTTLE_MUTE_MS)
            runCatching { android.util.Log.w("ZapThrottle", "gateway throttle: ${body.take(40).replace('\n', ' ')}") }
            return null
        }
        val ms = GatewayCooldown.upstreamCooldownMs(body) ?: return null
        val family = LineFamily.of(url)
        FamilyCooldown.mute(family, ms)
        // 必须用 w：release 里 v/d/i 会被 proguard 剥掉，i 打的日志在电视上看不见。
        runCatching { android.util.Log.w("ZapNotice", "family=$family cooling=${ms}ms url=$url body=${body.take(60).replace('\n', ' ')}") }
        return ms
    }
}