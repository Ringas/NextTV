// SPDX-License-Identifier: GPL-3.0-only
package com.nexttv.core.tv

import com.nexttv.core.log.LogTags

import android.os.SystemClock
import com.nexttv.core.data.RouteTopology
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/**
 * 上游「线」的归属：同一个额度下面挂着的那些线路算一族。
 *
 * 这里不认任何具体写法（relay / proxy / 纯数字），族是**三级证据**叠出来的：
 *
 *  1. **结构**（[RouteTopology]）：某个路径段被多条线路共用 → 它是上游分组；
 *     只被这一条用 → 它是频道自己的标识。换订阅源自动重算。
 *  2. **302 终点**（[noteResolved]）：手动跟跳时我们看到线路真正落到哪个主机，
 *     那才是「哪一家」。2026-12-19 三源真机实测：1905 全部 86 条单线路里只有 13
 *     条跨主机（分散在 4 个咪咕主机上），zbds / zhi35 抽样跨主机为 0——所以这一级
 *     只补网关把下一跳藏起来的源，主力永远是结构层。
 *  3. **出画反证**（[notePlayed]）：某族正在冷却，同族却有线路出了画，说明这一族
 *     被合得太粗——把这个结构前缀单独拆出来，之后不再陪跑。
 *
 * 三级的顺序就是「越往后越硬」：终点比猜测硬，出画比终点硬。全部只在本进程内
 * 生效，重启后重新学，不留过期结论。
 */
internal object LineFamily {
    const val OTHER = RouteTopology.OTHER

    /** 学到的条目上限。订阅几千条时也只是内存里几个 KB，超了整表清空重学。 */
    private const val LEARN_CAP = 2048

    /** 线路地址 → 302 终点主机。key 用原地址，连带 query 一起，避免同路径不同源串台。 */
    private val upstream = ConcurrentHashMap<String, String>()

    /** 结构前缀 → true。被「出画反证」拆出来的族，永久优先于结构推断。 */
    private val split = ConcurrentHashMap<String, Boolean>()

    private val learns = AtomicLong()
    private val splits = AtomicLong()

    /** 这条线路算哪一族。 */
    fun of(url: String): String {
        upstream[url.trim()]?.let { return "up:$it" }
        val prefix = RouteTopology.prefix(url)
        if (prefix == OTHER) return OTHER
        if (split.containsKey(prefix)) return "sp:$prefix"
        return structured(prefix)
    }

    /**
     * 记录一条线路跳转后的真实主机。
     *
     * 同主机内的路径改写不算上游信息，没有学习价值；跨主机才说明「这一条实际走的
     * 是哪一家」，那正是分族要的答案。
     */
    fun noteResolved(startUrl: String, finalUrl: String) {
        val start = hostOf(startUrl) ?: return
        val end = hostOf(finalUrl) ?: return
        if (start == end) return
        if (upstream.size > LEARN_CAP) upstream.clear()
        val key = startUrl.trim()
        if (upstream.put(key, end) == null) {
            learns.incrementAndGet()
            // 必须用 w：release 里 d/i 会被剥掉，电视上的 logcat 只剩 w 以上。
            runCatching { android.util.Log.w(LogTags.FAMILY, "upstream $start -> $end") }
            persist?.let { it(snapshot()) }
        }
    }

    /**
     * 一条线路出画了（首帧或探针验到清单）。
     *
     * 如果它所在的族此刻正在冷却，说明冷却扣在了不该扣的头上：这条前缀不属于那
     * 一家。把它拆成独立族并记账，下一条同前缀的线路不必再陪跑。
     *
     * @return 本次是否学出了一次拆分
     */
    fun notePlayed(url: String): Boolean {
        val key = url.trim()
        if (upstream.containsKey(key)) return false
        val prefix = RouteTopology.prefix(url)
        if (prefix == OTHER) return false
        if (!FamilyCooldown.cooling(structured(prefix))) return false
        if (split.putIfAbsent(prefix, true) != null) return false
        splits.incrementAndGet()
        runCatching {
            android.util.Log.w(
                LogTags.FAMILY,
                "split $prefix（同族在冷却但它出了画，判定合得太粗）total=${splits.get()}",
            )
        }
        persist?.let { it(snapshot()) }
        return true
    }

    /** 拆分/学习统计，写进播放详情的诊断行。 */
    fun stats(): String = "learn=${learns.get()} split=${splits.get()} up=${upstream.size}"

    /**
     * 跨进程重启保留「硬证据」（302 终点、出画反证）。
     *
     * 结构层每次都能重算，但终点和出画是实测来的，重启就忘会让每次冷启动的头两台
     * 重新踩一遍同样的坑。只留这两级，且带 TTL（见 [LineFamilyStore]）——过期结论
     * 比没有结论更糟。
     */
    var persist: ((Snapshot) -> Unit)? = null

    internal data class Snapshot(val upstream: Map<String, String>, val split: Set<String>)

    internal fun snapshot(): Snapshot = Snapshot(HashMap(upstream), HashSet(split.keys))

    internal fun restore(up: Map<String, String>, splits: Collection<String>) {
        if (up.isNotEmpty()) {
            upstream.clear()
            up.entries.take(LEARN_CAP).forEach { (k, v) -> upstream[k] = v }
        }
        if (splits.isNotEmpty()) {
            splits.forEach { split.putIfAbsent(it, true) }
        }
    }

    fun reset() {
        upstream.clear()
        split.clear()
        learns.set(0)
        splits.set(0)
    }

    private fun structured(prefix: String): String = "st:$prefix"

    private fun hostOf(url: String): String? =
        runCatching { java.net.URI(url.trim()).host?.lowercase() }.getOrNull()?.takeIf { it.isNotBlank() }
}

/**
 * 按线族记账的冷却簿。
 *
 * 与 [GatewayCooldown] 的分工：那是「网关自己忙」（全局，所有请求一起停），这是
 * 「某一家上游拒了我们」（分族，只停那一家）。用全局冷却会连累另一家还能播的线，
 * 所以必须分开记。
 */
/**
 * 单调时钟。JVM 单测里 `SystemClock` 是桩（会抛「not mocked」），退到墙上时钟即可：
 * 冷却只需要「一直往前走」，两种来源都满足。
 */
internal val DefaultClock: () -> Long = {
    runCatching { SystemClock.elapsedRealtime() }.getOrNull() ?: System.currentTimeMillis()
}

internal class FamilyCooldowns(private val clock: () -> Long = DefaultClock) {
    private val until = ConcurrentHashMap<String, Long>()

    /**
     * 这一族是「什么时候开始」被拒的。
     *
     * 和 [until] 分开记，是因为跳台挑台时要区分「刚拒了我们的这一族」和「早就挂掉的
     * 那一族」：前者必须避开（它刚刚说过不许来），后者只是没恢复，避不避都一样。
     * 没有这个时间戳就只能把当前台的全部族一起拉黑——多线路台（relay+proxy）会因此
     * 连自己那条好路都被判掉。
     */
    private val since = ConcurrentHashMap<String, Long>()

    /**
     * 这一族是「怎么被拒的」。
     *
     * 两种证据的价值差一个量级，等待策略要据此分档：`status` 是上游自己回的
     * `Retry-After`，说几秒就几秒；`body` 是从中文正文里猜出来的秒数，通常偏保守
     * （写 12 秒，实际两三秒就通了）。等的时候不能一视同仁。
     */
    private val src = ConcurrentHashMap<String, String>()

    fun mute(family: String, ms: Long, source: String = "") {
        if (family.isBlank() || ms <= 0L) return
        val now = clock()
        val target = now + ms
        until.merge(family, target) { a, b -> maxOf(a, b) }
        since[family] = now
        if (source.isNotEmpty()) src[family] = source
    }

    /**
     * 线路级冷却：上游只说了「这一条不行」的时候，只停这一条。
     *
     * 网关型的源很常见——它把上百个频道全挂在同一个前缀下，可它对某一条频道的上游
     * 抓取失败时，只在**那一条**的正文里说「主备 CDN 均 403，30 秒内不再向官方请求」。
     * 以前这句话被记成整族冷却：同一个台里另一档还活着的线路（4K 版）跟着被跳过，
     * 界面直接落到「源站繁忙」。实测 1905 源的 CCTV16 就是这样：1080p 线被源端
     * 403 限流，4K 线完全正常，却一起陪跑了 30 秒。
     *
     * 所以正文级证据先记本条线路；同一个族里被拒的**不同线路**攒够几条
     * （见 [com.nexttv.core.tv.UpstreamGate] 的 burst 规则），才升级成整族冷却——
     * 那时才真的是「这一家挂了」，也正是「跳过已满额度的簇」要的效果。
     */
    private val lineUntil = ConcurrentHashMap<String, Long>()
    private val lineSrc = ConcurrentHashMap<String, String>()

    fun muteLine(url: String, ms: Long, source: String = "") {
        val key = url.trim()
        if (key.isEmpty() || ms <= 0L) return
        val target = clock() + ms
        lineUntil.merge(key, target) { a, b -> maxOf(a, b) }
        if (source.isNotEmpty()) lineSrc[key] = source
    }

    fun lineRemainingMs(url: String): Long =
        ((lineUntil[url.trim()] ?: 0L) - clock()).coerceAtLeast(0L)

    fun lineCooling(url: String): Boolean = lineRemainingMs(url) > 0L

    fun lineSourceOf(url: String): String = lineSrc[url.trim()].orEmpty()

    /** 这一条线路此刻该不该等：本条线路自己，或它所在的整族。 */
    fun routeRemainingMs(url: String): Long = maxOf(lineRemainingMs(url), remainingMs(LineFamily.of(url)))

    fun routeCooling(url: String): Boolean = routeRemainingMs(url) > 0L

    /** 冷却来源：`status`（429/5xx + Retry-After）或 `body`（正文自报）；空=未知。 */
    fun sourceOf(family: String): String = src[family].orEmpty()

    fun remainingMs(family: String): Long =
        ((until[family] ?: 0L) - clock()).coerceAtLeast(0L)

    fun cooling(family: String): Boolean = remainingMs(family) > 0L

    /** 近 [windowMs] 内才被拒、且此刻仍在冷却的族。挑台时这些必须避开。 */
    fun recentlyCooled(windowMs: Long): Set<String> {
        if (until.isEmpty()) return emptySet()
        val now = clock()
        return until.entries
            .filter { it.value > now && now - (since[it.key] ?: 0L) <= windowMs }
            .mapTo(LinkedHashSet()) { it.key }
    }

    /** 所有线族里最长的剩余冷却，用于「全都在冷却」时决定等多久。 */
    fun maxRemainingMs(): Long =
        until.values.maxOfOrNull { it - clock() }?.coerceAtLeast(0L) ?: 0L

    fun reset() {
        until.clear()
        since.clear()
        src.clear()
        lineUntil.clear()
        lineSrc.clear()
    }
}

internal val FamilyCooldown = FamilyCooldowns()

/**
 * 「上游拒绝了我们」的统一入口。
 *
 * 两条路径都要走这里，否则会各认各的：真正起播时的 [com.nexttv.net.resolveStream]，
 * 和竞速探活时的 [RouteRacer]。2026-12-19 电视实测就是这么漏的——竞速探活只把
 * 网关那句「链接请求失败」判成 gatewayBusy（不判死），却没记族冷却，于是 relay
 * 每切一个台都被重新探一次，永远学不到它自己说的「17 秒后再来」。
 */
internal object UpstreamGate {
    /** 少于这么多条的源，一个族占一半也可能只是小源，不必告警。 */
    private const val BROAD_FAMILY_MIN_ROUTES = 40

    /** 一族占到全源这么多百分比，就认为结构层没分出信息。 */
    private const val BROAD_FAMILY_SHARE_PERCENT = 55L

    /**
     * 认得出来就记一笔，返回本次记录的冷却毫秒数。
     *
     * 网关自己忙（批量探测限流）走 [GatewayCooldown] 的全局闸门；上游拒绝某一
     * 家才按线族记账。两者互斥，不能互相顶替。
     */
    fun note(url: String, body: String): Long? {
        // 正文说了「限流」（通行说法）：这是网关自己忙，不归某一家，直接走全局闸门，
        // 也不该顺带给这一族记冷却。
        if (GatewayCooldown.isThrottleBody(body)) {
            GatewayCooldown.mute(GatewayCooldown.THROTTLE_MUTE_MS)
            runCatching { android.util.Log.w(LogTags.THROTTLE, "gateway throttle: ${body.take(40).replace('\n', ' ')}") }
            return null
        }
        // 行为判据：短时间内被连着拒了好几条不同地址。这仍然只算「顺手把全局闸门收紧
        // 一点」，不改变这一族的记账——三条不同地址恰好都坏掉是可能的，不能因为
        // 猜「我们在撞额度」就把真正坏掉的那一族漏记。
        if (GatewayCooldown.noteRejection(url)) {
            GatewayCooldown.mute(GatewayCooldown.THROTTLE_MUTE_MS)
            runCatching { android.util.Log.w(LogTags.THROTTLE, "rejection burst: ${body.take(40).replace('\n', ' ')}") }
        }
        val ms = GatewayCooldown.upstreamCooldownMs(body) ?: return null
        // 正文里有没有明确写「N 秒」是两种证据：写了就照它的点等，只写了「现在不给」
        // 就只能先压进加载区试一次。日志里用 body-n / body 区分，排查时一眼看得出。
        val source = if (GatewayCooldown.explicitSecondsMs(body) != null) "body-n" else "body"
        val detail = body.take(60).replace('\n', ' ')
        // 正文是「这一次请求」的回执：先只停这一条线路，不连累同族里还活着的另一档
        // （同一台的 4K 版往往就是另一条线路）。
        FamilyCooldown.muteLine(url, ms, source)
        runCatching { android.util.Log.w(LogTags.NOTICE, "line=$url cooling=${ms}ms src=$source detail=$detail") }
        // 不升级成整族冷却：同一个网关下不同频道的限流是各自的事，一族里还活着的
        // 线路（同一台的 4K 版就是）必须继续可试。真要停整族只有一种证据——上游用
        // 429/Retry-After 明说「别再来」，那条走 noteStatus。
        return ms
    }

    /**
     * 429/5xx 且带 `Retry-After`：按这一族记账。
     *
     * 为什么只在这个头存在时才记：不带头的 429 多半是**我们**打太急（网关级限流），
     * 记到某一家头上会把本来好好的上游一起拉黑；带了头就是上游自己说「我这条要歇
     * N 秒」，这是最可信的信号，比从中文正文里猜秒数强，也不针对任何一家。
     *
     * 返回记下的毫秒数；null 表示不属于这种情形（调用方照旧走全局闸门）。
     */
    fun noteStatus(url: String, code: Int?, retryAfter: String?): Long? {
        if (code == null) return null
        val busy = code == 429 || code in 500..599
        if (!busy) return null
        val ms = GatewayCooldown.retryAfterMs(retryAfter) ?: return null
        return muteFamily(url, ms, source = "status", detail = "code=$code retry-after=${retryAfter?.trim()}")
    }

    /** 记一族冷却；结构上分不出信息的大族不记（见 [note] 的说明）。 */
    private fun muteFamily(url: String, ms: Long, source: String, detail: String): Long? {
        // 结构层在有些源上分不出信息：整份订阅都挂在同一个共用段下，那一族就等于全源。
        // 这种族一扣冷却就是「一家上游忙，全源陪跑」，比不扣更糟。宁可让那几条线自己
        // 快速失败、按接触预算收手，也不做这种全局牵连。
        val prefix = RouteTopology.prefix(url)
        val breadth = RouteTopology.sizeOf(prefix)
        val total = RouteTopology.total()
        if (prefix != RouteTopology.OTHER && total >= BROAD_FAMILY_MIN_ROUTES && breadth * 100L >= total * BROAD_FAMILY_SHARE_PERCENT) {
            runCatching { android.util.Log.w(LogTags.NOTICE, "family-too-broad prefix=$prefix size=$breadth total=$total cooling=${ms}ms（源没有可分的信息，不记冷却）") }
            return null
        }
        val family = LineFamily.of(url)
        FamilyCooldown.mute(family, ms, source)
        // 必须用 w：release 里 v/d/i 会被 proguard 剥掉，i 打的日志在电视上看不见。
        runCatching { android.util.Log.w(LogTags.NOTICE, "family=$family cooling=${ms}ms src=$source url=$url detail=$detail") }
        return ms
    }
}