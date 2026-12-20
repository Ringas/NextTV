// SPDX-License-Identifier: GPL-3.0-only
package com.nexttv.core.tv

import com.nexttv.core.data.Channel
import com.nexttv.core.data.ChannelRoute
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 「最近的可播台」里「可播」这一半：方向定先后，质量定分档。
 */
class HopQualityTest {

    private fun channel(id: String, routes: Int): Channel =
        Channel(
            id = id,
            name = id,
            tvgId = "",
            logo = "",
            group = "",
            url = "http://h$id/1.m3u8",
            sourceId = "s",
            number = 0,
            routes = (1..routes).map { ChannelRoute(url = "http://h$id/$it.m3u8", sourceId = "s", originalId = id) },
        )

    @Test
    fun `score caps at three`() {
        assertEquals(0, HopQuality.score(0))
        assertEquals(1, HopQuality.score(1))
        assertEquals(3, HopQuality.score(3))
        assertEquals(3, HopQuality.score(9))
    }

    @Test
    fun `rank keeps direction order inside a bucket`() {
        val a = channel("a", 1)
        val b = channel("b", 1)
        val c = channel("c", 1)
        assertEquals(listOf(a, b, c), HopQuality.rank(listOf(a, b, c)) { 1 })
    }

    @Test
    fun `rank puts the healthier channel first`() {
        val near = channel("near", 1)
        val far = channel("far", 3)
        val ranked = HopQuality.rank(listOf(near, far)) { it.playbackRoutes.size }
        assertEquals(listOf(far, near), ranked)
    }

    @Test
    fun `rank is stable between equal scores`() {
        val a = channel("a", 2)
        val b = channel("b", 1)
        val c = channel("c", 2)
        val ranked = HopQuality.rank(listOf(a, b, c)) { it.playbackRoutes.size }
        assertEquals(listOf(a, c, b), ranked)
    }

    @Test
    fun `rank of one channel is untouched`() {
        val only = channel("only", 0)
        assertEquals(listOf(only), HopQuality.rank(listOf(only)) { 0 })
    }

    @Test
    fun `a channel that recently rendered beats a richer one`() {
        // 线路多只是「可能通」；近期真出过画是「亲眼见它通」。后者更便宜也更可信。
        assertEquals(
            HopQuality.score(3, playedRecently = true),
            HopQuality.score(3) + HopQuality.PROVEN_BONUS,
        )
        val proven = channel("proven", 1)
        val rich = channel("rich", 3)
        val ranked = HopQuality.rank(listOf(rich, proven)) { ch ->
            HopQuality.score(ch.playbackRoutes.size, ch.id == "proven")
        }
        assertEquals(listOf(proven, rich), ranked)
    }

    @Test
    fun `proven bonus still ranks by route count inside the proven bucket`() {
        val a = channel("a", 1)
        val b = channel("b", 2)
        val ranked = HopQuality.rank(listOf(a, b)) { ch ->
            HopQuality.score(ch.playbackRoutes.size, playedRecently = true)
        }
        assertEquals(listOf(b, a), ranked)
    }
}