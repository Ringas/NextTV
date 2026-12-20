// SPDX-License-Identifier: GPL-3.0-only
package com.nexttv.core.tv

import com.nexttv.core.log.LogTags

import android.os.SystemClock
import com.nexttv.core.App
import com.nexttv.core.data.Channel
import com.nexttv.core.data.ChannelRoute
import com.nexttv.core.data.playbackHeaders
import com.nexttv.net.supportsHttpPlayback
import java.net.HttpURLConnection
import java.net.URL
import java.nio.charset.StandardCharsets
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Concurrent first-byte race across a channel's routes.
 *
 * The point is to stop guessing route order: every candidate is asked for its
 * first bytes at the same moment and whichever answers first wins. A route that
 * needs 1.4 s to open a session loses to one that needs 300 ms, and the viewer
 * gets the fast one on the first try instead of after a failed attempt.
 *
 * Budgets are deliberately small, because the upstream relay meters concurrent
 * sessions per channel:
 *  - 4K / UHD: no race at all (a parallel pull would eat the current stream's
 *    bitrate), so [concurrencyFor] returns 1 and the race is skipped.
 *  - 1080p: two probes in flight.
 *  - SD/HD: at most three.
 * A probe reads [PROBE_BYTES] bytes and hangs up, so its cost is one request
 * head, not one extra viewer.
 */
internal object RouteRacer {
    /** 在途探测连接：换台/窗口结束时主动断开，避免被取消的阻塞读继续占着上游连接。 */
    private val activeConnections = ConcurrentHashMap<HttpURLConnection, Long>()
    private val raceSeq = java.util.concurrent.atomic.AtomicLong()
    private fun track(connection: HttpURLConnection, raceId: Long) { activeConnections[connection] = raceId }
    private fun close(connection: HttpURLConnection?) {
        if (connection == null) return
        activeConnections.remove(connection)
        runCatching { connection.disconnect() }
    }
    /** 断开指定批次（或全部）仍在途的探测连接；旧批次不会误伤新批次。 */
    internal fun cancelActiveProbes(raceId: Long? = null) {
        val victims = activeConnections.entries
            .filter { raceId == null || it.value == raceId }
            .map { it.key }
        victims.forEach { close(it) }
    }
    private const val PROBE_TIMEOUT_MS = 700
    /**
     * 网关的「/数字」线路（`/673168256`）不是直链：1905 → gslbmgsplive →
     * mgsp-xx:8088 → 清单，要跟 2–3 跳。实测 curl -L 全程 0.7 s，但每一跳
     * 都要重新建连，移动网络下单跳就可能逼近 1 s。原来每跳都用 900 ms，
     * 第二跳一慢就整条判死——现场抓的 48 次探针里有 20 次是这一类线路回
     * `status=null`，而同一地址换 curl 就能拿到正常主清单。
     */
    private const val NUMERIC_HOP_TIMEOUT_MS = 2_200
    private const val PROBE_BYTES = 4096
    /** Budget for the second hop of a master playlist; short enough to fit the race window. */
    // 网关 4K 的 relay 首跳只回一个主清单，指向 /ysp-cast/，而转封装会话
    // 冷启实测 1.6–1.9 s（暖了 109 ms）。原来给 700 ms，等于每次冷启动都
    // 把一条能播的 4K 判死，观众看到的是「4K 一律黑屏、重试又能播」。
    private const val VARIANT_TIMEOUT_MS = 2_500
    /**
     * 事前竞速的短窗口：换台时最多等 0.7 秒，谁先给出**真清单**谁赢。
     * 只读清单开头几 KB 就断开；窗口到点没结论就回到分轮起播（0.7 → 1.2 →
     * 2.5 s → 完整耐心），加时不算新请求。
     */
    internal const val WINDOW_MS = 700L

    internal data class Probe(
        val status: Int?,
        val latencyMs: Long,
        val usable: Boolean,
        /** 只有硬错误（地址失效/被拒/格式无效）才为 true；忙和慢不算。 */
        val definitive: Boolean = false,
    )

    internal data class Outcome(
        /** Route index that answered first with usable media, null when nobody did. */
        val winner: Int?,
        /** How many probes actually ran (0 when the race was skipped). */
        val raced: Int,
        /** True when the relay pushed back (429/503); the caller should stop racing. */
        val throttled: Boolean,
        /** Latency of every route that answered, for the log line. */
        val timings: List<Pair<Int, Long>> = emptyList(),
        /**
         * Raw result of every probe that finished, including the failures. The
         * caller needs the difference between "answered with a broken manifest"
         * and "never answered at all": only the former justifies dropping to a
         * lower quality tier before painting.
         */
        val probes: Map<Int, Probe> = emptyMap(),
    )

    /**
     * Parallel pull budget. UHD is never raced: the extra session would compete
     * with the stream the viewer is about to watch.
     */
    /**
     * 并发预算不能只看分辨率：有些上游通道是**单通道串行**的（同一目录下并发
     * 请求会排队，实测 5 并发每条都 2.93 s，而另一条通道 3 并发各 375 ms）。
     *
     * 这里不按 URL 字面认通道，而是问 [SerialChannels]：它用「同前缀单独在飞
     * 的耗时 vs 并发在飞的耗时」自己量，量出来是排队就记成串行（详见
     * [SerialShape]）。没量过的通道按并行处理——真串行的通道本来就要排队，
     * 多发的这一条不会让它更慢，而误把并行通道当串行会白丢竞速能力。
     */
    internal fun isSerial(url: String): Boolean = SerialChannels.isSerial(url)

    internal fun concurrencyFor(width: Int, height: Int): Int {
        if (width <= 0 || height <= 0) return 2
        val pixels = width.toLong() * height
        return when {
            pixels >= 3840L * 2160L -> 1
            pixels >= 1920L * 1080L -> 2
            else -> 3
        }
    }

    /**
     * Runs the race and returns as soon as one route has usable media. Losing
     * probes are cancelled; a blocking socket may live up to [PROBE_TIMEOUT_MS].
     */
    internal suspend fun race(
        app: App,
        routes: List<ChannelRoute>,
        candidates: List<Int>,
        concurrency: Int,
        windowMs: Long = WINDOW_MS,
    ): Outcome = withContext(Dispatchers.IO) {
        // 串行通道排到最后、且单独成批：竞速窗口只有 1.3 s，把它和 relay 一起
        // 并发只会让所有 probe 一起排队，最后一条都没结论。
        val picking = candidates.distinct().filter { it in routes.indices }
            .sortedBy { if (isSerial(routes[it].url)) 1 else 0 }
        if (picking.size < 2 || concurrency < 2) return@withContext Outcome(null, 0, false)
        val win = windowMs
        val timings = java.util.Collections.synchronizedList(mutableListOf<Pair<Int, Long>>())
        val probed = ConcurrentHashMap<Int, Probe>()
        var throttled = false
        var racedCount = 0
        val raceId = raceSeq.incrementAndGet()

        // 一拨并发探 concurrency 条。返回第一条可用的线路，全栽了返回 null。
        suspend fun batch(batchIndexes: List<Int>): Int? = coroutineScope {
            val jobs = batchIndexes.map { index ->
                index to async(start = CoroutineStart.DEFAULT) {
                    val probe = probe(app, routes[index], raceId)
                    probed[index] = probe
                    if (probe.status == 429 || probe.status == 503) {
                        throttled = true
                        // 竞速本身就是在并发打网关，撞上限额后必须立刻给全局闸门
                        // 一个冷却窗口，否则预热和下一次竞速会继续加码。
                        GatewayCooldown.mute()
                    }
                    if (probe.usable) timings += index to probe.latencyMs
                    runCatching { android.util.Log.w(LogTags.RACE, "probe idx=$index status=${probe.status} usable=${probe.usable} ms=${probe.latencyMs} url=${routes[index].url}") }
                    probe
                }
            }
            racedCount += jobs.size
            // 早先这里用 select 等「任何一条先回来」：只要有一条探失败，select
            // 立刻带着 null 返回，窗口直接作废，另一条还在路上的好线路就这样被
            // 扔掉。实测 CCTV17 两条线并发竞速，第 482 ms 那条失败，第 730 ms
            // 那条已经确认可播，竞速却已经在 1.3 s 窗口到点时报 none，接着换线、
            // 跳台——观众看到的是「能播的台被判死」。现在只有「拿到第一条可播
            // 线路」或者「窗口到点」才结束，失败只记结果、不结束竞速。
            val hit = CompletableDeferred<Int>()
            jobs.forEach { (index, job) ->
                job.invokeOnCompletion { cause ->
                    if (cause == null && probed[index]?.usable == true) hit.complete(index)
                }
            }
            val settled = withTimeoutOrNull(win) { hit.await() }
            jobs.forEach { (_, job) -> runCatching { job.cancel() } }
            // 窗口到点或已出赢家：把本批落选/超时探测的阻塞连接直接断开，不留在上游。
            cancelActiveProbes(raceId)
            if (settled == null) runCatching {
                android.util.Log.w(LogTags.RACE, "window expired ${win}ms pending=${jobs.count { !it.second.isCompleted }}")
            }
            // 同前缀这一批的结果交给通道形状：单个能过、并发里超时（或明显变慢），
            // 就是那条通道在排队。不同前缀的探活不参与比较。
            batchIndexes.groupBy { prefixOf(routes[it].url) }.forEach { (prefix, idxs) ->
                if (prefix != null && idxs.size >= 2) {
                    val results = idxs.mapNotNull { i ->
                        probed[i]?.let { BatchProbe(routes[i].url, it.latencyMs, it.status, it.usable) }
                    }
                    SerialChannels.observeBatch(prefix, results)
                }
            }
            settled
        }

        // 一批最多 concurrency 条；串行通道单独成批，不和 relay 混在同一拨并发里。
        fun nextChunk(from: List<Int>): List<Int> {
            if (from.isEmpty()) return emptyList()
            if (isSerial(routes[from[0]].url)) return from.take(1)
            val parallel = from.takeWhile { !isSerial(routes[it].url) }
            return (if (parallel.isEmpty()) from.take(1) else parallel.take(concurrency))
        }
        var rest = picking
        var winner: Int? = null
        // 第一拨全栽了也别急着宣布这个台没救：剩下的线路一条都还没被问过。
        // 之前只探前 concurrency 条就把整个台判死，4 条线路的台常常是第 3、4 条
        // 才通——观众看到的「这个台的所有线路都暂时不可用」有一半是这么来的。
        while (winner == null && rest.isNotEmpty() && !throttled) {
            val chunk = nextChunk(rest)
            winner = batch(chunk)
            rest = rest.drop(chunk.size)
        }
        // 窗口到点之后才回来的「可播」结论不能白丢：探针已经读到合法清单，
        // 说明这条路是通的，只是比窗口慢了一点点。把它当成胜出线路，比让它
        // 白白换线、跳台要便宜得多。
        if (winner == null) {
            winner = probed.entries.filter { it.value.usable }.minByOrNull { it.value.latencyMs }?.key
            if (winner != null) runCatching {
                android.util.Log.w(LogTags.RACE, "late usable idx=$winner after window; using it anyway")
            }
        }
        Outcome(winner, racedCount, throttled, timings.toList(), probed.toMap())
    }

    private fun isManifest(head: String) = head.trimStart('\uFEFF', ' ', '\r', '\n', '\t').startsWith("#extm3u")

    /**
     * First variant URI of a master playlist, resolved against the playlist URL.
     * Returns null for a plain media playlist (no `#EXT-X-STREAM-INF`), where the
     * bytes we already have are the ones the player will use.
     */
    internal fun firstVariant(raw: String, baseUrl: String): String? {
        val lines = raw.lineSequence().map { it.trim() }.toList()
        val at = lines.indexOfFirst { it.startsWith("#EXT-X-STREAM-INF", true) }
        if (at < 0) return null
        val uri = lines.drop(at + 1).firstOrNull { it.isNotEmpty() && !it.startsWith("#") } ?: return null
        return runCatching { URL(URL(baseUrl), uri).toString() }.getOrNull()
    }

    /**
     * The variant playlist must itself be a playlist. A body of any other shape
     * ("地址格式错误" served as text/plain, an HTML page, a JSON error) means the
     * route is broken even though its master looked perfect.
     *
     * Unreadable variants return true on purpose: a timeout is not evidence of a
     * broken route, and killing a slow-but-good route costs the viewer a channel.
     */
    private fun variantIsManifest(url: String, headers: Map<String, String>, raceId: Long): Boolean {
        var connection: HttpURLConnection? = null
        return try {
            connection = URL(url).openConnection() as? HttpURLConnection ?: return true
            track(connection, raceId)
            connection.connectTimeout = VARIANT_TIMEOUT_MS
            connection.readTimeout = VARIANT_TIMEOUT_MS
            connection.instanceFollowRedirects = true
            connection.useCaches = false
            connection.requestMethod = "GET"
            connection.setRequestProperty("Accept", "*/*")
            connection.setRequestProperty("Range", "bytes=0-15")
            headers.forEach { (key, value) ->
                if (key.isNotBlank() && value.isNotBlank()) connection.setRequestProperty(key, value)
            }
            // 404/403 这类是线路自己的问题（二级清单真的不存在）；429/5xx 是网关
            // 额满，只说明这一刻问不到，不能拿来判线路坏。
            val code = connection.responseCode
            if (code == 429 || code in 500..599) {
                // 带头时把「这一族要歇多久」记下来：探活的用途就是给换台判据，
                // 少这一笔，relay 每切一个台都会被重新探一次。
                UpstreamGate.noteStatus(url, code, connection.getHeaderField("Retry-After"))
                return true
            }
            if (code !in 200..299) return false
            val bytes = ByteArray(16)
            val count = connection.inputStream.read(bytes)
            if (count <= 0) return false
            String(bytes, 0, count, StandardCharsets.UTF_8)
                .trimStart('\uFEFF', '\r', '\n', ' ')
                .startsWith("#EXTM3U", ignoreCase = true)
        } catch (_: Exception) {
            true
        } finally {
            close(connection)
        }
    }

    /** A direct container URL is playable without a playlist. */
    private fun isDirectMedia(url: String): Boolean {
        val path = url.substringBefore('?').lowercase()
        return path.endsWith(".ts") || path.endsWith(".mp4") || path.endsWith(".flv")
    }

    /**
     * 数字路径线路（/673168256）不是 200 就是两三级 302：1905 → gslbmgsplive →
     * mgsp-cty-bk:8088 → 200 清单。HttpURLConnection 自带的重定向跟随在带自定
     * 义头（Range/Referer）的请求上并不总跟得下去，实测直接停在第一次 302，
     * 于是这一整类线路被判「不可用」——能播的台就这么被我们自己判死了。
     * 所以这里手动跟跳，最多 6 跳，最终地址回传给探针继续做清单校验。
     */
    private fun openFollowing(url: String, headers: Map<String, String>, timeout: Int, raceId: Long): Pair<HttpURLConnection, String>? {
        var target = url
        repeat(6) {
            val connection = runCatching { URL(target).openConnection() as? HttpURLConnection }.getOrNull() ?: return null
            track(connection, raceId)
            connection.instanceFollowRedirects = false
            connection.useCaches = false
            connection.requestMethod = "GET"
            connection.connectTimeout = timeout
            connection.readTimeout = timeout
            connection.setRequestProperty("Accept", "*/*")
            connection.setRequestProperty("Range", "bytes=0-$PROBE_BYTES")
            headers.forEach { (key, value) ->
                if (key.isNotBlank() && value.isNotBlank()) connection.setRequestProperty(key, value)
            }
            val code = runCatching { connection.responseCode }.getOrElse { close(connection); return null }
            if (code in 300..399) {
                val location = connection.getHeaderField("Location")
                close(connection)
                if (location.isNullOrBlank()) return null
                target = runCatching { URL(URL(target), location).toString() }.getOrNull() ?: return null
            } else {
                return connection to target
            }
        }
        return null
    }

    /** 网关的「/数字」线路：无扩展名、只有一串 id，要靠 2–3 跳才落到清单。 */
    private fun isNumericPath(url: String): Boolean {
        val last = url.substringBefore('?').substringBefore('#').substringAfterLast('/')
        return last.isNotEmpty() && last.length in 5..12 && last.all { it.isDigit() }
    }

    /**
     * 探一次；**几乎是瞬间就失败**的再干净地重试一次。
     *
     * HttpURLConnection 的 keep-alive 池会给后来者一条已经被 disconnect 过的
     * 连接，`getResponseCode()` 于是立刻抛 SocketException——现场表现就是
     * `status=null ms=0`，一条能播的线路在 0 ms 里被判死。耗满超时的 null 则
     * 是真的慢，重试只会把竞速窗口吃光，所以只对「快失败」重试。
     */
    private fun probe(app: App, route: ChannelRoute, raceId: Long): Probe {
        val first = probeOnce(app, route, raceId)
        if (first.status != null || first.latencyMs > 600L) return first
        return probeOnce(app, route, raceId)
    }

    private fun probeOnce(app: App, route: ChannelRoute, raceId: Long): Probe {
        if (!supportsHttpPlayback(route.url)) return Probe(null, 0, false)
        val source = app.channels.sources.firstOrNull { it.id == route.sourceId }
        val headers = playbackHeaders(
            source = source,
            defaultUserAgent = app.prefs.defaultUserAgent,
            defaultReferer = app.prefs.defaultReferer,
            routeHeaders = route.headers,
        )
        var connection: HttpURLConnection? = null
        var started = SystemClock.elapsedRealtime()
        return try {
            started = SystemClock.elapsedRealtime()
            val hopTimeout = if (isNumericPath(route.url)) NUMERIC_HOP_TIMEOUT_MS else PROBE_TIMEOUT_MS
            val opened = openFollowing(route.url, headers, hopTimeout, raceId)
                ?: return Probe(null, SystemClock.elapsedRealtime() - started, false)
            connection = opened.first
            val finalUrl = opened.second
            // 探活本来就在跟跳，顺手把终点交给分族：数字 id 这类线路真正走哪一家，
            // 只有跟到终点才知道，路径上看不出来。
            LineFamily.noteResolved(route.url, finalUrl)
            val status = connection.responseCode
            val latency = SystemClock.elapsedRealtime() - started
            // 非 2xx：只有地址失效/被拒（401/403/404/410）是硬错误，才判死。
            // 429/5xx 是网关额满，超时是链路慢，一个字都不记。
            if (status !in 200..299) {
                val hard = status == 401 || status == 403 || status == 404 || status == 410
                if (hard) com.nexttv.core.data.RouteHealth.markProbeFailure(route, definitive = true)
                return Probe(status, latency, false, hard)
            }
            val bytes = ByteArray(PROBE_BYTES)
            val count = connection.inputStream.read(bytes)
            if (count <= 0) return Probe(status, latency, false)
            val raw = String(bytes, 0, minOf(count, PROBE_BYTES), StandardCharsets.UTF_8)
            // 清单头已经读完：先断开第一条连接，再做变体校验，避免一条探测同时占两条上游连接。
            close(connection)
            connection = null
            val head = raw.lowercase()
            val html = "<html" in head || "<!doctype" in head || "<body" in head
            // 首包快不等于能播。网关里有一类「数字路径」线路（/651632648）会先吐
            // 很快的字节，但它给的既不是播放列表也不是可识别的分片，切过去就是
            // 一次「上游 4 秒无数据」。只有拿到真正的 m3u8 或明确的分片直链才算数。
            var usable = !html && (isManifest(head) || isDirectMedia(finalUrl))
            // 探针读到的也是真清单：顺手学这台主机还有哪些出口，零额外请求。
            if (!html && isManifest(head)) runCatching { SiblingMounts.learnPlaylist(finalUrl, raw) }
            if (usable && isManifest(head)) {
                // 多码率主清单合法 ≠ 能播：变体清单才是真正要播的东西。网关里有
                // 线路的主清单是漂亮的多码率列表，变体却回「地址格式错误」纯文本，
                // 只看第一层就会把它当好线路，切过去就是几十秒黑屏。
                val variant = firstVariant(raw, finalUrl)
                if (variant != null && !variantIsManifest(variant, headers, raceId)) usable = false
            }
            // 网关自己取不到官方源时会回一句「…链接请求失败…30 秒内暂停向官方
            // 请求」。那是它自己的负缓存（忙），不是格式坏，不记死。
            val gatewayBusy = "链接请求失败" in raw || "暂停向官方请求" in raw || "暂不可用" in raw
            val definitive = !usable && !gatewayBusy
            if (usable) {
                com.nexttv.core.data.RouteHealth.markProbeSuccess(route)
                com.nexttv.net.StreamFormatGuard.clear(route.url)
                // 探针验到能播也是一次「出画证据」：如果这一族正被冷却，说明冷
                // 却扣错了对象，交给分族去把这个前缀拆出来。
                LineFamily.notePlayed(route.url)
            } else if (definitive) {
                // 只有真·格式无效（JSON/HTML 错误页、二级清单不是播放列表）才判死；
                // RouteHealth 只记 10 分钟且不落盘，StreamFormatGuard 同样 10 分钟。
                com.nexttv.core.data.RouteHealth.markProbeFailure(route, definitive = true)
                com.nexttv.net.StreamFormatGuard.mark(route.url)
            }
            // 不管判死还是判「网关忙」，只要正文是网关自报的拒绝，就记一笔线族冷却：
            // 竞速探活是每个台都会走的路径，这里不记，relay 每切一个台都要重新撞一次。
            if (!usable) UpstreamGate.note(route.url, raw)
            Probe(status, latency, usable, definitive)
        } catch (e: Exception) {
            // 原来这里写死 (null, 0, false)：异常被吞掉，日志里只剩「status=null
            // ms=0」，看不出是超时、是 DNS、还是脏连接。现在把异常类型和真实
            // 耗时带进日志，下一轮才有证据可查。
            runCatching {
                android.util.Log.w(
                    LogTags.RACE,
                    "probe threw ${e.javaClass.simpleName}: ${e.message} after " +
                        "${SystemClock.elapsedRealtime() - started}ms url=${route.url}",
                )
            }
            Probe(null, SystemClock.elapsedRealtime() - started, false, false)
        } finally {
            close(connection)
        }
    }
}

/**
 * Which route answered fastest the last time this channel was raced.
 *
 * A tune is far too late to run a race — the viewer is already waiting — so the
 * result is kept and read directly by the route picker on the next zap. The TTL
 * is short because relay sessions move around, and every channel that pushed
 * back with 429/503 is muted for ten minutes so the race itself cannot burn the
 * upstream quota.
 */
internal object RouteRaceCache {
    private const val CACHE_TTL_MS = 180_000L
    private const val MUTE_MS = 600_000L
    private const val CACHE_CAP = 256
    private val picks = ConcurrentHashMap<String, LongArray>()
    private val muted = ConcurrentHashMap<String, Long>()

    internal fun best(channelId: String, now: Long = SystemClock.elapsedRealtime()): Int? {
        val entry = picks[channelId] ?: return null
        if (entry[1] <= now) {
            picks.remove(channelId)
            return null
        }
        return entry[0].toInt()
    }

    internal fun put(channelId: String, index: Int, now: Long = SystemClock.elapsedRealtime()) {
        if (picks.size > CACHE_CAP) picks.entries.removeIf { it.value[1] <= now }
        picks[channelId] = longArrayOf(index.toLong(), now + CACHE_TTL_MS)
    }

    internal fun mute(channelId: String, now: Long = SystemClock.elapsedRealtime()) {
        muted[channelId] = now + MUTE_MS
    }

    internal fun isMuted(channelId: String, now: Long = SystemClock.elapsedRealtime()): Boolean =
        (muted[channelId] ?: 0L) > now

    internal fun clear() {
        picks.clear()
        muted.clear()
    }
}