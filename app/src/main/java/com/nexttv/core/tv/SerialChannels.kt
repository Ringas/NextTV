// SPDX-License-Identifier: GPL-3.0-only
package com.nexttv.core.tv

import com.nexttv.core.log.LogTags

import android.os.SystemClock

/** 一次探活的结果，喂给 [SerialShape] 用。 */
internal data class BatchProbe(
    val url: String,
    val latencyMs: Long,
    val status: Int?,
    val usable: Boolean,
)

/**
 * 上游通道的并发形状：同一段路径下并发探活会不会排队。
 *
 * 旧实现按 URL 字面判断（含 `/ysp-cast/` 或 `/proxy/` 就是串行通道），依据是
 * 2026-12-19 在 1905 网关上的实测：那两条通道 5 并发每条都要 2.93 s（排队），
 * 而 `/relay/` 3 并发各 375 ms 互不影响。字面量的问题很直接——换一份订阅源，
 * 这两串字符不出现，规则就永远不生效；反过来，别的源里凑巧有 `/proxy/` 就会
 * 白白把并发压到 1。
 *
 * 现在改成自己量，判据只有两条，都来自真实探活：
 *
 * 1. **同一条地址单独能过、并发里超时**：底速样本来自单线路解析（预热 /
 *    起播前的清单校验，那时只有一条在飞），并发样本来自竞速；
 * 2. **同一条地址并发时明显变慢**：并发耗时 ≥ 它自己的底速 × 1.6。
 *
 * 两条都要求「同一条地址」前后对比，不拿不同文件互相比——不同文件的体积和
 * 回源速度本来就不同，58 ms 与 244 ms 可能只是文件不同，不是排队。
 *
 * 判定落在目录（[prefixOf]）上：排队是上游那个目录的调度策略，一条地址被证实
 * 会排队，同目录的其它地址也会。连续 [SerialShape.confirmations] 次才改写结论，
 * [SerialShape.ttlMs] 到点作废重测。
 *
 * 代价：首次遇到一条串行通道时我们还不认识它，会按并行发两条、窗口到点全落空，
 * 然后走分轮起播（0.7 → 1.2 → 2.5 s → 完整耐心）照常出画；学到之后就不再重复
 * 这一下。真串行的通道本来也要排队，多发的这一条不会让它更慢。
 */
internal object SerialChannels {
    private val shape = SerialShape()

    /** 这条地址所属的上游通道是不是串行的（未学过＝false，按并行处理）。 */
    fun isSerial(url: String, now: Long = SystemClock.elapsedRealtime()): Boolean =
        shape.isSerial(prefixOf(url), now)

    /** 直接问某个前缀（自检页用，不必再拼一条地址）。 */
    fun isSerialPrefix(prefix: String, now: Long = SystemClock.elapsedRealtime()): Boolean =
        shape.isSerial(prefix, now)

    /** 单线路解析的耗时：这条地址单独在飞时的底速。 */
    fun observeSolo(url: String, latencyMs: Long, now: Long = SystemClock.elapsedRealtime()) {
        val prefix = prefixOf(url) ?: return
        shape.observeSolo(prefix, url, latencyMs, now)
    }

    /** 竞速里同一前缀的一批探活结果。 */
    fun observeBatch(
        prefix: String,
        probes: List<BatchProbe>,
        now: Long = SystemClock.elapsedRealtime(),
    ) {
        val learned = shape.observeBatch(prefix, probes, now)
        if (learned) runCatching {
            android.util.Log.i(LogTags.SHAPE, "serial prefix=$prefix ${shape.describe(prefix)}")
        }
    }

    fun reset() = shape.reset()
}

/**
 * 通道形状的纯逻辑，单测直接喂样本。
 *
 * @param soloMinMs 底速低于它就不判：几毫秒的通道，判错的代价（白降并发）比收益大
 * @param ratio 并发耗时是底速的多少倍算「被压慢」
 * @param confirmations 连续几次证据才改结论
 * @param ttlMs 结论有效期（上游可能扩容或换实现）
 * @param probeBudgetMs 竞速探针的超时预算，并发里撞到它就是排队
 */
internal class SerialShape(
    private val soloMinMs: Long = 80,
    private val ratio: Double = 1.6,
    private val confirmations: Int = 2,
    private val ttlMs: Long = 600_000,
    private val alpha: Double = 0.5,
    private val maxUrls: Int = 512,
    private val probeBudgetMs: Long = 700,
) {
    /** url → 单线路解析的底速（EMA）。 */
    private val solo = object : LinkedHashMap<String, Double>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Double>?): Boolean =
            size > maxUrls
    }

    /** prefix → 连续证据次数。 */
    private val hits = HashMap<String, Int>()

    /** prefix → 判定时间。 */
    private val verdicts = HashMap<String, Long>()

    fun observeSolo(prefix: String, url: String, latencyMs: Long, now: Long) {
        if (latencyMs <= 0L) return
        val old = solo[url]
        solo[url] = if (old == null) latencyMs.toDouble() else old * (1 - alpha) + latencyMs * alpha
    }

    /** @return true 表示该前缀**新**被判成串行（供日志用）。 */
    fun observeBatch(prefix: String, probes: List<BatchProbe>, now: Long): Boolean {
        if (probes.size < 2) return false
        val wasSerial = isSerial(prefix, now)
        var strong = false
        val evidence = probes.any { probe ->
            val base = solo[probe.url]
            // ① 单个能过、并发里超时：底速在预算内，却在这一批里撞满预算。
            //    这一条本身就含两个事实（单独通、并发不通），一次就够。
            val queuedOut = probe.status == null && probe.latencyMs >= probeBudgetMs * 9 / 10 &&
                base != null && base <= probeBudgetMs
            if (queuedOut) strong = true
            // ② 同一条地址并发时明显变慢：单个样本会被抖动放大，要连续两次。
            val slower = probe.usable && base != null && base >= soloMinMs &&
                probe.latencyMs >= base * ratio
            queuedOut || slower
        }
        val threshold = if (strong) 1 else confirmations
        val next = if (evidence) (hits[prefix] ?: 0) + 1 else maxOf(0, (hits[prefix] ?: 0) - 1)
        hits[prefix] = next
        if (next >= threshold) {
            verdicts[prefix] = now
        } else if (next == 0) {
            verdicts.remove(prefix)
        }
        return !wasSerial && isSerial(prefix, now)
    }

    fun isSerial(prefix: String?, now: Long): Boolean {
        if (prefix == null) return false
        val at = verdicts[prefix] ?: return false
        if (now - at > ttlMs) {
            verdicts.remove(prefix)
            return false
        }
        return true
    }

    fun describe(prefix: String): String {
        val witness = solo.entries.lastOrNull { prefixOf(it.key) == prefix }
            ?: return "hits=${hits[prefix] ?: 0} no-solo-sample"
        return "hits=${hits[prefix] ?: 0} solo=${witness.value.toLong()} url=${witness.key}"
    }

    fun reset() {
        solo.clear()
        hits.clear()
        verdicts.clear()
    }
}

/**
 * 一条地址所属的「上游通道」标识：`scheme://host[:port]` + 目录部分。
 *
 * 只保留结构，不认任何业务词：
 * - `http://h:1905/relay/a.m3u8` 与 `http://h:1905/relay/b.m3u8` → `http://h:1905/relay`
 * - `http://h:1905/ysp-cast/cast/a.m3u8` → `http://h:1905/ysp-cast/cast`（与上面不同通道）
 * - `http://h:1905/673168256` → `http://h:1905`（没有目录，归到主机根）
 * - 查询串、片段、默认端口（80/443）不参与身份；host 统一小写
 */
internal fun prefixOf(url: String): String? {
    val schemeEnd = url.indexOf("://")
    if (schemeEnd <= 0) return null
    val scheme = url.substring(0, schemeEnd).lowercase()
    val rest = url.substring(schemeEnd + 3)
    val slash = rest.indexOf('/')
    val authority = rest.substring(0, if (slash < 0) rest.length else slash)
    if (authority.isEmpty()) return null
    val path = if (slash < 0) "" else rest.substring(slash).substringBefore('?').substringBefore('#')
    val dirEnd = path.lastIndexOf('/')
    val dir = if (dirEnd > 0) path.substring(0, dirEnd) else ""
    return "$scheme://${normalizeAuthority(authority, if (scheme == "https") "443" else "80")}$dir"
}

/** 小写 host、去掉该 scheme 的默认端口；IPv6 字面量（`[::1]:6610`）保留方括号。 */
private fun normalizeAuthority(authority: String, defaultPort: String): String {
    val lower = authority.lowercase()
    val bracket = lower.indexOf(']')
    // IPv6 字面量里的冒号不是端口分隔，端口分隔只在 ']' 之后。
    val colon = if (bracket >= 0) lower.indexOf(':', bracket) else lower.lastIndexOf(':')
    if (colon <= 0) return lower
    val port = lower.substring(colon + 1)
    return if (port == defaultPort) lower.substring(0, colon) else lower
}