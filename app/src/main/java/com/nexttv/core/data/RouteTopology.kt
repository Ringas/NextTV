// SPDX-License-Identifier: GPL-3.0-only
package com.nexttv.core.data

import com.nexttv.core.log.LogTags

import java.util.concurrent.ConcurrentHashMap

/**
 * 线路的「同一条上游」归属，**只由订阅自身的 URL 形态推出来**，不认 relay / proxy /
 * 纯数字这类具体写法，也不认任何上游名字，换一份订阅源不用改代码。
 *
 * 判据只有一条：**某个路径段被两条以上线路共用，它就是上游分组；只被这一条线路
 * 用，它就是这条频道自己的标识。** 首段独占时会往后看一个目录段（`/<频道>/sd/
 * live.m3u8` 的 `sd`），频道名和文件名都不会被当成上游。
 *
 *  - `gw/relay/ysp-cctv1.m3u8`：`relay` 被 81 条共用 → 分组；再下一段每条都不同
 *    → 停在 `gw/relay`。
 *  - `gw/608807420`：这一段只有它自己用 → 先单独成族；如果它和另外 53 个 id 其实
 *    是同一家（实测都 302 到 `gslbmgsplive.miguvideo.com`），运行时会由 302 终点
 *    自动并回一族，见 [com.nexttv.core.tv.LineFamily]。
 *
 * 取舍是「宁可分细、不要分粗」：分粗了会把还能播的线路一起跳过，观众看到的是
 * 「这个台全死了」；分细了最坏是多撞一次上游，代价只是一次快速失败。
 */
object RouteTopology {
    const val OTHER = "other"

    /** 一个族最多带两段路径；再往下就是频道自己的节目名，不该进族名。 */
    private const val MAX_DEPTH = 2

    /** `host/seg1[/seg2]` → 该前缀下的线路数。每次 [reindex] 整表重建。 */
    private val shared = ConcurrentHashMap<String, Int>()

    /** `host//段` → 这个段在同一台机器上被几条线路当目录用（不看层数）。 */
    private val sharedSegments = ConcurrentHashMap<String, Int>()

    private const val SEGMENT_JOINER = "//"

    /** 最近一次 [reindex] 里去重后的线路条数，用来判断一个族是不是「大到没信息」。 */
    private val totalRoutes = java.util.concurrent.atomic.AtomicInteger(0)

    /**
     * 用当前订阅里的全部线路地址重建索引。
     *
     * 频道刷新、合并、启停之后都要重来一遍：线路集合变了，「这一段是不是被共用」
     * 的答案也会变。
     */
    fun reindex(urls: Collection<String>) {
        // 先按「同一台机器上的同一个地址」去重：同一份订阅里偶尔会把同一条线路写
        // 两遍（甚至连端口写法都不同，`zohi.tv` 与 `zohi.tv:80`）。重复次数一旦被
        // 当成「被几条线路共用」，一个频道的独占段就会被抬成上游段，粒度跟着变。
        val unique = LinkedHashSet<String>()
        val seen = HashSet<String>(urls.size)
        urls.forEach { raw -> if (seen.add(identity(raw))) unique += raw }
        val counts = HashMap<String, Int>(unique.size * MAX_DEPTH + 16)
        val directories = HashMap<String, Int>(unique.size * 2 + 16)
        unique.forEach { raw ->
            val parsed = split(raw) ?: return@forEach
            val host = parsed.first
            val segments = parsed.second
            var key = host
            for (i in 0 until minOf(segments.size, MAX_DEPTH)) {
                key += "/" + segments[i]
                counts[key] = (counts[key] ?: 0) + 1
            }
            // 同时按「段本身」记一遍（不看它在第几层），只记目录段：最后一段是文件名，
            // `index.m3u8` 这种名字人人都一样，拿它当上游会把整台机器并成一族。
            for (i in 0 until segments.size - 1) {
                val segmentKey = host + SEGMENT_JOINER + segments[i]
                directories[segmentKey] = (directories[segmentKey] ?: 0) + 1
            }
        }
        totalRoutes.set(unique.size)
        shared.clear()
        shared.putAll(counts)
        sharedSegments.clear()
        sharedSegments.putAll(directories)
        // 一行诊断：真正在设备上跑起来时，「这份源被切成几族」不该只靠单测推断。
        runCatching {
            android.util.Log.w(
                LogTags.FAMILY,
                "index routes=${urls.size} unique=${unique.size} prefixes=${shared.size}",
            )
        }
    }

    /** 这条线路属于哪个上游族。索引没建过时也能用，只是会更细。 */
    fun prefix(url: String): String {
        val parsed = split(url) ?: return OTHER
        val host = parsed.first
        val segments = parsed.second
        var key = host
        for (i in 0 until minOf(segments.size, MAX_DEPTH)) {
            val next = key + "/" + segments[i]
            if ((shared[next] ?: 0) >= 2) {
                key = next
                continue
            }
            // 这一段只有自己用。首段独占时先往后看：如果后面的目录段被多个频道共用
            // （`/<频道>/sd/live.m3u8` 里的 `sd`），那它才是上游，频道名不该成族。
            // 看不到共用段就按老规矩：首段独占单独成族，第二段独占退回上一级。
            if (i == 0) key = lookaheadDirectory(host, segments) ?: next
            break
        }
        return key
    }

    /** 索引里的前缀条数，只用于诊断日志。 */
    fun size(): Int = shared.size

    /**
     * 这个前缀下面压着多少条线路。
     *
     * 用来识别「结构层没分出信息」的源：整份订阅都挂在同一个共用段下时，这个前缀
     * 会等于线路总数，那时候按它记冷却就是让全源陪跑一家上游。
     */
    fun sizeOf(prefix: String): Int = shared[prefix] ?: 0

    /** 最近一次索引里的线路总数。 */
    fun total(): Int = totalRoutes.get()

    fun reset() {
        totalRoutes.set(0)
        shared.clear()
        sharedSegments.clear()
    }

    /**
     * 首段独占时往后找一个「被多个频道当目录用」的段，找到就用它当族名。
     *
     * 只看目录段（最后一段是文件名，`live.m3u8` / `index.m3u8` 这种人人一样，
     * 拿它当上游会把整台机器并成一族），且只在同一台机器（host[:port]）内部比较。
     */
    private fun lookaheadDirectory(host: String, segments: List<String>): String? {
        for (i in 1 until segments.size - 1) {
            val segment = segments[i]
            if ((sharedSegments[host + SEGMENT_JOINER + segment] ?: 0) >= 2) return "$host/$segment"
        }
        return null
    }

    /**
     * 拿去重的地址身份：**只看机器和路径**，问号后面的参数不算。
     *
     * 同一个频道常常在源里写两遍、只在 `?zhebd` 这类参数上不同（实测 `jwcdnqx` 就是
     * 这样）。参数不影响「这一段被几条线路共用」的判断，算进去反而会把一个频道抬成
     * 上游段，把同一台机器切成两族。
     */
    private fun identity(raw: String): String {
        val uri = parse(raw) ?: return clean(raw).lowercase()
        val host = uri.host?.lowercase().orEmpty()
        if (host.isBlank()) return clean(raw).lowercase()
        val port = uri.port
        val authority = if (port > 0 && port != 80 && port != 443) "$host:$port" else host
        return authority + uri.path.orEmpty().lowercase()
    }

    /**
     * 源里的脏行：末尾多一个引号、粘着 `|User-Agent=…` 这类播放器参数、`#` 后面跟
     * 一长串东西（实测有行把三个地址用 `#` 串在一起）。分族只关心机器和路径，这些
     * 都不该让一条线路掉进 `other`；片断本来也不发给服务器，剪掉不影响播放键。
     */
    private fun clean(raw: String): String {
        var text = raw.trim()
        text = text.substringBefore('|')
        text = text.substringBefore('#')
        text = text.trim().trimEnd('"', '\'', ',', ';', '】', '」')
        return text
    }

    private fun parse(raw: String) = runCatching { java.net.URI(clean(raw)) }.getOrNull()

    private fun split(url: String): Pair<String, List<String>>? {
        val uri = parse(url) ?: return null
        val name = uri.host?.lowercase()?.takeIf { it.isNotBlank() } ?: return null
        // 端口也是同一家的一部分：同一个网关在 :1905 和 :8787 上是两套上游，
        // 拿掉端口会把它们并成一家。
        val port = uri.port
        val host = if (port > 0 && port != 80 && port != 443) "$name:$port" else name
        val segments = uri.path.orEmpty()
            .split('/')
            .filter { it.isNotEmpty() }
            .map { it.lowercase() }
        return host to segments
    }
}