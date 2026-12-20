// SPDX-License-Identifier: GPL-3.0-only
package com.nexttv.core.tv

import android.app.Activity
import android.os.Bundle
import android.util.Log
import android.view.ViewGroup
import android.widget.ScrollView
import android.widget.TextView
import com.nexttv.BuildConfig
import com.nexttv.core.data.M3uParser
import com.nexttv.core.data.Prefs
import com.nexttv.core.data.RouteTopology
import com.nexttv.net.resolveStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import java.util.concurrent.ConcurrentHashMap
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.zip.GZIPInputStream

/**
 * 只在 debug 包里存在：把「真实订阅 → 真实解析 → 线族分簇」这条链在设备上跑一遍，
 * 结果同时打到 logcat（tag `ClusterAudit`）和界面上，方便真机核对规则。
 *
 * 用法：
 * ```
 * adb shell am start -n com.nexttv.rb/com.nexttv.core.tv.ClusterAuditActivity \
 *   -e src "http://192.168.9.115:1905/interface.m3u"
 * ```
 * `-e src` 可重复（src / src1 / src2 …），也可以一个 extra 里用换行分隔多条。
 * 不给地址就只跑内置的异形合成源。
 *
 * `-e mode` 可选：
 * - `cluster`（默认）只看 URL 形态分簇；
 * - `resolve` 跑生产解析，看 302 终点把几族并回去；
 * - `split` 跑出画反证的五步判定链；
 * - `mute` 只把某一族打进冷却（`-e ms`）；
 * - `shape` 跑两轮生产竞速，验证串行通道自测量（`-e ch 台名关键字`）；
 * - `fallback` 按台名推兄弟出口并真探一次（`-e ch 台名关键字`、`-e learn <主清单地址>`、
 *   `-e noseed 1` 关掉登记种子，只看「从主清单学到的出口」能不能单独撑起来）。
 */
class ClusterAuditActivity : Activity() {

    private val tag = "ClusterAudit"

    /** cluster=只按 URL 形态分簇；resolve=真跑生产解析路径，看 302 终点把几族并回去。 */
    private val mode by lazy { intent?.getStringExtra("mode")?.trim().orEmpty().ifBlank { "cluster" } }
    private val cap by lazy { intent?.getStringExtra("cap")?.toIntOrNull() ?: 60 }
    /** 并发与批间隔：网关有额度，批量探活必须能压到 1 并发 + 慢节奏。 */
    private val conc by lazy { (intent?.getStringExtra("conc")?.toIntOrNull() ?: 3).coerceAtLeast(1) }
    private val gap by lazy { intent?.getStringExtra("gap")?.toIntOrNull() ?: 120 }
    /** 只探匹配这个正则的线路，方便定点验证某一段（比如纯数字短链）。 */
    private val only by lazy { intent?.getStringExtra("only")?.trim().orEmpty() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!BuildConfig.DEBUG) {
            finish()
            return
        }
        val report = TextView(this).apply {
            textSize = 9f
            setTextIsSelectable(true)
            setPadding(24, 24, 24, 24)
        }
        setContentView(ScrollView(this).apply {
            addView(report, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        })
        report.text = "跑…"
        Thread {
            val text = runCatching { audit(intent.extras?.let(::collectSources).orEmpty()) }
                .getOrElse { "audit 失败: ${it.stackTraceToString()}" }
            runCatching { File(filesDir, "cluster-audit.txt").writeText(text) }
            runOnUiThread { report.text = text }
            Log.w(tag, "done ${text.length} chars")
        }.start()
    }

    private fun collectSources(bundle: Bundle): List<String> {
        val ordered = ArrayList<String>()
        for (key in listOf("src") + (1..9).map { "src$it" }) {
            bundle.getString(key)?.split('\n')?.forEach { line ->
                val url = line.trim()
                if (url.isNotEmpty() && url !in ordered) ordered += url
            }
        }
        return ordered
    }

    private fun audit(sources: List<String>): String {
        val out = StringBuilder()
        out.appendLine("NextTV 线族分簇 · 设备自检")
        out.appendLine("android=${android.os.Build.VERSION.RELEASE} uriImpl=${java.net.URI::class.java.name}")
        out.appendLine("sources=${sources.size} mode=$mode cap=$cap")
        if (mode == "mute") {
            // 只在进程里把某一族打进冷却，不做别的。随后立刻起播，让真实播放路径
            // 的第一帧去调 notePlayed —— 这才是「出画反证」的真接线验证。
            val ms = intent.getStringExtra("ms")?.toIntOrNull()?.toLong() ?: 60_000L
            val pick = intent.getStringExtra("only")
            sources.firstOrNull()?.let { src ->
                val raw = fetchWithDeadline(src, 25_000).getOrElse { "" }
                val routes = runCatching {
                    M3uParser.parse(raw, "mute").channels.flatMap { it.playbackRoutes }.map { it.url }
                }.getOrDefault(emptyList())
                RouteTopology.reindex(routes)
                val family = routes.groupBy { RouteTopology.prefix(it) }
                    .entries.filter { it.key != RouteTopology.OTHER && it.value.size >= 2 }
                    .let { list -> list.firstOrNull { pick != null && it.key.contains(pick.orEmpty()) } ?: list.firstOrNull() }
                family?.let {
                    FamilyCooldown.mute("st:${it.key}", ms)
                    emit("muted st:${it.key} ${ms}ms routes=${it.value.size}")
                }
            }
            return "mute done"
        }
        if (mode == "split") {
            sources.forEachIndexed { index, url -> out.append(splitOne(index, url)) }
            emit(out.toString())
            return out.toString()
        }
        if (mode == "fallback") {
            sources.forEachIndexed { index, url -> out.append(fallbackOne(index, url)) }
            emit(out.toString())
            return out.toString()
        }
        if (mode == "shape") {
            sources.forEachIndexed { index, url -> out.append(shapeOne(index, url)) }
            emit(out.toString())
            return out.toString()
        }
        if (mode == "resolve") {
            sources.forEachIndexed { index, url -> out.append(resolveOne(index, url)) }
            emit(out.toString())
            return out.toString()
        }
        sources.forEachIndexed { index, url -> out.append(auditOne(index, url)) }
        out.append(auditSynthetic())
        emit(out.toString())
        return out.toString()
    }

    private fun auditOne(index: Int, url: String): String {
        val out = StringBuilder()
        val started = System.currentTimeMillis()
        val fetched = fetchWithDeadline(url, 25_000)
        val fetchMs = System.currentTimeMillis() - started
        val raw = fetched.getOrElse {
            return "AUDIT[$index] $url\n  fetch 失败(${fetchMs}ms): ${it.message}\n\n".also { emit(it) }
        }
        val parsed = runCatching { M3uParser.parse(raw, "audit$index") }
            .getOrElse { return "AUDIT[$index] $url\n  解析失败: ${it.message}\n\n".also { emit(it) } }
        val routes = parsed.channels.flatMap { it.playbackRoutes }.map { it.url }
        out.append(report(index, url, routes, "bytes=${raw.length} fetchMs=$fetchMs skipped=${parsed.skippedUnsupported} dup=${parsed.duplicates}"))
        emit(out.toString())
        return out.toString()
    }

    /**
     * 第三级证据：出画反证。用真实来源里的一族两条线路，在本进程里跑一遍
     * `LineFamily.notePlayed` 的判定链（冷却没冷却、拆过没有、学过终点没有），
     * 让设备上的真实类自己回答「该不该拆」。
     *
     * 这不是我另写一份规则，是直接调生产代码；差别只在于「族冷却」是我显式打进去
     * 的（真实场景要等上游自己报冷却，自动化等不到）。
     */
    private fun splitOne(index: Int, url: String): String {
        val out = StringBuilder()
        val raw = fetchWithDeadline(url, 25_000).getOrElse {
            return "AUDIT[$index] $url\n  fetch 失败: ${it.message}\n\n".also { emit(it) }
        }
        val parsed = runCatching { M3uParser.parse(raw, "audit$index") }
            .getOrElse { return "AUDIT[$index] $url\n  解析失败: ${it.message}\n\n".also { emit(it) } }
        val routes = parsed.channels.flatMap { it.playbackRoutes }.map { it.url }
        RouteTopology.reindex(routes)
        LineFamily.reset()
        FamilyCooldown.reset()
        val family = routes.groupBy { RouteTopology.prefix(it) }
            .entries.firstOrNull { it.key != RouteTopology.OTHER && it.value.size >= 2 }
            ?: return "AUDIT[$index] $url\n  没有两条以上共用一族的前缀，测不了拆分\n\n"
        val prefix = family.key
        val first = family.value[0]
        val second = family.value[1]
        val key = "st:$prefix"

        out.appendLine("AUDIT[$index] $url")
        out.appendLine("  取样族=$prefix（${family.value.size} 条）")
        out.appendLine("  ① 没冷却就出画 → notePlayed=${LineFamily.notePlayed(second)}（应为 false）")
        FamilyCooldown.mute(key, 30_000)
        out.appendLine("  ② 打进 30s 冷却 → cooling=${FamilyCooldown.cooling(key)}")
        out.appendLine("  ③ 冷却中出画 → notePlayed=${LineFamily.notePlayed(second)}（应为 true，且日志有 split）")
        out.appendLine("  ④ 同族再出画 → notePlayed=${LineFamily.notePlayed(second)}（应为 false，只拆一次）")
        LineFamily.noteResolved(first, "http://learned.example/live/x.m3u8")
        out.appendLine("  ⑤ 已学到终点后再出画 → notePlayed=${LineFamily.notePlayed(first)}（应为 false，不覆盖终点）")
        out.appendLine("  stats=${LineFamily.stats()}")
        out.appendLine()
        emit(out.toString())
        return out.toString()
    }

    /**
     * 串行通道自测量在设备上的真接线：用真实源里的一个台，跑两轮生产竞速。
     *
     * - 第一轮故意用 2 并发（盖过 4K 的 1 并发上限，这是测试手段，不是生产值），
     *   同前缀的两条线路一起在飞，给 [SerialChannels] 喂样本；
     * - 第二轮看它有没有学到：学到就只放一条在飞，`raced=` 的批次结构会变。
     *
     * 选台：`-e ch <名称关键字>` 指定；不指定就挑第一个「同前缀 ≥2 条」的台。
     */
    /**
     * 兄弟出口兜底在设备上的真接线：拿真实源里的一个台，看「主出口判死」之后
     * [SiblingFallback] 能不能按地址形状推出兄弟地址，以及那条地址是不是真能出清单。
     *
     * 只发一到两个请求（一个主出口 + 一条兄弟地址），不跑批量、不进竞速。
     * 用法：`-e mode fallback -e ch CCTV16`。
     */
    private fun fallbackOne(index: Int, url: String): String {
        val out = StringBuilder()
        val raw = fetchWithDeadline(url, 25_000).getOrElse {
            return "AUDIT[$index] $url\n  fetch 失败: ${it.message}\n\n".also { emit(it) }
        }
        val parsed = runCatching { M3uParser.parse(raw, "audit$index") }
            .getOrElse { return "AUDIT[$index] $url\n  解析失败: ${it.message}\n\n".also { emit(it) } }
        val pick = intent.getStringExtra("ch")?.trim().orEmpty()
        val routes = parsed.channels
            .filter { pick.isEmpty() || it.name.contains(pick) }
            .flatMap { it.playbackRoutes }
        out.appendLine("AUDIT[$index] $url")
        out.appendLine("  pick=$pick routes=${routes.size}")
        if (routes.isEmpty()) {
            out.appendLine("  没有匹配的台"); out.appendLine(); return out.toString()
        }
        com.nexttv.net.SiblingFallback.reset()
        SiblingMounts.reset()
        // `-e noseed 1`：关掉人工登记的兜底种子，验证「纯靠清单学习」也能找到出口。
        SiblingMounts.seedsEnabled = intent?.getStringExtra("noseed")?.trim() != "1"
        routes.forEach { SiblingMounts.learn(it.url) }
        // `-e learn <清单地址>`：先真拉一份清单喂给学习器（模拟「这台主机自己说过」）。
        intent?.getStringExtra("learn")?.trim()?.takeIf { it.isNotEmpty() }?.let { probeUrl ->
            val body = fetchWithDeadline(probeUrl, 20_000).getOrElse { "" }
            SiblingMounts.learnPlaylist(probeUrl, body)
            out.appendLine("  learn $probeUrl bytes=${body.length}")
        }
        routes.distinctBy { it.url }.take(6).forEach { route ->
            val siblings = SiblingMounts.siblings(route.url)
            out.appendLine("  ${route.url}")
            out.appendLine("    isSibling=${SiblingMounts.isSibling(route.url)} 兄弟=${siblings.size} $siblings")
            siblings.take(2).forEach { candidate ->
                val t0 = android.os.SystemClock.uptimeMillis()
                val resolved = runCatching {
                    kotlinx.coroutines.runBlocking {
                        com.nexttv.net.resolveStream(candidate, emptyMap(), false, probe = true)
                    }
                }
                val ms = android.os.SystemClock.uptimeMillis() - t0
                out.appendLine("    probe $candidate -> mime=${resolved.getOrNull()?.mime} ms=$ms err=${resolved.exceptionOrNull()?.message}")
            }
        }
        out.appendLine()
        return out.toString()
    }

    private fun shapeOne(index: Int, url: String): String {
        val out = StringBuilder()
        val raw = fetchWithDeadline(url, 25_000).getOrElse {
            return "AUDIT[$index] $url\n  fetch 失败: ${it.message}\n\n".also { emit(it) }
        }
        val parsed = runCatching { M3uParser.parse(raw, "audit$index") }
            .getOrElse { return "AUDIT[$index] $url\n  解析失败: ${it.message}\n\n".also { emit(it) } }
        val pick = intent.getStringExtra("ch")?.trim().orEmpty()
        // 单份源解析出来的每个频道只有一条线路（同一台的多条线路是解析结果里的
        // 多条同名频道，合并发生在仓库层）。这里按名字把同名线路拼回一个台，
        // 正是 RouteRacer 在换台时看到的那份 routes。
        val byName = parsed.channels.groupBy { it.name }.mapValues { (_, list) ->
            list.flatMap { it.playbackRoutes }
        }
        val candidate = byName.entries
            .filter { it.value.size >= 2 }
            .map { entry ->
                val groups = entry.value.groupBy { prefixOf(it.url) }
                Triple(entry.key, entry.value, groups.values.maxOfOrNull { it.size } ?: 0)
            }
            .filter { it.third >= 2 }
            .filter { pick.isEmpty() || it.first.contains(pick) }
            .maxByOrNull { it.third }
        val channelName = candidate?.first
        val routes = candidate?.second
        if (routes == null) return buildString {
            appendLine("AUDIT[$index] $url")
            appendLine("  没有「同前缀 ≥2 条」的台，测不了串行形状（pick=$pick）")
            appendLine("  channels=${parsed.channels.size} 同名组=${byName.size}")
            byName.entries.sortedByDescending { it.value.size }.take(6).forEach { (name, urls) ->
                appendLine("    $name routes=${urls.size} 前缀=${urls.map { prefixOf(it.url) }.distinct()}")
            }
            appendLine()
        }.also { emit(it) }
        val app = application as com.nexttv.core.App
        // 只比同一个目录：同前缀的两条以上线路才是「能不能并发」这个问题本身。
        val group = routes.groupBy { prefixOf(it.url) }.maxByOrNull { it.value.size }
        val picked = group?.value.orEmpty()
        val prefix = group?.key

        out.appendLine("AUDIT[$index] $url")
        out.appendLine("  取样台=$channelName 前缀=$prefix routes=${picked.size}")
        SerialChannels.reset()
        // 先按生产路径（预热 / 起播前校验用的同一段代码）把每条线路单独跑一次，
        // 这就是「底速」样本；之后并发跑才知道同一条地址被压慢了没有。
        picked.forEach { route ->
            val started = System.currentTimeMillis()
            val ok = runCatching { runBlocking { resolveStream(route.url, probe = true) } }
            out.appendLine("  单跑 ${route.url.substringAfterLast('/')} ${System.currentTimeMillis() - started}ms ok=${ok.isSuccess}")
        }
        repeat(2) { round ->
            val started = System.currentTimeMillis()
            val outcome = runBlocking {
                RouteRacer.race(app, picked, picked.indices.toList(), 2)
            }
            val cost = System.currentTimeMillis() - started
            out.appendLine(
                "  第${round + 1}轮 raced=${outcome.raced} winner=${outcome.winner} cost=${cost}ms " +
                    "timings=${outcome.timings}",
            )
            if (prefix != null) out.appendLine("    前缀 $prefix 串行=${SerialChannels.isSerialPrefix(prefix)}")
        }
        out.appendLine()
        emit(out.toString())
        return out.toString()
    }

    /**
     * 第二级证据：真跑生产解析路径（[resolveStream] probe=true，内部就是播放与竞速
     * 用的同一段代码），让 `LineFamily.noteResolved` 学到 302 终点，再看结构族收成了
     * 几族。只跑「结构上还没被合并」的线路（族内 ≤2 条），那些才是需要终点去收敛的。
     *
     * 上游压力按低并发方针控制：并发 3、每批之间停 120ms、总数由 `cap` 封顶。
     */
    private fun resolveOne(index: Int, url: String): String {
        val out = StringBuilder()
        val fetched = fetchWithDeadline(url, 25_000)
        val raw = fetched.getOrElse {
            return "AUDIT[$index] $url\n  fetch 失败: ${it.message}\n\n".also { emit(it) }
        }
        val parsed = runCatching { M3uParser.parse(raw, "audit$index") }
            .getOrElse { return "AUDIT[$index] $url\n  解析失败: ${it.message}\n\n".also { emit(it) } }
        val allRoutes = parsed.channels.flatMap { it.playbackRoutes }.map { it.url }
        RouteTopology.reindex(allRoutes)
        LineFamily.reset()
        // 先把自己这次 reindex 的结构前缀钉住：App 启动后还会用自己的频道集再 reindex 一次，
        // 索引被换掉之后现场算 prefix 得到的就不是这份源的结果了（第一版就吃了这个亏）。
        val prefixes = allRoutes.associateWith { RouteTopology.prefix(it) }
        val structural = allRoutes.groupBy { prefixes.getValue(it) }
        // 结构层已经认出来的大族（relay/proxy 这种）不用再探：它们 200 直出，探了也学不到东西。
        val pattern = only.takeIf { it.isNotEmpty() }?.let { runCatching { Regex(it) }.getOrNull() }
        val targets = structural.entries
            .filter { it.value.size <= 2 }
            .flatMap { it.value }
            .distinct()
            .filter { pattern == null || pattern.containsMatchIn(it) }
            .take(cap)
        out.appendLine("AUDIT[$index] $url")
        out.appendLine("  routes=${allRoutes.size} 结构族=${structural.size} 待探=${targets.size}（cap=$cap，并发 $conc，间隔 ${gap}ms）")

        val results = ConcurrentHashMap<String, String>()
        val startedAt = System.currentTimeMillis()
        runBlocking(Dispatchers.IO) {
            targets.chunked(conc).forEach { batch ->
                coroutineScope {
                    batch.map { route ->
                        async {
                            // 必须带 App 自己的 UA：网关对没有 UA 的请求会回 200 + 一段错误正文，
                            // 探针会把它当成「同主机直出」，第一版就这么把 51 条数字短链看错了。
                            val outcome = runCatching {
                                resolveStream(route, headers = mapOf("User-Agent" to Prefs.DEFAULT_UA), probe = true)
                            }
                            results[route] = outcome.map { it.url }.getOrElse { "ERR ${it.message}" }
                        }
                    }.awaitAll()
                }
                delay(gap.toLong())
            }
        }
        val elapsed = System.currentTimeMillis() - startedAt
        val ok = results.values.count { !it.startsWith("ERR ") }
        out.appendLine("  探完 ${results.size} 条（${elapsed}ms，成功 $ok 失败 ${results.size - ok}）")
        results.filterValues { it.startsWith("ERR ") }.entries.take(6).forEach {
            out.appendLine("  失败 ${it.value} ← ${it.key}")
        }

        runCatching {
            File(filesDir, "resolve-$index.txt").writeText(
                results.entries.joinToString("\n") { "${it.key}\t${it.value}" },
            )
        }
        val sameHost = results.count { (start, end) -> !end.startsWith("ERR ") && hostKey(start) == hostKey(end) }
        val crossHost = results.values.count { it.startsWith("ERR ") || true } - sameHost - results.values.count { it.startsWith("ERR ") }
        out.appendLine("  终点分布：同主机 $sameHost 条，跨主机 $crossHost 条")
        results.filterValues { !it.startsWith("ERR ") }
            .map { (start, end) -> hostKey(end) to (hostKey(start) == hostKey(end)) }
            .groupBy { it }
            .entries.sortedByDescending { it.value.size }.take(6).forEach { (key, list) ->
                out.appendLine("  ${list.size} 条 → ${key.first}${if (key.second) "（与起点同主机，学不到上游）" else ""}")
            }

        fun familyOf(route: String): String =
            if (LineFamily.of(route).startsWith("up:")) LineFamily.of(route) else "st:" + prefixes.getValue(route)
        val after = allRoutes.groupBy { familyOf(it) }
        val learned = after.entries.filter { it.key.startsWith("up:") }
        out.appendLine("  解析后族=${after.size}（其中靠终点认定 ${learned.size} 族，覆盖 ${learned.sumOf { it.value.size }} 条）" +
            " ${LineFamily.stats()}")
        // 结构族 → 终点族：并了多少，是这一级的核心结论。
        learned.sortedByDescending { it.value.size }.take(10).forEach { entry ->
            val merged = entry.value.map { prefixes.getValue(it) }.distinct()
            if (merged.size <= 1) return@forEach
            out.appendLine("  ${merged.size} 个结构族 → ${entry.key}（${entry.value.size} 条）")
        }
        val unlearned = after.entries.filter { !it.key.startsWith("up:") }
        out.appendLine("  仍是结构族 ${unlearned.size} 个，最大 ${unlearned.maxOfOrNull { it.value.size } ?: 0} 条")
        out.appendLine()
        emit(out.toString())
        return out.toString()
    }

    /** 四种写法各来一份，验证「换一份没见过的源」不靠任何写死的路径约定。 */
    private fun auditSynthetic(): String {
        val out = StringBuilder()
        out.appendLine("== 合成源（不联网，只验规则形态）")
        val cases = listOf(
            "扁平 /v1/<频道>" to listOf(
                "http://flat.example/v1/cctv1", "http://flat.example/v1/cctv2", "http://flat.example/v1/hunan",
            ),
            "两级 /live/<上游>/<频道>" to listOf(
                "http://two.example/live/upA/cctv1", "http://two.example/live/upA/cctv2", "http://two.example/live/upB/hunan",
            ),
            "一频道一域名" to listOf(
                "http://a.example/cctv1.m3u8", "http://b.example/cctv2.m3u8", "http://c.example/hunan.m3u8",
            ),
            "客户端前缀 /<客户端>/<频道>/index" to listOf(
                "http://cli.example/android/cctv1/index.m3u8", "http://cli.example/android/cctv2/index.m3u8",
                "http://cli.example/ios/cctv1/index.m3u8",
            ),
        )
        cases.forEachIndexed { index, (label, routes) ->
            out.append(report(index, label, routes, "synthetic"))
        }
        out.appendLine()
        emit(out.toString())
        return out.toString()
    }

    private fun report(index: Int, label: String, routes: List<String>, extra: String): String {
        val out = StringBuilder()
        if (routes.isEmpty()) return "AUDIT[$index] $label 没有线路\n\n"
        RouteTopology.reindex(routes)
        val families = routes.groupBy { RouteTopology.prefix(it) }
        val hosts = routes.map { hostKey(it) }.toSet()
        val other = families[RouteTopology.OTHER]?.size ?: 0
        val perHost = routes.groupBy { hostKey(it) }
            .mapValues { (_, list) -> list.map { RouteTopology.prefix(it) }.toSet() }
        out.appendLine("AUDIT[$index] $label")
        out.appendLine("  routes=${routes.size} hosts=${hosts.size} families=${families.size} other=$other " +
            "single=${families.count { it.value.size == 1 }} max=${families.maxOf { it.value.size }} $extra")
        out.appendLine("  一个 host 被拆开: ${perHost.count { it.value.size > 1 }} 个")
        families.entries.sortedByDescending { it.value.size }.take(6).forEach {
            out.appendLine("  ${it.value.size} 条 → ${it.key}")
        }
        perHost.filter { it.value.size > 1 }.entries.sortedByDescending { it.value.size }.take(4).forEach {
            out.appendLine("  拆开 ${it.key}: ${it.value.size} 族 → ${it.value.joinToString(" | ")}")
        }
        out.appendLine()
        return out.toString()
    }

    private fun hostKey(url: String): String {
        val uri = runCatching { java.net.URI(url.trim()) }.getOrNull() ?: return url
        val host = uri.host?.lowercase().orEmpty()
        if (host.isEmpty()) return url
        val port = uri.port
        return if (port > 0 && port != 80 && port != 443) "$host:$port" else host
    }

    private fun emit(chunk: String) {
        chunk.lineSequence().filter { it.isNotBlank() }.forEach { Log.w(tag, it.trim()) }
    }

    /**
     * 硬截止：`HttpURLConnection` 的 readTimeout 只管已连接后的读，TLS 握手卡住时不会
     * 被它掐断（实测 zhi35 这家就这样挂在握手）。自检工具不能跟着一起挂，所以把整个
     * fetch 扔到临时线程里，到点就放弃、继续下一条源。
     */
    private fun fetchWithDeadline(url: String, millis: Long): Result<String> {
        var outcome: Result<String>? = null
        val worker = Thread { outcome = runCatching { fetch(url) } }
        worker.isDaemon = true
        worker.start()
        worker.join(millis)
        if (worker.isAlive) return Result.failure(java.io.IOException("超过 ${millis}ms 未完成（握手挂住）"))
        return outcome ?: Result.failure(java.io.IOException("无结果"))
    }

    private fun fetch(url: String): String {
        // 手机到某些站点（GitHub Pages 一类）会卡在 TLS 握手，那种源直接从本地喂文件，
        // 解析和分簇仍然跑在设备上，验的还是同一段代码。
        if (url.startsWith("file:") || url.startsWith("/")) {
            return java.io.File(url.removePrefix("file:")).readText()
        }
        var current = URL(url)
        repeat(5) {
            val conn = (current.openConnection() as HttpURLConnection).apply {
                connectTimeout = 12_000
                readTimeout = 20_000
                instanceFollowRedirects = false
                setRequestProperty("User-Agent", "NextTV-Audit/1.0")
                setRequestProperty("Accept", "*/*")
                setRequestProperty("Accept-Encoding", "gzip")
            }
            val code = conn.responseCode
            if (code in 300..399) {
                val next = conn.getHeaderField("Location")
                conn.disconnect()
                if (next.isNullOrBlank()) error("重定向无 Location")
                current = URL(current, next)
                return@repeat
            }
            if (code !in 200..299) {
                conn.disconnect()
                error("HTTP $code")
            }
            val stream = conn.inputStream
            val body = (if (conn.contentEncoding?.contains("gzip", true) == true) GZIPInputStream(stream) else stream)
                .bufferedReader().use { it.readText() }
            conn.disconnect()
            return body
        }
        error("重定向过多")
    }
}