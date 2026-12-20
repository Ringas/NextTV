// SPDX-License-Identifier: GPL-3.0-only
package com.nexttv.core.tv

import com.nexttv.core.data.RouteTopology
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * 「整源一族」的源不能按族扣冷却。
 *
 * 结构层分不出信息的典型样子：所有线路都挂在同一个共用段下，于是前缀 = 全源。
 * 这时上游说一句「冷却中，17 秒后再来」，如果照旧按族记账，结果是**全源陪跑**——
 * 每个台都要等 17 秒。这条护栏就是为这种源写的。
 */
class BroadFamilyGateTest {
    private val coolingBody = "频道正在冷却中，17 秒后再向官方请求"

    @Before
    fun setUp() {
        LineFamily.reset(); FamilyCooldown.reset(); RouteTopology.reset()
    }

    @After
    fun tearDown() {
        LineFamily.reset(); FamilyCooldown.reset(); RouteTopology.reset()
    }

    /** 整份订阅都走同一个共用目录：结构层只剩一个族。 */
    private fun fatSource(): List<String> =
        (1..80).map { "http://gw.example:1905/relay/$it.m3u8" } +
            (81..120).map { "http://gw.example:1905/relay/vip/$it.m3u8" }

    /** 正常的源：每个上游前缀各占几条。 */
    private fun normalSource(): List<String> =
        (1..20).map { "http://gw.example:1905/relay/$it.m3u8" } +
            (1..40).map { "http://cdn.example:8080/live/ch$it/index.m3u8" }

    @Test
    fun broadFamilyIsNeverMutedAsAFamily() {
        val routes = fatSource()
        RouteTopology.reindex(routes)
        assertEquals(routes.size, RouteTopology.total())
        val prefix = RouteTopology.prefix(routes.first())
        assertTrue("整源应压在一个前缀下", RouteTopology.sizeOf(prefix) * 10 >= RouteTopology.total() * 5)

        // 正文证据只停这一条线路（够窄，不会让全源陪跑）。
        assertEquals(17_000L, UpstreamGate.note(routes.first(), coolingBody))
        assertTrue(FamilyCooldown.lineCooling(routes.first()))
        routes.drop(1).take(4).forEach { UpstreamGate.note(it, coolingBody) }
        assertFalse("族太宽不该记冷却", FamilyCooldown.cooling(LineFamily.of(routes.first())))
    }

    @Test
    fun bodyEvidenceNeverMutesTheWholeFamily() {
        val routes = normalSource()
        RouteTopology.reindex(routes)
        val target = routes.first()
        val prefix = RouteTopology.prefix(target)
        assertTrue("这条源本身要分得开", RouteTopology.sizeOf(prefix) * 2 < RouteTopology.total())

        // 一条线路被拒：只停那一条，同族其它线路照常可试（同一台的 4K/1080p 两档）。
        assertEquals(17_000L, UpstreamGate.note(target, coolingBody))
        assertTrue(FamilyCooldown.lineCooling(target))
        assertFalse("一条线路被拒不代表整族挂了", FamilyCooldown.cooling(LineFamily.of(target)))
        assertFalse(FamilyCooldown.lineCooling(routes[1]))

        // 同族再连着几条线路被拒也只记各自那条：一族里另一档活线路不能被连坐，
        // 「整族停」只认上游明说别再来（429/Retry-After）。
        UpstreamGate.note(routes[1], coolingBody)
        UpstreamGate.note(routes[2], coolingBody)
        UpstreamGate.note(routes[3], coolingBody)
        assertFalse("正文证据不应升级成族冷却", FamilyCooldown.cooling(LineFamily.of(target)))
    }
}
