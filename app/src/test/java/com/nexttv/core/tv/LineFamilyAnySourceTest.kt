// SPDX-License-Identifier: GPL-3.0-only
package com.nexttv.core.tv

import com.nexttv.core.data.RouteTopology
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.net.HttpURLConnection
import java.net.URL

/**
 * 拿任意一份订阅源当场验一遍分族规则，用来回答「换这份源还认不认」。
 *
 * 跑法：`./gradlew :app:testDebugUnitTest -PextraSource=<订阅地址>`
 * 没给地址就自动跳过，不进 CI。断言的只有「规则没把整份源揉成一族」这类硬伤，
 * 具体切出几族靠 [println] 打出来看。
 */
class LineFamilyAnySourceTest {
    @After
    fun tearDown() {
        LineFamily.reset()
        RouteTopology.reset()
    }

    @Test
    fun reportsFamiliesForGivenSource() {
        val source = System.getProperty("nexttv.extraSource").orEmpty()
        assumeTrue("没给 -PextraSource，跳过", source.isNotBlank())
        val text = fetch(source)
        assumeTrue("订阅拉不下来：$source", text != null)

        // 生产口径是 M3uParser：先剥 `|User-Agent=…` 这类请求头，再按流地址去重。
        // 这里照同一口径数，否则真机（294 条）和这个测试（308 条）对不上，
        // 「同一个源两个数字」会让人误以为规则不稳定。
        val routes = text!!.lineSequence().map { it.trim() }
            .map { it.substringBefore('|').trim() }
            .filter { it.startsWith("http") }
            // 去重按生产用的「地址指纹」：会抹掉 token/ts 这类易变参数，所以比原样去重
            // 多命中几条——真机上 dup=14 / 294 条就是这么来的。
            .distinctBy { com.nexttv.core.data.ChannelIdentity.urlFingerprint(it).ifEmpty { it } }
            .toList()
        assertTrue("这份源没有线路：$source", routes.size > 0)

        RouteTopology.reindex(routes)
        val families = routes.groupBy { RouteTopology.prefix(it) }
        val hosts = routes.map(::hostKey).toSet()
        val perHost = routes.groupBy(::hostKey)
            .mapValues { (_, list) -> list.map { RouteTopology.prefix(it) }.toSet().size }

        println("SRC routes=${routes.size} hosts=${hosts.size} families=${families.size}")
        println("SRC 单线路族=${families.count { it.value.size == 1 }} 最多线路的族=${families.maxOf { it.value.size }}")
        println("SRC 一个 host 被拆成多族的情况=${perHost.count { it.value > 1 }} 个 host，最多 ${perHost.maxOf { it.value }} 族")
        families.entries.sortedByDescending { it.value.size }.take(12).forEach {
            println("SRC   ${it.value.size} 条 → ${it.key}")
        }
        perHost.filter { it.value > 1 }.entries.sortedByDescending { it.value }.take(6).forEach { entry ->
            val keys = routes.filter { hostKey(it) == entry.key }.map { RouteTopology.prefix(it) }.distinct()
            println("SRC 拆开 ${entry.key}: ${entry.value} 族 → ${keys.joinToString(" | ")}")
        }

        // 硬伤只有一个：不同 host 的线路绝不能落进同一族（族键以 host 开头，天然成立，
        // 这里防的是规则以后被人改坏）。
        families.keys.forEach { key ->
            assertTrue("族键应带 host：$key", key.contains(".") || key.contains(":") || key == RouteTopology.OTHER)
        }
        assertTrue("整份源被揉成一族，说明规则过粗", families.size > 1 || routes.size == 1)
    }

    /** 和规则同口径：默认端口不参与比较，`:80` 与省略端口是同一台。 */
    private fun hostKey(url: String): String {
        val authority = url.substringAfter("://").substringBefore('/').lowercase()
        return authority.removeSuffix(":80").removeSuffix(":443")
    }

    private fun fetch(url: String): String? = runCatching {
        val connection = URL(url).openConnection() as HttpURLConnection
        connection.connectTimeout = 6_000
        connection.readTimeout = 10_000
        connection.setRequestProperty("User-Agent", "Mozilla/5.0")
        try {
            if (connection.responseCode != 200) null else connection.inputStream.bufferedReader().readText()
        } finally {
            connection.disconnect()
        }
    }.getOrNull()
}