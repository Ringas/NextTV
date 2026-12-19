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
        // 被推回来的这一下也告诉首页预览：同理，它接着往下打只会给冷却续命。
        // 走这里而不是让预览自己认正文，是为了让「429/503」和「自报限流」两条
        // 来源都汇到同一个信号上。
        PreviewGate.onThrottle()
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
    fun isThrottleBody(body: String): Boolean {
        val lower = body.lowercase()
        return THROTTLE_MARKERS.any { lower.contains(it) }
    }

    /**
     * 网关把「上游拒绝了我们」也包装成 200 + 中文正文，正文里往往带着它自己算好的
     * 冷却时长。2026-12-19 在 192.168.9.115:1905 实测到两种：
     *
     *  - `CCTV1综合链接请求失败：官方 CDN 刚回 403（疑似限流），冷却中，17 秒后再向官方请求`
     *  - `CCTV2财经链接请求失败：主、备用 CDN 均不可用（live-dtocnc-cdn.ysp.cc…）`
     *
     * 前一种尊重它给的秒数；后一种没有秒数，按 [UPSTREAM_DEAD_MUTE_MS] 估。返回
     * null 表示这不是我们认得的对外告警。注意这里只算「该族冷却多久」，具体冷
     * 却哪一族由调用方按 URL 判定（见 LineFamily）。
     *
     * 措辞是随上游变的，所以最后留了一条**不认措辞**的兜底：调用方只在「正文确实
     * 不是播放列表」时才进来问，那么无论它写中文、英文还是吐一张 HTML 错误页，
     * 结论都一样——这一家现在不给我们。换个订阅源也照样成立。
     */
    fun upstreamCooldownMs(body: String): Long? {
        // 我们自己的批量探测被拦，是全局闸门的事，不是某一家上游坏了。
        if (isThrottleBody(body)) return null
        COOLING_SECONDS.find(body)?.groupValues?.getOrNull(1)?.toLongOrNull()?.let { sec ->
            return (sec * 1_000L).coerceIn(MIN_UPSTREAM_MUTE_MS, MAX_UPSTREAM_MUTE_MS)
        }
        return when {
            body.contains(UPSTREAM_DEAD_MARKER) -> UPSTREAM_DEAD_MUTE_MS
            body.isBlank() -> null
            else -> UNRECOGNIZED_MUTE_MS
        }
    }

    // 实测这段告警正文是 UTF-8（不是 GBK），所以按字符串判就够，不必再解字节。
    // 英文/HTML 网关的自报限流也算进来：认出来就走全局闸门，别当某一家坏了。
    private val THROTTLE_MARKERS = listOf(
        "疑似播放器批量探测", "已暂停解析",
        "rate limit", "too many requests", "throttl", "slow down",
    )

    /** 「冷却中，17 秒后再向官方请求」——只认秒数，前面的措辞可能随上游变化。 */
    private val COOLING_SECONDS = Regex("""冷却中[，,]\s*(\d+)\s*秒""")

    private const val UPSTREAM_DEAD_MARKER = "主、备用 CDN 均不可用"

    /** 上游自报的冷却可能很短，短到没有意义；也可能很长，长到该换线而不是干等。 */
    private const val MIN_UPSTREAM_MUTE_MS = 3_000L
    private const val MAX_UPSTREAM_MUTE_MS = 60_000L

    /** 主备 CDN 都不可用，网关不给秒数，按这条线的历史恢复时间取个保守值。 */
    private const val UPSTREAM_DEAD_MUTE_MS = 15_000L

    /**
     * 认不出措辞时的保守冷却：比正常恢复（≤4 s）留一点余量，又不至于把一次抖动
     * 放大成一分钟。自辩机会在 [FamilyCooldowns] 过期后自动给回来。
     */
    private const val UNRECOGNIZED_MUTE_MS = 8_000L
}