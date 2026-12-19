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
import com.nexttv.core.data.RouteTopology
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
 */
class ClusterAuditActivity : Activity() {

    private val tag = "ClusterAudit"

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
        out.appendLine("sources=${sources.size}")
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