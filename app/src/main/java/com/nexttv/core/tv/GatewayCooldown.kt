package com.nexttv.core.tv

import android.os.SystemClock

/**
 * 上游网关的软闸门。
 *
 * 实测（192.168.9.115:8787）：一级列表永远 200/4-5 ms；二级 cast 冷会话 4.65 s；
 * 约 6 路并发后第 7 路 503，连打 12 路后成批 429，**1 秒内就恢复**。也就是说
 * 503/429 不是「这一路坏了」，而是「我们自己把额度打满了」。所以一旦收到这类
 * 瞬时拒绝，就让预热与竞速一起安静几秒，只保留当前这一台的请求，避免继续把
 * 自己往限额上撞。
 *
 * 这是一个全局（进程级）闸门：预热、竞速、探测都读同一个时间戳。
 */
internal object GatewayCooldown {
    /** 默认冷却时长：实测恢复 ≤1 s，留 3 s 余量覆盖排队中的请求。 */
    const val DEFAULT_MUTE_MS = 3_000L

    @Volatile
    private var until = 0L

    fun mute(ms: Long = DEFAULT_MUTE_MS) {
        val target = SystemClock.elapsedRealtime() + ms
        if (target > until) until = target
    }

    fun cooling(): Boolean = SystemClock.elapsedRealtime() < until

    fun remainingMs(): Long = (until - SystemClock.elapsedRealtime()).coerceAtLeast(0L)

    fun reset() {
        until = 0L
    }

    /** 这些状态码代表「网关忙」，不是「线路坏」。 */
    fun isGatewayBusyCode(code: Int?): Boolean =
        code == 429 || code == 500 || code == 502 || code == 503 || code == 504
}