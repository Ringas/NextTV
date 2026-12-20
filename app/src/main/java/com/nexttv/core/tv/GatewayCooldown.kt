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
        synchronized(rejections) { rejections.clear() }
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
     * 前一种尊重它给的秒数；后一种没有秒数，按 [TEXT_NOTICE_MUTE_MS] 估。返回
     * null 表示这不是我们认得的对外告警。注意这里只算「该族冷却多久」，具体冷
     * 却哪一族由调用方按 URL 判定（见 LineFamily）。
     *
     * 措辞是随上游变的，所以这里**不认整句措辞**：先抓「N 秒」这类数字和单位，
     * 抓不到就按「是不是一段短文本」分档——是，说明上游明确拒绝了；不是（例如
     * 一整页 HTML 错误页），按更保守的值。调用方只在「正文确实不是播放列表」时
     * 才进来问，所以结论在这三种情况下都成立，换个订阅源也照样成立。
     */
    /**
     * 正文里出现的那串「N 秒」本身，不做任何保守化处理。
     *
     * 和 [upstreamCooldownMs] 的区别只在「能不能分辨出来」：正文里明确写了秒数，
     * 就是上游自己报的期限，值得照它等；只写了一句「现在不给你」但没写多久，才
     * 需要我们自己估一个保守值。调用方据此决定是「按点等」还是「先试一次」。
     */
    fun explicitSecondsMs(body: String): Long? =
        RETRY_SECONDS.find(body)?.groupValues?.getOrNull(1)?.toLongOrNull()
            ?.let { sec -> (sec * 1_000L).coerceIn(MIN_UPSTREAM_MUTE_MS, MAX_UPSTREAM_MUTE_MS) }

    fun upstreamCooldownMs(body: String): Long? {
        // 我们自己的批量探测被拦，是全局闸门的事，不是某一家上游坏了。
        if (isThrottleBody(body)) return null
        // 正文自己说了「N 秒后再来」就用它给的数：中文「秒」、英文 s/sec/seconds 都认。
        // 不认整句措辞，所以换一家网关、换一种语言都不用改代码。
        RETRY_SECONDS.find(body)?.groupValues?.getOrNull(1)?.toLongOrNull()?.let { sec ->
            return (sec * 1_000L).coerceIn(MIN_UPSTREAM_MUTE_MS, MAX_UPSTREAM_MUTE_MS)
        }
        return when {
            body.isBlank() -> null
            // 一段短文本（不含 HTML 标签）说明上游明确拒绝了我们，只是没给秒数。
            looksLikeTextNotice(body) -> TEXT_NOTICE_MUTE_MS
            else -> UNRECOGNIZED_MUTE_MS
        }
    }

    /** 一行字的告警，还是整页 HTML 错误页——后者往往只是网关自己的 404 皮肤。 */
    private fun looksLikeTextNotice(body: String): Boolean =
        body.length <= 300 && '<' !in body

    /**
     * HTTP `Retry-After` 头：上游自己说的「多久之后再来」，比从正文里猜秒数可靠。
     *
     * 两种合法写法都认：秒数（`12`）和 HTTP-date（`Sun, 21 Dec 2026 08:00:00 GMT`）。
     * 这里是全协议通行的字段，不针对任何一家网关，换源、换语言都不用改代码。
     *
     * 返回 null 表示没有这个头（或写法看不懂）——那就退回正文判别，不凭空猜。
     */
    fun retryAfterMs(header: String?, now: Long = System.currentTimeMillis()): Long? {
        val raw = header?.trim().orEmpty()
        if (raw.isEmpty()) return null
        // 秒数写法。
        raw.toLongOrNull()?.let { sec ->
            if (sec < 0L) return null
            return (sec * 1_000L).coerceIn(MIN_UPSTREAM_MUTE_MS, MAX_UPSTREAM_MUTE_MS)
        }
        // HTTP-date 写法。解析失败就当没这个头。
        val at = runCatching {
            java.text.SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss zzz", java.util.Locale.US)
                .apply { isLenient = false }
                .parse(raw)?.time
        }.getOrNull() ?: return null
        return (at - now).coerceIn(MIN_UPSTREAM_MUTE_MS, MAX_UPSTREAM_MUTE_MS)
    }

    // 只认「协议里通行的说法」，不认某一家网关的整句措辞：换源、换语言都不用改。
    // 认不出也没关系——下面的 [noteRejection] 用行为兜底：短时间被连着拒好几次，
    // 说明是我们把额度打满了，而不是某一家上游坏了。
    private val THROTTLE_MARKERS = listOf(
        "rate limit", "too many requests", "throttl", "slow down",
        "quota", "retry later",
    )

    /**
     * 行为判据：最近 [BURST_WINDOW_MS] 内被拒的不同地址达到 [BURST_DISTINCT] 条，
     * 就是我们在批量撞网关，不是某一家坏了。
     *
     * 不认正文、不认语言：只看「短时间内被拒了几条不同的地址」。单条地址重试不算，
     * 所以一台真的好不了不会把整个网关按下去。
     */
    fun noteRejection(url: String): Boolean {
        val now = SystemClock.elapsedRealtime()
        synchronized(rejections) {
            rejections.addLast(now to url)
            while (rejections.isNotEmpty() && now - rejections.first().first > BURST_WINDOW_MS) rejections.removeFirst()
            if (rejections.size > 12) while (rejections.size > 12) rejections.removeFirst()
            val distinct = rejections.map { it.second }.distinct().size
            if (distinct >= BURST_DISTINCT) {
                rejections.clear()
                return true
            }
        }
        return false
    }

    /** 最近被拒的地址（时间 + 地址），只留行为判据需要的那一点。 */
    private val rejections = ArrayDeque<Pair<Long, String>>()
    private const val BURST_WINDOW_MS = 6_000L
    private const val BURST_DISTINCT = 3

    /**
     * 「…17 秒后再向官方请求」「retry after 12 s」「wait 20 seconds」。
     *
     * 只抓数字和单位，不认前面的措辞：措辞随网关和语言变，数字不变。
     * 上限 3 位，避免把一段长文本里的时间戳当成冷却。
     */
    private val RETRY_SECONDS = Regex(
        """(\d{1,3})\s*(?:秒|s(?![a-z])|secs?(?![a-z])|seconds?(?![a-z]))""",
        RegexOption.IGNORE_CASE,
    )

    /** 上游自报的冷却可能很短，短到没有意义；也可能很长，长到该换线而不是干等。 */
    private const val MIN_UPSTREAM_MUTE_MS = 3_000L
    private const val MAX_UPSTREAM_MUTE_MS = 60_000L

    /** 上游明确回了一句「我不给你」，但没给秒数：按这家上游的历史恢复时间取保守值。 */
    private const val TEXT_NOTICE_MUTE_MS = 15_000L

    /**
     * 认不出措辞时的保守冷却：比正常恢复（≤4 s）留一点余量，又不至于把一次抖动
     * 放大成一分钟。自辩机会在 [FamilyCooldowns] 过期后自动给回来。
     */
    private const val UNRECOGNIZED_MUTE_MS = 8_000L
}