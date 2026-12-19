package com.nexttv.core.tv

import com.nexttv.core.data.Channel
import com.nexttv.core.data.ChannelRoute
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 兜底那几档：单簇源、全族冷却、族额度用完、认不出族。
 *
 * 这些场景在真源上很难碰巧复现（要么整份源坏掉，要么得等到某一刻），所以全部
 * 钉成纯函数用例：一旦有人把「单簇源」判成「整源不可播」，或者把认不出族的线路
 * 悄悄从候选里丢掉，这里先红。
 */
class HopPlannerFallbackTest {

    private fun ch(id: String, name: String, vararg urls: String) =
        Channel(
            id = id, name = name, tvgId = "", logo = "", group = "", url = urls.first(),
            sourceId = "s", number = 0,
            routes = urls.map { ChannelRoute(url = it, sourceId = "s", originalId = id) },
        )

    private fun plan(
        candidates: List<Channel>,
        families: Map<String, List<String>>,
        cooling: Set<String> = emptySet(),
        wait: Map<String, Long> = emptyMap(),
        avoid: Set<String> = emptySet(),
        excluded: Set<String> = emptySet(),
        broad: Set<String> = emptySet(),
        hops: Map<String, Int> = emptyMap(),
        perFamilyLimit: Int = 1,
    ) = HopPlanner.plan(
        candidates = candidates,
        excluded = excluded,
        familyOf = { c -> families.getValue(c.id) },
        cooling = { it in cooling },
        remaining = { wait[it] ?: 0L },
        avoid = avoid,
        broad = { it in broad },
        familyHops = { hops[it] ?: 0 },
        perFamilyLimit = perFamilyLimit,
    )

    @Test fun singleClusterSourceFallsBackToSequentialOrder() {
        // 整份订阅只有一家上游：族过滤没有信息量，必须按方向顺序照走，不能停
        val a = ch("a", "台一", "u1")
        val b = ch("b", "台二", "u2")
        val p = plan(
            listOf(a, b),
            families = mapOf("a" to listOf("A"), "b" to listOf("A")),
            avoid = setOf("A"),
        )
        assertEquals(HopPlanner.Tier.SEQUENTIAL, p.tier)
        assertEquals("台一", p.channel?.name)
        assertEquals(HopPlanner.Reason.OK, p.reason)
    }

    @Test fun singleClusterCoolingBecomesOneWholeSourceWait() {
        // 单簇源整源冷却：不是「每个台都坏」，是这一家要等，等多久要能算出来
        val a = ch("a", "台一", "u1")
        val b = ch("b", "台二", "u2")
        val p = plan(
            listOf(a, b),
            families = mapOf("a" to listOf("A"), "b" to listOf("A")),
            cooling = setOf("A"),
            wait = mapOf("A" to 15_000L),
        )
        assertEquals(HopPlanner.Tier.SEQUENTIAL, p.tier)
        assertNull(p.channel)
        assertEquals(HopPlanner.Reason.ALL_COOLING, p.reason)
        assertEquals(15_000L, p.shortestWaitMs)
    }

    @Test fun broadFamilyIsTreatedAsSingleCluster() {
        // 两族但一族吃掉全源：那一族一扣冷却就全源陪跑，族过滤没有意义
        val a = ch("a", "台一", "u1")
        val b = ch("b", "台二", "u2")
        val p = plan(
            listOf(a, b),
            families = mapOf("a" to listOf("BIG"), "b" to listOf("small")),
            broad = setOf("BIG"),
        )
        assertEquals(HopPlanner.Tier.SEQUENTIAL, p.tier)
    }

    @Test fun unknownFamilyChannelsAreNeverDropped() {
        // 认不出族的线路以前被 continue 掉：一份结构奇怪的源会因此跳台失灵且无日志
        val plain = ch("p", "无族台", "u1")
        val known = ch("k", "已知台", "u2")
        val p = plan(
            listOf(plain, known),
            families = mapOf("p" to listOf(LineFamily.OTHER), "k" to listOf("A", "B")),
            cooling = setOf("A", "B"),
        )
        assertEquals("无族台", p.channel?.name)
        assertEquals(1, p.unknownFamily)
    }

    @Test fun usedUpFamilyIsReportedAsExhaustedNotCooling() {
        // 族没在冷却，但这一族本次自救已经用过：等冷却没有意义，等额度才有
        val a = ch("a", "台一", "u1")
        val p = plan(
            listOf(a),
            families = mapOf("a" to listOf("A", "B")),
            hops = mapOf("A" to 1, "B" to 1),
            perFamilyLimit = 1,
        )
        assertNull(p.channel)
        assertEquals(HopPlanner.Reason.ALL_EXHAUSTED, p.reason)
    }

    @Test fun allCandidatesTriedIsExhausted() {
        val a = ch("a", "台一", "u1")
        val p = plan(listOf(a), families = mapOf("a" to listOf("A")), excluded = setOf("a"))
        assertNull(p.channel)
        assertEquals(HopPlanner.Reason.ALL_EXHAUSTED, p.reason)
    }

    @Test fun noCandidateAtAllIsNoFamily() {
        val p = plan(emptyList(), families = emptyMap())
        assertNull(p.channel)
        assertEquals(HopPlanner.Reason.NO_FAMILY, p.reason)
    }

    @Test fun multiplierChannelStillQualifiesWhenOnlyOneOfItsFamiliesIsAvoided() {
        // 多线路台：relay 坏、proxy 好。avoid 只放坏的那一族，第一轮就该命中它，
        // 不能因为它「有一条线在坏族里」就整台跳过
        val mixed = ch("m", "混合台", "u1", "u2")
        val p = plan(
            listOf(mixed),
            families = mapOf("m" to listOf("A", "B")),
            avoid = setOf("A"),
        )
        assertEquals("混合台", p.channel?.name)
        assertTrue(p.switchedFamily)
    }
}