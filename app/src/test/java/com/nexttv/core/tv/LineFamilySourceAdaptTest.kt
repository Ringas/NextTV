// SPDX-License-Identifier: GPL-3.0-only
package com.nexttv.core.tv

import com.nexttv.core.data.RouteTopology
import com.nexttv.net.resolveStream
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.net.HttpURLConnection
import java.net.ServerSocket
import java.net.URL
import java.util.concurrent.CopyOnWriteArrayList

/**
 * 同一套规则先在**真实订阅源**上对一遍，再换几种写法完全不同的源验证它能自己适配。
 *
 * 和 [LineFamilyTest] 的区别：那个测的是纯函数边界，这个跑的是**真网络**——真实
 * 局域网订阅、以及一个真的会回 302 / 「冷却中 9 秒」/ `502 Bad Gateway` 的本地
 * HTTP 服务，走的是 `resolveStream` 的正式代码路径。
 */
class LineFamilySourceAdaptTest {
    private var server: ServerSocket? = null
    private var port = 0
    private val requests = CopyOnWriteArrayList<String>()

    @After
    fun tearDown() {
        runCatching { server?.close() }
        LineFamily.reset()
        FamilyCooldown.reset()
        RouteTopology.reset()
    }

    // ---------------- 一、真实订阅源 ----------------

    @Test
    fun realSourceSplitsBySharedPathSegment() {
        val text = fetch("http://192.168.9.115:1905/interface.m3u")
        assumeTrue("局域网订阅不可达，跳过真实源对照", text != null)
        val urls = text!!.lineSequence().map { it.trim() }.filter { it.startsWith("http") }.toList()
        assertTrue("线路数 ${urls.size}", urls.size > 100)

        RouteTopology.reindex(urls)
        val families = urls.map { RouteTopology.prefix(it) }.toSet()
        assertTrue("每条线路都成一族，规则没起作用", families.size < urls.size)

        val relay = urls.filter { it.contains("/relay/") }
        val proxy = urls.filter { it.contains("/proxy/") }
        val numeric = urls.filter {
            it.substringBefore('?').substringAfterLast('/').let { s -> s.isNotEmpty() && s.all(Char::isDigit) }
        }

        if (relay.size > 1) {
            val relayFamilies = relay.map { RouteTopology.prefix(it) }.toSet()
            assertEquals("relay 应并成一族", 1, relayFamilies.size)
            assertTrue("relay 族名：$relayFamilies", relayFamilies.first().endsWith("/relay"))
        }
        if (proxy.size > 1) {
            val proxyFamilies = proxy.map { RouteTopology.prefix(it) }.toSet()
            assertEquals("proxy 应并成一族", 1, proxyFamilies.size)
            assertNotEquals("relay 与 proxy 不该同族", relay.map { RouteTopology.prefix(it) }.toSet(), proxyFamilies)
        }
        if (numeric.size > 1) {
            val ids = numeric.map { it.substringBefore('?').substringAfterLast('/') }.toSet()
            val numericFamilies = numeric.map { RouteTopology.prefix(it) }.toSet()
            // 同一个 id 被两个频道共用时只会有一族：族数对齐的是「不同 id 数」。
            assertEquals("数字 id 结构上应一 id 一族", ids.size, numericFamilies.size)
            // 实测这些 id 都 302 到同一个 CDN：学到终点后应并回一族。
            numeric.forEach { LineFamily.noteResolved(it, "http://gslbmgsplive.miguvideo.com/x/index.m3u8") }
            val merged = numeric.map { LineFamily.of(it) }.toSet()
            assertEquals("同一终点应并回一族", 1, merged.size)
            assertTrue("应按终点主机分族：$merged", merged.first().startsWith("up:"))
        }

        println(
            "REAL routes=${urls.size} families=${families.size} " +
                "relay=${relay.size} proxy=${proxy.size} numeric=${numeric.size}",
        )
    }

    // ---------------- 二、写法完全不同的几种源 ----------------

    @Test
    fun adaptsToOtherSubscriptionConventions() {
        // 扁平：/v1/<频道>.m3u8，第一段被所有频道共用 → 整家一族。
        RouteTopology.reindex(
            listOf("http://a.example/v1/cctv1.m3u8", "http://a.example/v1/cctv2.m3u8", "http://a.example/v1/hunan.m3u8"),
        )
        val flat = setOf("cctv1", "cctv2", "hunan").map { RouteTopology.prefix("http://a.example/v1/$it.m3u8") }.toSet()
        assertEquals("扁平源应整家一族：$flat", 1, flat.size)
        assertEquals("a.example/v1", flat.first())

        // 两级共享：/live/<上游>/<频道>.m3u8，两个上游各挂若干频道 → 两族。
        RouteTopology.reindex(
            listOf(
                "http://b.example/live/cdnA/ch1.m3u8", "http://b.example/live/cdnA/ch2.m3u8",
                "http://b.example/live/cdnB/ch3.m3u8", "http://b.example/live/cdnB/ch4.m3u8",
            ),
        )
        val upA = RouteTopology.prefix("http://b.example/live/cdnA/ch1.m3u8")
        val upB = RouteTopology.prefix("http://b.example/live/cdnB/ch3.m3u8")
        assertEquals("b.example/live/cdna", upA)
        assertNotEquals("两个上游不该并族", upA, upB)

        // 客户端目录：/<客户端id>/<频道>/index.m3u8 → 按客户端分族。
        RouteTopology.reindex(
            listOf(
                "http://c.example/c1/news/index.m3u8", "http://c.example/c1/sport/index.m3u8",
                "http://c.example/c2/movie/index.m3u8",
            ),
        )
        assertEquals("c.example/c1", RouteTopology.prefix("http://c.example/c1/news/index.m3u8"))
        assertNotEquals(
            "不同客户端不该并族",
            RouteTopology.prefix("http://c.example/c1/news/index.m3u8"),
            RouteTopology.prefix("http://c.example/c2/movie/index.m3u8"),
        )

        // 一台一域名：没有可共用段，各自成族（最细的那一档）。
        RouteTopology.reindex(listOf("http://edge1.example/live.m3u8", "http://edge2.example/live.m3u8"))
        assertNotEquals(
            "不同域名不该并族",
            RouteTopology.prefix("http://edge1.example/live.m3u8"),
            RouteTopology.prefix("http://edge2.example/live.m3u8"),
        )
    }

    // ---------------- 三、模拟上游行为 ----------------

    @Test
    fun learnsFinalHostAndCoolsOnlyTheOffendingFamily() {
        server = ServerSocket(0)
        port = server!!.localPort
        serve(server!!)

        val gw = "http://127.0.0.1:$port"
        val relayA = "$gw/relay/a.m3u8"
        val relayDead = "$gw/relay/dead.m3u8"
        val proxyB = "$gw/proxy/b.m3u8"
        val proxyDead = "$gw/proxy/dead.m3u8"
        val numA = "$gw/111111"
        val numB = "$gw/222222"
        RouteTopology.reindex(listOf(relayA, relayDead, proxyB, proxyDead, numA, numB))

        assertEquals("relay 应同族", RouteTopology.prefix(relayA), RouteTopology.prefix(relayDead))
        assertNotEquals("两个 id 先各成一族", RouteTopology.prefix(numA), RouteTopology.prefix(numB))

        // 两个结构上无关的 id 跟到同一终点 → 学出 up:<host> 并并族。
        resolve(numA)
        resolve(numB)
        val learned = LineFamily.of(numA)
        assertTrue("应学到终点主机：$learned", learned.startsWith("up:"))
        assertEquals("同一终点应并成一族", learned, LineFamily.of(numB))

        // 上游自报「冷却中 9 秒」：这是**那一次请求**的回执，只停这一条线路。
        // 同族另一条线（同一台的 4K 版就是这种）不该陪跑，否则明明有活线路也会报没源。
        resolve(relayDead)
        assertTrue("这条线路应冷却", FamilyCooldown.lineCooling(relayDead))
        assertTrue("同族另一条线路不该被连坐", !FamilyCooldown.lineCooling("$gw/relay/a.m3u8"))
        assertTrue("一族还没被证实全挂", !FamilyCooldown.cooling(LineFamily.of(relayDead)))
        assertTrue("proxy 族不该被连坐", !FamilyCooldown.cooling(LineFamily.of(proxyB)))
        val remain = FamilyCooldown.lineRemainingMs(relayDead)
        assertTrue("应尊重上游给的 9 秒：$remain", remain in 8_000L..9_500L)

        // 一整族被确认挂掉（升级成族冷却）后，同族有线路出画 → 拆成独立族。
        FamilyCooldown.mute(LineFamily.of(relayDead), 9_000L)
        assertTrue("冷却期出画应学出拆分", LineFamily.notePlayed(relayA))
        assertTrue("应拆成 sp: 族：${LineFamily.of(relayA)}", LineFamily.of(relayA).startsWith("sp:"))
        assertEquals("同前缀一起拆", LineFamily.of(relayA), LineFamily.of(relayDead))

        // 认不出的措辞（502）同样先只停这一条线路。
        resolve(proxyDead)
        assertTrue("502 应让这条线路冷却", FamilyCooldown.lineCooling(proxyDead))
        assertTrue("proxy 族不该被一条线路连坐", !FamilyCooldown.cooling(LineFamily.of(proxyB)))

        assertTrue("302 应跟到终点：$requests", requests.any { it.contains("/cdnA/index.m3u8") })
    }

    private fun resolve(url: String) = runBlocking { resolveStream(url, emptyMap(), httpsOnly = false, probe = true) }

    private fun fetch(url: String): String? = runCatching {
        val connection = URL(url).openConnection() as HttpURLConnection
        connection.connectTimeout = 4_000
        connection.readTimeout = 6_000
        try {
            if (connection.responseCode != 200) null else connection.inputStream.bufferedReader().readText()
        } finally {
            connection.disconnect()
        }
    }.getOrNull()

    private fun serve(socket: ServerSocket) {
        Thread {
            while (!socket.isClosed) {
                try {
                    socket.accept().use { client ->
                        val line = client.getInputStream().bufferedReader().readLine().orEmpty()
                        val path = line.split(' ').getOrNull(1).orEmpty()
                        requests += path
                        val (status, headers, body) = responseFor(path)
                        val out = client.getOutputStream()
                        val head = buildString {
                            append("HTTP/1.1 ").append(status).append("\r\n")
                            headers.forEach { (k, v) -> append(k).append(": ").append(v).append("\r\n") }
                            append("Content-Length: ").append(body.toByteArray().size).append("\r\n")
                            append("Connection: close\r\n\r\n")
                        }
                        out.write(head.toByteArray())
                        out.write(body.toByteArray())
                        out.flush()
                    }
                } catch (_: Exception) {
                }
            }
        }.apply { isDaemon = true }.start()
    }

    private fun responseFor(path: String): Triple<String, Map<String, String>, String> = when {
        // 终点故意换 host：localhost 与 127.0.0.1 在分族看来不是同一台。
        path == "/111111" || path == "/222222" ->
            Triple("302 Found", mapOf("Location" to "http://localhost:$port/cdnA/index.m3u8"), "")
        path == "/cdnA/index.m3u8" || path == "/cdnB/index.m3u8" ->
            Triple("200 OK", mapOf("Content-Type" to "application/vnd.apple.mpegurl"), MANIFEST)
        path == "/relay/dead.m3u8" ->
            Triple(
                "200 OK",
                mapOf("Content-Type" to "application/json"),
                "CCTV1综合链接请求失败：官方 CDN 刚回 403（疑似限流），冷却中，9 秒后再向官方请求",
            )
        path == "/proxy/dead.m3u8" ->
            Triple("200 OK", mapOf("Content-Type" to "text/html"), "502 Bad Gateway")
        path.endsWith(".m3u8") ->
            Triple("200 OK", mapOf("Content-Type" to "application/vnd.apple.mpegurl"), MANIFEST)
        else -> Triple("404 Not Found", emptyMap(), "not found")
    }

    private companion object {
        const val MANIFEST = "#EXTM3U\n#EXT-X-VERSION:3\n#EXT-X-TARGETDURATION:2\n#EXTINF:2.0,\nseg.ts\n"
    }
}