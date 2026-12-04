package com.nexttv

import kotlinx.coroutines.*
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL

/** Transport capability of the current HTTP media source; parsing a URI is not playback support. */
fun supportsHttpPlayback(url:String):Boolean=url.startsWith("http://",true)||url.startsWith("https://",true)

const val HLS_MIME = "application/x-mpegURL"
private val MEDIA_EXTENSIONS = listOf(".mp4", ".ts", ".mkv", ".mp3", ".aac", ".flv", ".m4v", ".mov")
/** True when the URL itself claims a media format, so no discovery request is needed. */
internal fun hasMediaExtension(url: String): Boolean {
    val path = url.substringBefore('?').substringBefore('#').lowercase()
    return path.endsWith(".m3u8") || MEDIA_EXTENSIONS.any { path.endsWith(it) }
}
data class ResolvedStream(val url: String, val mime: String?, val notice: String? = null)

/**
 * A local gateway happily serves 200 + a body that is not media: the upstream
 * playurl API answers with an HLS master playlist for some channels, and with a
 * plain-text error ("咪咕视频：暂不支持…") when it refuses a session. Feeding either
 * of those to a progressive TS source produced
 * "None of the available extractors could read the stream", which the UI then
 * reported as 「当前设备不支持该媒体或清单格式」 — a device blame for a source bug.
 */
internal fun looksLikeTextBody(prefix: String): Boolean {
    val text = prefix.trimStart('\uFEFF', ' ', '\n', '\r', '\t')
    if (text.isEmpty()) return false
    val control = text.count { it.code < 0x20 && it != '\n' && it != '\r' && it != '\t' }
    if (control > 0) return false
    if (!text.any { it.isLetterOrDigit() }) return false
    return !text.startsWith("#") && "ftyp" !in text.take(64)
}

private fun noticeOf(prefix: String): String? =
    prefix.lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() }?.take(90)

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
 * A resolution that succeeded is reused for a few seconds.
 *
 * Every tune costs one discovery request, and a refused burst is retried in
 * place: re-probing within seconds both doubles the load that triggered the
 * refusal and returns a token the gateway has just rejected. Caching the
 * resolved address lets a retry (or an A->B->A zap) skip the probe entirely.
 * Only media answers are cached, so a failure is always retried live.
 */
/** Unit tests run on the JVM where android.util.Log is not mocked; tracing must never throw there. */
private fun trace(message: String) {
    runCatching { android.util.Log.i("NextTVNet", message) }
}
private val activeProbes = java.util.concurrent.ConcurrentHashMap.newKeySet<HttpURLConnection>()

/**
 * Close every discovery request that is still on the wire.
 *
 * A cancelled coroutine does not unblock a pending connect/read; cancelling the
 * job alone left the socket (and the gateway session) alive for up to eight
 * seconds. When a new press supersedes the tune, these are aborted explicitly so
 * a run of presses never overlaps sessions on the gateway.
 */
internal fun abortPendingStreamProbes() {
    if (activeProbes.isNotEmpty()) trace("probe-abort n=${activeProbes.size}")
    activeProbes.forEach { runCatching { it.disconnect() } }
    activeProbes.clear()
}
private const val RESOLUTION_TTL_MILLIS = 15_000L
private data class CachedResolution(val url: String, val mime: String?, val at: Long)
private val resolutionCache = java.util.concurrent.ConcurrentHashMap<String, CachedResolution>()
private fun resolutionKey(url: String, headers: Map<String, String>): String =
    url + '|' + headers.entries.sortedBy { it.key.lowercase() }.joinToString(";") { "${it.key.lowercase()}=${it.value}" }
private fun cachedResolution(url: String, headers: Map<String, String>): CachedResolution? {
    val entry = resolutionCache[resolutionKey(url, headers)] ?: return null
    if (android.os.SystemClock.elapsedRealtime() - entry.at > RESOLUTION_TTL_MILLIS) {
        resolutionCache.remove(resolutionKey(url, headers))
        return null
    }
    return entry
}
private fun cacheResolution(url: String, headers: Map<String, String>, resolvedUrl: String, mime: String?) {
    if (mime == null) return
    resolutionCache[resolutionKey(url, headers)] = CachedResolution(resolvedUrl, mime, android.os.SystemClock.elapsedRealtime())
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
suspend fun resolveStream(
    url: String,
    headers: Map<String, String> = emptyMap(),
    httpsOnly: Boolean = false,
    probe: Boolean = false,
    /**
     * 真正要发请求时，用这个 key 去全局网关额度领一条。落台传频道 id：窗口内
     * 同一个频道重复解析不占新额度，用户连按也不会把自己顶进限流。
     */
    quotaKey: String? = null,
): ResolvedStream {
    validateStreamUrl(url, httpsOnly)
    val path = URL(url).path.lowercase()
    // A same-origin URL needs no discovery request; the media source can open it directly.
    //
    // 但「不需要探测」不等于「不发请求」：直接把它交给播放器打开，仍然是一次真正
    // 打到网关的请求（4K 台的线路 URL 本身就是 .m3u8，走的正是这条）。早前这里
    // 在领额度之前就返回了，于是所有 .m3u8 落台完全不受窗口约束——真机冷启动
    // 计量到的 10 秒 8 个不同频道，主要就是这一批。
    if (!probe && path.endsWith(".m3u8")) {
        quotaKey?.let { com.nexttv.core.tv.GatewayQuota.acquireForeground(it) }
        return ResolvedStream(url, HLS_MIME)
    }
    if (!probe && MEDIA_EXTENSIONS.any { path.endsWith(it) }) {
        quotaKey?.let { com.nexttv.core.tv.GatewayQuota.acquireForeground(it) }
        return ResolvedStream(url, null)
    }
    cachedResolution(url, headers)?.let {
        trace("probe-cached $url")
        return ResolvedStream(it.url, it.mime)
    }
    // 只有马上要发请求时才领额度：命中解析缓存的落台一个请求都不发，不该占位。
    quotaKey?.let { com.nexttv.core.tv.GatewayQuota.acquireForeground(it) }

    return withContext(Dispatchers.IO) {
        var current = url
        var requestHeaders = headers.toMap()
        for (hop in 0..5) {
            ensureActive()
            validateStreamUrl(current, httpsOnly)
            trace("probe-start hop=$hop $current")
            val connection = URL(current).openConnection() as HttpURLConnection
            activeProbes += connection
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
                    val notice = when {
                        prefix.isEmpty() -> "播放源没有返回任何数据"
                        mime == null && looksLikeTextBody(prefix) -> noticeOf(prefix)
                        else -> null
                    }
                    if (notice == null) cacheResolution(url, headers, current, mime)
                    return@withContext ResolvedStream(current, mime, notice)
                }
                if (status in setOf(301, 302, 303, 307, 308)) {
                    val location = connection.getHeaderField("Location")
                    if (location.isNullOrBlank()) throw StreamHttpStatusException(status)
                    val next = URI(current).resolve(location.trim()).toURL()
                    ensureActive()
                    validateStreamUrl(next.toString(), httpsOnly)
                    if (originOf(URL(current)) != originOf(next)) requestHeaders = emptyMap()
                    current = next.toString()
                    continue
                }
                throw StreamHttpStatusException(status)
            } finally {
                activeProbes -= connection
                connection.disconnect()
            }
        }
        throw StreamHttpStatusException(310)
    }
}
