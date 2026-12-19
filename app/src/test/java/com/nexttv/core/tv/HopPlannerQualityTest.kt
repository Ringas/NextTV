// SPDX-License-Identifier: GPL-3.0-only
package com.nexttv.core.tv

import com.nexttv.core.data.Channel
import com.nexttv.core.data.ChannelRoute
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 「最近的可播台」里「可播」这一半：质量分档只改变同方向上的先后，不改变方向。
 */
class HopPlannerQualityTest {

    private fun ch(id: String, vararg urls: String) =
        Channel(
            id = id, name = id, tvgId = "", logo = "", group = "", url = urls.first(),
            sourceId = "s", number = 0,
            routes = urls.map { ChannelRoute(url = it, sourceId = "s", originalId = id) },
        )

    private fun plan(
        candidates: List<Channel>,
        families: Map<String, List<String>>,
        quality: Map<String, Int>,
    ) = HopPlanner.plan(
        candidates = candidates,
        excluded = emptySet(),
        familyOf = { c -> families.getValue(c.id) },
        cooling = { false },
        remaining = { 0L },
        perFamilyLimit = 1,
        quality = { c -> quality[c.id] ?: 0 },
    )

    @Test
    fun `healthier neighbour wins over a nearer single route channel`() {
        // a 是「最近」但只剩一条线；b 稍远但还稳。跳 b 比跳 a 再跳一次便宜。
        val a = ch("a", "http://ha/a.m3u8")
        val b = ch("b", "http://hb/b1.m3u8", "http://hb/b2.m3u8", "http://hb/b3.m3u8")
        val p = plan(listOf(a, b), mapOf("a" to listOf("st:ha"), "b" to listOf("st:hb")),
            mapOf("a" to 1, "b" to 3))
        assertEquals("b", p.channel?.id)
    }

    @Test
    fun `same quality keeps direction order`() {
        val a = ch("a", "http://ha/a1.m3u8", "http://ha/a2.m3u8")
        val b = ch("b", "http://hb/b1.m3u8", "http://hb/b2.m3u8")
        val p = plan(listOf(a, b), mapOf("a" to listOf("st:ha"), "b" to listOf("st:hb")),
            mapOf("a" to 2, "b" to 2))
        assertEquals("a", p.channel?.id)
    }

    @Test
    fun `avoid still outranks quality`() {
        // 刚失败那一族就算还有三条线，也不该在下一跳立刻回去撞它。
        val fresh = ch("fresh", "http://ha/a1.m3u8", "http://ha/a2.m3u8", "http://ha/a3.m3u8")
        val other = ch("other", "http://hb/b.m3u8")
        val p = HopPlanner.plan(
            candidates = listOf(fresh, other),
            excluded = emptySet(),
            familyOf = { c -> listOf(if (c.id == "fresh") "st:ha" else "st:hb") },
            cooling = { false },
            remaining = { 0L },
            avoid = setOf("st:ha"),
            perFamilyLimit = 1,
            quality = { c -> if (c.id == "fresh") 3 else 1 },
        )
        assertEquals("other", p.channel?.id)
    }
}