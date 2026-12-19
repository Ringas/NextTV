package com.nexttv

import kotlinx.coroutines.*
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL

/** Transport capability of the current HTTP media source; parsing a URI is not playback support. */
fun supportsHttpPlayback(url:String):Boolean=url.startsWith("http://",true)||url.startsWith("https://",true)

const val HLS_MIME = "application/x-mpegURL"

/**
 * 记住"解析回来却不是播放列表"的线路。下一次起播时这些线路会强制走一遍探测，
 * 从而把 302 跳 CDN 的数字路径线路真正解析到最终 m3u8，而不是把文本错误
 * 直接丢给播放器报"清单格式有误"。
 */
object StreamFormatGuard {
    /** 硬错误判死只记 10 分钟，且只在内存里（不跨重启）。 */
    private const val TTL_MS = 600_000L
    private val suspects = java.util.concurrent.ConcurrentHashMap<String, Long>()
    fun mark(url: String, ttlMs: Long = TTL_MS) = runCatching { suspects[url] = System.currentTimeMillis() + ttlMs }
    fun isSuspect(url: String): Boolean = (suspects[url] ?: 0L) > System.currentTimeMillis()
    /** 探针重新验到一条好清单时立刻撤销怀疑：误标的线路不该陪跑 10 分钟。 */
    fun clear(url: String) {
        runCatching { suspects.remove(url) }
    }
}
/**
 * 兜底：一路内容在本机网关上不止一个出口时，主出口判死后换到同一个文件的其它出口。
 *
 * 「出口在哪」不写死在这个对象里，交给 [SiblingMounts] 按地址形状去找；这里只负责
 * 记账——哪条兄弟地址真的出过画（[remember]）、哪条也失败了（[markFailed]）。
 *
 * 顺序仍然是「换线换无可换」才用一次：兄弟地址会多一次请求，宁可先试源里写明的线路。
 * 冷却只在**兄弟地址也失败**之后才生效，否则会出现「兄弟出过画、用户再按同一个台却
 * 拿不到兜底、退回主出口再死一次、最后被判两条线都坏自动跳台」。
 */
object SiblingFallback {
    private const val FAIL_COOLDOWN_MS = 30_000L
    /** channelId → 冷却截止时间。只有兄弟地址也失败才写。 */
    private val cooldown = java.util.concurrent.ConcurrentHashMap<String, Long>()
    /** channelId → 已经验证过能出画的兄弟地址。 */
    private val working = java.util.concurrent.ConcurrentHashMap<String, String>()

    /** 这条地址是不是兜底拼出来的兄弟地址。 */
    fun isSibling(url: String): Boolean = com.nexttv.core.tv.SiblingMounts.isSibling(url)

    /** 兄弟地址出过画：记住它，下次进这个台不必再撞一次主出口。 */
    fun remember(channelId: String, url: String) {
        if (!isSibling(url)) return
        working[channelId] = url
        cooldown.remove(channelId)
    }

    /** 兄弟地址也失败了，这才是进入冷却的理由：两条路都走不通就别再弹。 */
    fun markFailed(channelId: String) {
        working.remove(channelId)
        cooldown[channelId] = System.currentTimeMillis() + FAIL_COOLDOWN_MS
    }

    /** 这个台可以试哪些兄弟地址：验证过的优先，其次是形状推出来的。 */
    fun alternates(channelId: String, deadUrl: String): List<String> {
        if ((cooldown[channelId] ?: 0L) > System.currentTimeMillis()) return emptyList()
        val remembered = working[channelId]
        val derived = com.nexttv.core.tv.SiblingMounts.siblings(deadUrl)
        if (remembered == null) return derived
        return listOf(remembered) + derived.filter { it != remembered }
    }

    /** 只取第一条，给只需要一个候选的调用方。 */
    fun take(channelId: String, deadUrl: String): String? = alternates(channelId, deadUrl).firstOrNull()

    fun reset() {
        cooldown.clear()
        working.clear()
    }
}

data class ResolvedStream(val url: String, val mime: String?)
internal class StreamHttpStatusException(val status: Int) : IllegalArgumentException("HTTP $status")
/**
 * 判定一段响应是不是可播的清单。
 *
 * 判定顺序很重要：**读到正文就以正文为准**。网关会把上游 403 包装成
 * `200 + Content-Type: application/json + 一段中文错误正文` 发回来
 * （CCTV16 的 `/relay/ysp-cctv16.m3u8` 实测就是这样），如果先看 URL 后缀，
 * 这种「假成功」会被判成可播，探针白跑一趟，播放器再撞一次才报
 * `Input does not start with the #EXTM3U header`，然后整条重试链从头再来。
 *
 * 含 NUL 字节的是二进制分片而不是清单，交回后缀去判断。
 */
fun streamMime(url: String, contentType: String = "", prefix: String = ""): String? {
    val path = url.substringBefore('?').lowercase()
    val body = prefix.trimStart('\uFEFF', ' ', '\n', '\r', '\t')
    if (body.isNotEmpty()) {
        if (body.startsWith("#EXTM3U")) return HLS_MIME
        // 读到了正文、却不是清单头：要么是错误页（JSON/HTML/中文告警），要么是
        // 二进制分片。前者必须否掉；后者靠 NUL 区分开，继续交给后缀判断。
        if (!body.contains('\u0000')) return null
    }
    return if (path.endsWith(".m3u8") ||
        contentType.substringBefore(';').trim().lowercase() in setOf(
            "application/vnd.apple.mpegurl", "application/x-mpegurl", "audio/mpegurl", "audio/x-mpegurl"
        )
    ) HLS_MIME else null
}

private fun validateStreamUrl(url: String, httpsOnly: Boolean) {
    require(supportsHttpPlayback(url)) { "不支持的播放协议" }
    if (httpsOnly && !url.startsWith("https://", true)) throw IllegalArgumentException("仅允许 HTTPS")
}

/**
 * 跨域跳转时只丢掉真正的凭证（Authorization/Cookie/自定义 API key），
 * User-Agent/Referer 这类「礼貌头」必须留着。
 *
 * 之前整包清空，网关的数字路径线路（1905 → migu CDN）跳到第二跳就成了
 * 「裸请求」，上游回非 2xx，解析当场抛错，观众看到「无法打开播放源」。
 * 而同一时刻探针（每一跳都带全头）却判定这条线路可播——两套策略打架，
 * 就是「能播的台被自家判死」的来源之一。
 */
private fun portableHeaders(headers: Map<String, String>): Map<String, String> {
    val keep = setOf("user-agent", "referer", "origin", "accept", "accept-language")
    return headers.filterKeys { it.lowercase() in keep }
}
private fun originOf(url: URL): String {
    val port = if (url.port > 0) url.port else if (url.protocol.equals("https", true)) 443 else 80
    return "${url.protocol.lowercase()}://${url.host.lowercase()}:$port"
}

internal fun sameHttpOrigin(first: String, second: String): Boolean = runCatching {
    originOf(URL(first)) == originOf(URL(second))
}.getOrDefault(false)

/**
 * Resolves a stream without letting HttpURLConnection copy custom credentials
 * across a cross-host redirect. Redirects are followed manually, at most five
 * hops; Authorization/Referer/API-key style headers are only re-sent when the
 * origin (scheme + host + port) is unchanged.
 *
 * Cancelled navigation disconnects the obsolete probe on IO, never on the UI thread.
 */
suspend fun resolveStream(url: String, headers: Map<String, String> = emptyMap(), httpsOnly: Boolean = false, probe: Boolean = false): ResolvedStream {
    validateStreamUrl(url, httpsOnly)
    val path = URL(url).path.lowercase()
    // A same-origin URL needs no discovery request; the media source can open it directly.
    if (!probe && path.endsWith(".m3u8")) return ResolvedStream(url, HLS_MIME)
    if (!probe && listOf(".mp4", ".ts", ".mkv", ".mp3", ".aac").any { path.endsWith(it) }) return ResolvedStream(url, null)

    return withContext(Dispatchers.IO) {
        val startedAt = android.os.SystemClock.elapsedRealtime()
        var current = url
        var requestHeaders = headers.toMap()
        for (hop in 0..5) {
            ensureActive()
            validateStreamUrl(current, httpsOnly)
            val connection = URL(current).openConnection() as HttpURLConnection
            try {
                requestHeaders.forEach { (key, value) -> connection.setRequestProperty(key, value) }
                connection.setRequestProperty("Connection", "close")
                connection.connectTimeout = 8000
                connection.readTimeout = 8000
                // Follow redirects ourselves so a new host never inherits credentials.
                connection.instanceFollowRedirects = false
                val status = connection.responseCode
                if (status in 200..299) {
                    val contentType = connection.contentType.orEmpty()
                    // Confirm the payload on gateways that may return misleading MIME headers or redirect bodies.
                    val prefix = connection.inputStream.use { input ->
                        val buffer = ByteArray(512)
                        val count = input.read(buffer)
                        if (count > 0) String(buffer, 0, count, Charsets.UTF_8) else ""
                    }
                    val mime = streamMime(current, contentType, prefix)
                    // 真清单里指向本机别的目录，就是这台主机在自述「我还有这个出口」。
                    // 这一条让兜底不必依赖任何人工登记的目录名。
                    if (mime != null) runCatching { com.nexttv.core.tv.SiblingMounts.learnPlaylist(current, prefix) }
                    // 网关的限流、以及「上游拒绝了我们」，都是 200 + 中文正文。认出
                    // 来就踩刹车，否则每一次重试都在往同一个额度上撞。
                    if (mime == null) noteGatewayRejection(current, prefix)
                    // 跳转终点才是这条线路真正走的那一家：记下来，下次不必再按路径
                    // 猜（数字 id 全部落到同一 CDN 时，分族会自动并回去）。
                    com.nexttv.core.tv.LineFamily.noteResolved(url, current)
                    // 单线路解析（预热 / 起播前的清单校验）本来就是一条在飞，正是
                    // 「底速」样本。竞速侧拿它当参照，判断同一条地址被并发压着跑
                    // 时到底慢了多少——见 SerialShape。
                    com.nexttv.core.tv.SerialChannels.observeSolo(
                        url,
                        android.os.SystemClock.elapsedRealtime() - startedAt,
                    )
                    return@withContext ResolvedStream(current, mime)
                }
                if (status in setOf(301, 302, 303, 307, 308)) {
                    val location = connection.getHeaderField("Location")
                    if (location.isNullOrBlank()) throw StreamHttpStatusException(status)
                    val next = URI(current).resolve(location.trim()).toURL()
                    ensureActive()
                    validateStreamUrl(next.toString(), httpsOnly)
                    if (originOf(URL(current)) != originOf(next)) requestHeaders = portableHeaders(requestHeaders)
                    current = next.toString()
                    continue
                }
                // 429/5xx 带 Retry-After：上游自己说了要歇多久。抛之前先记一族冷却，
                // 否则这次拒绝只在全局闸门上留 3 秒，下一跳又会撞同一家。
                com.nexttv.core.tv.UpstreamGate.noteStatus(current, status, connection.getHeaderField("Retry-After"))
                throw StreamHttpStatusException(status)
            } finally {
                connection.disconnect()
            }
        }
        throw StreamHttpStatusException(310)
    }
}

/**
 * 网关把「自己忙」和「上游拒了我们」都包装成 200 + 中文正文，两者要分别处理：
 *
 *  - 「不同频道数」限流 → 是**我们**打太急，全局踩刹车（[GatewayCooldown]）；
 *  - 「官方 CDN 刚回 403，冷却中 N 秒」/「主备 CDN 均不可用」→ 是**那一家上游**
 *    拒了，只冷却这一条线族（[FamilyCooldown]），别家的线照常能用。
 *
 * 判据收在 [UpstreamGate] 里，竞速探活走同一个入口，免得两处各认各的。
 */
private fun noteGatewayRejection(url: String, body: String) {
    com.nexttv.core.tv.UpstreamGate.note(url, body)
}
