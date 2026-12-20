package com.nexttv.core.tv

import com.nexttv.core.data.Channel
import com.nexttv.core.data.ChannelRoute
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 自动换台按线族挑台：A 簇到额度了就直接去 B/C 簇，不再顺着频道表一个个撞。
 */
class HopPlannerTest {

    private fun ch(id: String, name: String, vararg urls: String) =
        Channel(
            id = id, name = name, tvgId = "", logo = "", group = "", url = urls.first(),
            sourceId = "s", number = 0,
            routes = urls.map { ChannelRoute(url = it, sourceId = "s", originalId = id) },
        )

    private fun plan(
        candidates: List<Channel>,
        cooling: Set<String>,
        wait: Map<String, Long> = emptyMap(),
        avoid: Set<String> = emptySet(),
        excluded: Set<String> = emptySet(),
        family: (Channel) -> List<String> = { c -> c.routes.map { it.url } },
    ) = HopPlanner.plan(
        candidates = candidates,
        excluded = excluded,
        familyOf = family,
        cooling = { it in cooling },
        remaining = { wait[it] ?: 0L },
        avoid = avoid,
    )

    @Test fun skipsTheClusterThatJustRefusedUs() {
        val a = ch("a", "A台", "ca")        // 与失败台同簇
        val b = ch("b", "B台", "cb")        // 另一簇
        val p = plan(listOf(a, b), cooling = setOf("ca"), avoid = setOf("ca"))
        assertEquals("B台", p.channel?.name)
        assertTrue(p.switchedFamily)
        assertEquals(listOf("A台"), p.skipped)
    }

    @Test fun neverLandsInsideACoolingCluster() {
        // 冷却族里的台一律不选，即使它就是离得最近的那一个
        val a = ch("a", "A台", "ca")
        val b = ch("b", "B台", "ca")
        val p = plan(listOf(a, b), cooling = setOf("ca"), wait = mapOf("ca" to 12_000L))
        assertNull(p.channel)
        assertEquals(12_000L, p.shortestWaitMs)
        assertEquals(2, p.skipped.size)
    }

    @Test fun shortestWaitCarriesTheEvidenceThatCausedIt() {
        // 「等多久」和「凭什么等」要一起交出去：Retry-After 说 12 秒就等 12 秒，
        // 正文猜出来的 12 秒通常偏保守，等待策略会按来源分档（见 HopWaitPolicy）。
        val a = ch("a", "A台", "ca")
        val p = HopPlanner.plan(
            candidates = listOf(a),
            excluded = emptySet(),
            familyOf = { c -> c.routes.map { it.url } },
            cooling = { it == "ca" },
            remaining = { 12_000L },
            sourceOf = { "status" },
        )
        assertNull(p.channel)
        assertEquals("status", p.shortestWaitSource)
    }

    @Test fun channelWithOneOpenRouteIsStillUsable() {
        // 同一个台里既有 A 簇也有 B 簇：可以用，换线会自己挑没冷却的那条
        val mixed = ch("m", "混合台", "ca", "cb")
        val p = plan(listOf(mixed), cooling = setOf("ca"), avoid = setOf("ca"))
        assertEquals("混合台", p.channel?.name)
        assertTrue(p.switchedFamily)
    }

    @Test fun fallsBackToSameClusterWhenNothingElseExists() {
        // 附近全是同一簇、但这一簇没冷却：照常去，不能因为「换不了簇」就停住
        val a = ch("a", "A台", "ca")
        val p = plan(listOf(a), cooling = emptySet(), avoid = setOf("ca"))
        assertEquals("A台", p.channel?.name)
        assertEquals(false, p.switchedFamily)
    }

    @Test fun alreadyTriedChannelsAreNotCandidates() {
        val a = ch("a", "A台", "cb")
        val p = plan(listOf(a), cooling = emptySet(), excluded = setOf("a"))
        assertNull(p.channel)
    }

    @Test fun shortestWaitDrivesTheRetry() {
        val a = ch("a", "A台", "ca", "ca2")
        val p = plan(listOf(a), cooling = setOf("ca", "ca2"), wait = mapOf("ca" to 9_000L, "ca2" to 4_000L))
        assertEquals(4_000L, p.shortestWaitMs)
    }

    @Test fun realSourceShapeKeepsTheNeighbourClustersSeparate() {
        // 1905 的真实形状：/relay/... 与 /proxy/... 是两簇，数字路径各自成簇
        val relay = ch("r", "relay台", "http://192.168.9.115:1905/relay/ysp-cctv1.m3u8")
        val proxy = ch("p", "proxy台", "http://192.168.9.115:1905/proxy/ysp-cctv2.m3u8")
        val families = mapOf(
            relay.id to LineFamily.of("http://192.168.9.115:1905/relay/ysp-cctv1.m3u8"),
            proxy.id to LineFamily.of("http://192.168.9.115:1905/proxy/ysp-cctv2.m3u8"),
        )
        val p = HopPlanner.plan(
            candidates = listOf(relay, proxy),
            excluded = emptySet(),
            familyOf = { families.getValue(it.id).let { f -> listOf(f) } },
            cooling = { it == families.getValue("r") },
            remaining = { 5_000L },
            avoid = setOf(families.getValue("r")),
        )
        assertEquals("proxy台", p.channel?.name)
        assertTrue(p.switchedFamily)
    }
}