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
 * 网关里同一路央视频道有两条通道：`/relay/ysp-x.m3u8`（代理官方 CDN，官方 403
 * 时就回一句中文错误正文）和 `/ysp-cast/cast/ysp-x.m3u8`（网关转封装，官方 403
 * 时它照样出图）。官方清单只暴露了前者，所以「两条线都死了」经常是假象：实测
 * CCTV1/CCTV3/CCTV17 的 relay 全是 403 正文，cast 全是 200 正常清单。
 *
 * 这里只做一件事：把 relay 地址映射成同名 cast 地址，并且每个频道 30 秒内只
 * 允许兜底一次。冷启 1.6–1.9 s，所以它不参与竞速、也不进预热，只在 relay 判死
 * 之后试一次。
 */
object CastFallback {
    private const val COOLDOWN_MS = 30_000L
    private val recent = java.util.concurrent.ConcurrentHashMap<String, Long>()
    private val relay = Regex("""^(https?://[^/]+)/relay/([^/]+)\.m3u8.*$""")

    internal fun castUrl(relayUrl: String): String? {
        val m = relay.find(relayUrl) ?: return null
        return "${m.groupValues[1]}/ysp-cast/cast/${m.groupValues[2]}.m3u8"
    }

    /** 同一频道 30 秒内只兜底一次，避免在两条死路之间来回弹。 */
    fun take(channelId: String, relayUrl: String): String? {
        val now = System.currentTimeMillis()
        val until = recent[channelId] ?: 0L
        if (until > now) return null
        val cast = castUrl(relayUrl) ?: return null
        recent[channelId] = now + COOLDOWN_MS
        return cast
    }
}

data class ResolvedStream(val url: String, val mime: String?)
internal class StreamHttpStatusException(val status: Int) : IllegalArgumentException("HTTP $status")
fun streamMime(url: String, contentType: String = "", prefix: String = ""): String? {
    val path = url.substringBefore('?').lowercase()
    return if(path.endsWith(".m3u8") || contentType.substringBefore(';').trim().lowercase() in setOf("application/vnd.apple.mpegurl", "application/x-mpegurl", "audio/mpegurl", "audio/x-mpegurl") || prefix.trimStart('\uFEFF',' ','\n','\r').startsWith("#EXTM3U")) HLS_MIME else null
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
                    return@withContext ResolvedStream(current, streamMime(current, contentType, prefix))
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
                throw StreamHttpStatusException(status)
            } finally {
                connection.disconnect()
            }
        }
        throw StreamHttpStatusException(310)
    }
}
