// SPDX-License-Identifier: GPL-3.0-only
package com.nexttv

import android.app.Activity
import android.app.Instrumentation
import android.os.Bundle
import com.nexttv.core.data.RouteTopology
import com.nexttv.core.tv.FamilyCooldown
import com.nexttv.core.tv.LineFamily
import kotlinx.coroutines.runBlocking
import java.net.HttpURLConnection
import java.net.ServerSocket
import java.net.URL
import java.util.concurrent.CopyOnWriteArrayList
import com.nexttv.net.resolveStream

/**
 * 同一套规则，先在**真实订阅源**上对一遍，再换几种**写法完全不同的源**看它自己适配。
 *
 * 第一部分用局域网里那份 1905 订阅（网络不通就跳过，不判失败）：拿它真实的线路建
 * 索引，检查 relay / proxy / 纯 id 三类的分族结果，并按实测 302 终点把 id 并回一族。
 *
 * 第二部分是纯内存的三种「不同写法」：`/v1/<频道>` 扁平、`/live/<上游>/<频道>` 两级
 * 共享、`/<客户端id>/<频道>/index.m3u8` 客户端目录，验证规则不依赖任何路径约定。
 *
 * 第三部分让进程内模拟源真的回「冷却中，9 秒」「502 Bad Gateway」，验证措辞不写死、
 * 只停该族、以及冷却期出画会把合粗的族拆开。
 */
class LineFamilyMockSourceInstrumentation : Instrumentation() {
    private val results = mutableListOf<String>()
    private val requests = CopyOnWriteArrayList<String>()
    private var server: ServerSocket? = null
    private var port = 0

    override fun onCreate(args: Bundle?) {
        super.onCreate(args)
        start()
    }

    override fun onStart() {
        var code = Activity.RESULT_OK
        try {
            realSource()
            otherConventions()
            mockUpstream()
        } catch (t: Throwable) {
            code = Activity.RESULT_CANCELED
            results += "FAIL " + android.util.Log.getStackTraceString(t)
            sendStatus(0, Bundle().apply { putString("stream", "FAIL ${t.message}\n") })
        } finally {
            runCatching { server?.close() }
            LineFamily.reset()
            FamilyCooldown.reset()
            RouteTopology.reset()
        }
        finish(code, Bundle().apply { putString("stream", results.joinToString("\n") + "\n") })
    }

    // ---------------- 一、真实订阅源 ----------------

    private fun realSource() {
        val text = fetch("http://192.168.9.115:1905/interface.m3u") ?: run {
            results += "SKIP 局域网订阅不可达，跳过真实源对照"
            return
        }
        val urls = text.lineSequence().map { it.trim() }.filter { it.startsWith("http") }.toList()
        check(urls.size > 100) { "真实源线路太少：${urls.size}" }

        RouteTopology.reindex(urls)
        val relay = urls.filter { it.contains("/relay/") }
        val proxy = urls.filter { it.contains("/proxy/") }
        val numeric = urls.filter {
            it.substringBefore('?').substringAfterLast('/').let { s -> s.isNotEmpty() && s.all(Char::isDigit) }
        }
        val families = urls.map { RouteTopology.prefix(it) }.toSet()
        check(families.size < urls.size) { "每条线路都成一族，说明规则没起作用" }

        if (relay.size > 1) {
            val relayFamilies = relay.map { RouteTopology.prefix(it) }.toSet()
            check(relayFamilies.size == 1) { "relay 应并成一族：$relayFamilies" }
            check(relayFamilies.first().endsWith("/relay")) { "relay 族名不对：$relayFamilies" }
        }
        if (proxy.size > 1) {
            val proxyFamilies = proxy.map { RouteTopology.prefix(it) }.toSet()
            check(proxyFamilies.size == 1) { "proxy 应并成一族：$proxyFamilies" }
            check(proxyFamilies != relay.map { RouteTopology.prefix(it) }.toSet()) { "relay 与 proxy 不该同族" }
        }
        if (numeric.size > 1) {
            val numericFamilies = numeric.map { RouteTopology.prefix(it) }.toSet()
            check(numericFamilies.size == numeric.size) { "数字 id 结构上应各成一族" }
            numeric.forEach { LineFamily.noteResolved(it, "http://gslbmgsplive.miguvideo.com/x/index.m3u8") }
            val merged = numeric.map { LineFamily.of(it) }.toSet()
            check(merged.size == 1) { "同一终点应并回一族：$merged" }
            check(merged.first().startsWith("up:")) { "应按终点主机分族：$merged" }
        }
        passed(
            "真实源：${urls.size} 条线路 → ${families.size} 个结构族" +
                "（relay ${relay.size} 条 1 族 / proxy ${proxy.size} 条 1 族 / 数字 id ${numeric.size} 个先各自成族，学到同一终点后并成 1 族）",
        )
        LineFamily.reset()
        RouteTopology.reset()
    }

    // ---------------- 二、写法完全不同的几种源 ----------------

    private fun otherConventions() {
        // A. 扁平：/v1/<频道>.m3u8，第一段被所有频道共用 → 整家一族。
        RouteTopology.reindex(
            listOf("http://a.example/v1/cctv1.m3u8", "http://a.example/v1/cctv2.m3u8", "http://a.example/v1/hunan.m3u8"),
        )
        val flat = setOf("cctv1", "cctv2", "hunan").map { RouteTopology.prefix("http://a.example/v1/$it.m3u8") }
        check(flat.size == 1 && flat.first() == "a.example/v1") { "扁平源应整家一族：$flat" }
        passed("另一种写法（/v1/<频道>）：被共用的 v1 就是上游，整家一族")

        // B. 两级共享：/live/<上游>/<频道>.m3u8，两个上游各挂若干频道 → 两族。
        RouteTopology.reindex(
            listOf(
                "http://b.example/live/cdnA/ch1.m3u8", "http://b.example/live/cdnA/ch2.m3u8",
                "http://b.example/live/cdnB/ch3.m3u8", "http://b.example/live/cdnB/ch4.m3u8",
            ),
        )
        val a = RouteTopology.prefix("http://b.example/live/cdnA/ch1.m3u8")
        val b = RouteTopology.prefix("http://b.example/live/cdnB/ch3.m3u8")
        check(a == "b.example/live/cdnA") { "上游段应进族名：$a" }
        check(a != b) { "两个上游不该并族" }
        passed("另一种写法（/live/<上游>/<频道>）：按上游段分族 → $a / $b")

        // C. 客户端目录：/<客户端id>/<频道>/index.m3u8 → 按客户端分族。
        RouteTopology.reindex(
            listOf(
                "http://c.example/c1/news/index.m3u8", "http://c.example/c1/sport/index.m3u8",
                "http://c.example/c2/movie/index.m3u8",
            ),
        )
        val c1 = RouteTopology.prefix("http://c.example/c1/news/index.m3u8")
        check(c1 == "c.example/c1") { "客户端目录应进族名：$c1" }
        check(c1 != RouteTopology.prefix("http://c.example/c2/movie/index.m3u8")) { "不同客户端不该并族" }
        passed("另一种写法（/<客户端>/<频道>/index）：按客户端目录分族")

        // D. 一台一域名：没有可共用段，只能各自成族（最细的那一档）。
        RouteTopology.reindex(listOf("http://edge1.example/live.m3u8", "http://edge2.example/live.m3u8"))
        check(
            RouteTopology.prefix("http://edge1.example/live.m3u8") !=
                RouteTopology.prefix("http://edge2.example/live.m3u8"),
        ) { "不同域名不该并族" }
        passed("另一种写法（一台一域名）：域名本身就是族")

        LineFamily.reset()
        RouteTopology.reset()
    }

    // ---------------- 三、模拟上游行为 ----------------

    private fun mockUpstream() {
        server = ServerSocket(0)
        port = server!!.localPort
        serve(server!!)

        val gw = "http://127.0.0.1:$port/gw"
        val relayA = "$gw/relay/a.m3u8"
        val relayDead = "$gw/relay/dead.m3u8"
        val proxyB = "$gw/proxy/b.m3u8"
        val proxyDead = "$gw/proxy/dead.m3u8"
        val numA = "$gw/111111"
        val numB = "$gw/222222"

        RouteTopology.reindex(listOf(relayA, relayDead, proxyB, proxyDead, numA, numB))
        check(RouteTopology.prefix(relayA) == RouteTopology.prefix(relayDead)) { "relay 应同族" }
        check(RouteTopology.prefix(numA) != RouteTopology.prefix(numB)) { "两个 id 先各成一族" }
        passed("模拟源：/gw/relay 与 /gw/proxy 分开成族，两个 id 先各成一族")

        runBlocking {
            resolve(numA)
            resolve(numB)
        }
        val learned = LineFamily.of(numA)
        check(learned.startsWith("up:")) { "跟跳 302 后应学到终点主机：$learned" }
        check(LineFamily.of(numB) == learned) { "同一终点应并成一族" }
        passed("模拟源：两个结构上无关的 id 跟到同一终点后并成一族（$learned）")

        runBlocking { resolve(relayDead) }
        check(FamilyCooldown.cooling(LineFamily.of(relayDead))) { "relay 族应进入冷却" }
        check(!FamilyCooldown.cooling(LineFamily.of(proxyB))) { "proxy 族不该被连坐" }
        val remain = FamilyCooldown.remainingMs(LineFamily.of(relayDead))
        check(remain in 8_000L..9_500L) { "应尊重上游给的 9 秒：$remain" }
        passed("模拟源：自报「冷却中 9 秒」只停 relay 族，proxy 不受影响")

        check(LineFamily.notePlayed(relayA)) { "冷却期出画应学出一次拆分" }
        check(LineFamily.of(relayA).startsWith("sp:")) { "应拆成独立族：${LineFamily.of(relayA)}" }
        check(LineFamily.of(relayA) == LineFamily.of(relayDead)) { "同前缀一起拆" }
        passed("模拟源：冷却中的族有线路出画 → 拆成独立族")

        runBlocking { resolve(proxyDead) }
        check(FamilyCooldown.cooling(LineFamily.of(proxyB))) { "认不出措辞也应按保守值冷却" }
        passed("模拟源：`502 Bad Gateway` 同样让 proxy 族冷却（措辞不写死）")

        check(requests.any { it.contains("/cdnA/index.m3u8") }) { "302 没有跟到终点" }
    }

    private suspend fun resolve(url: String) =
        com.nexttv.net.resolveStream(url, emptyMap(), httpsOnly = false, probe = true)

    private fun fetch(url: String): String? = runCatching {
        val connection = URL(url).openConnection() as HttpURLConnection
        connection.connectTimeout = 6_000
        connection.readTimeout = 8_000
        try {
            if (connection.responseCode != 200) null
            else connection.inputStream.bufferedReader().readText()
        } finally {
            connection.disconnect()
        }
    }.getOrNull()

    private fun passed(text: String) {
        results += "PASS $text"
        sendStatus(0, Bundle().apply { putString("stream", "PASS $text\n") })
    }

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
        path == "/gw/111111" || path == "/gw/222222" ->
            // 终点故意换 host：localhost 与 127.0.0.1 在分族看来不是同一台。
            Triple("302 Found", mapOf("Location" to "http://localhost:$port/cdnA/index.m3u8"), "")
        path == "/cdnA/index.m3u8" || path == "/cdnB/index.m3u8" ->
            Triple("200 OK", mapOf("Content-Type" to "application/vnd.apple.mpegurl"), MANIFEST)
        path == "/gw/relay/dead.m3u8" ->
            Triple(
                "200 OK",
                mapOf("Content-Type" to "application/json"),
                "CCTV1综合链接请求失败：官方 CDN 刚回 403（疑似限流），冷却中，9 秒后再向官方请求",
            )
        path == "/gw/proxy/dead.m3u8" ->
            Triple("200 OK", mapOf("Content-Type" to "text/html"), "502 Bad Gateway")
        path.endsWith(".m3u8") ->
            Triple("200 OK", mapOf("Content-Type" to "application/vnd.apple.mpegurl"), MANIFEST)
        else -> Triple("404 Not Found", emptyMap(), "not found")
    }

    private companion object {
        const val MANIFEST = "#EXTM3U\n#EXT-X-VERSION:3\n#EXT-X-TARGETDURATION:2\n#EXTINF:2.0,\nseg.ts\n"
    }
}