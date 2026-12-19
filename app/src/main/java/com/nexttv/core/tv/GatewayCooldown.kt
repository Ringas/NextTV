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

    /** 「不同频道数」限流的冷却：实测停手后 ≤4 s 恢复，取 3 s 与 429/503 对齐。 */
    const val THROTTLE_MUTE_MS = 3_000L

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

    /**
     * 「不同频道数」形式的限流，状态码仍是 200。
     *
     * 实测（2026-12-19，192.168.9.115:1905）：
     *  - 间隔 0.2 s / 1 s 连扫 8 个不同频道，第 6–8 个开始返回该正文；
     *  - 间隔 2 s 连扫 8 个，0 次命中——这正是预热的 NEIGHBOR_GAP_MS；
     *  - 触发后停手 **≤4 s 恢复**（4 s 步进探测，第一次就正常）。
     * 也就是说：预热本身安全，**用户快速连按扫台**才是触发源，而扫台时每个台
     * 都表现为「起播失败 → 播放异常 → 跳台」，越扫越坏。
     */
    fun isThrottleBody(body: String): Boolean = THROTTLE_MARKERS.any { body.contains(it) }

    // 实测这段告警正文是 UTF-8（不是 GBK），所以按字符串判就够，不必再解字节。
    private val THROTTLE_MARKERS = listOf("疑似播放器批量探测", "已暂停解析")
}