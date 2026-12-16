package com.nexttv

import com.nexttv.core.data.*
import org.junit.Assert.*
import org.junit.Test

class ChannelMergeTest {
    private fun c(
        id: String,
        name: String = "CCTV1",
        tvg: String = "",
        url: String = "https://example.test/$id.m3u8",
        source: String = "a",
        headers: Map<String, String> = emptyMap(),
    ) = Channel(id, name, tvg, "", "新闻", url, source, headers = headers)

    private val rank = mapOf("a" to 0, "b" to 1, "c" to 2)

    @Test
    fun identicalStreamAcrossSourcesIsOneLine() {
        val a = c("a1", url = "https://cdn.test/live/cctv1.m3u8?token=111")
        val b = c("b1", name = "CCTV-1 综合", url = "https://cdn.test/live/cctv1.m3u8?token=222", source = "b")
        val plan = planChannelMerge(listOf(a, b), SimilarMergeMode.OFF, rank)
        val card = plan.channels.single()
        assertEquals(1, card.playbackRoutes.size)
        assertEquals("a1", card.playbackRoutes.single().originalId)
        assertTrue(card.id.startsWith("m-"))
    }

    @Test
    fun sameStreamWithDifferentAuthHeadersKeepsBothFallbacks() {
        val a = c("a1", url = "https://cdn.test/live/cctv1.m3u8")
        val b = c("b1", url = "https://cdn.test/live/cctv1.m3u8", source = "b", headers = mapOf("Referer" to "https://b.test/"))
        val card = planChannelMerge(listOf(a, b), SimilarMergeMode.OFF, rank).channels.single()
        assertEquals(2, card.playbackRoutes.size)
    }

    @Test
    fun sameTvgIdMergesEvenWhenNamesDiffer() {
        val a = c("a1", name = "央视一套", tvg = "CCTV1")
        val b = c("b1", name = "CCTV-1 综合", tvg = "cctv-1.cn", source = "b")
        val card = planChannelMerge(listOf(a, b), SimilarMergeMode.OFF, rank).channels.single()
        assertEquals(2, card.playbackRoutes.size)
        assertEquals("央视一套", card.name)
    }

    @Test
    fun sameNormalizedNameMergesWithoutIds() {
        val a = c("a1", name = "湖南卫视 ")
        val b = c("b1", name = "湖南 卫视", source = "b")
        assertEquals(1, planChannelMerge(listOf(a, b), SimilarMergeMode.OFF, rank).channels.size)
    }

    @Test
    fun conflictingIdsNeverMergeByName() {
        val a = c("a1", name = "新闻综合", tvg = "east")
        val b = c("b1", name = "新闻综合", tvg = "west", source = "b")
        val plan = planChannelMerge(listOf(a, b), SimilarMergeMode.OFF, rank)
        assertEquals(2, plan.channels.size)
        assertEquals(1, plan.stats.conflicts)
    }

    @Test
    fun hdAndSdOfOneChannelShareOneCard() {
        val hd = c("a1", name = "CCTV5 高清", tvg = "cctv5")
        val sd = c("a2", name = "CCTV5", tvg = "cctv5", url = "https://example.test/sd.m3u8")
        assertEquals(1, planChannelMerge(listOf(hd, sd), SimilarMergeMode.OFF, rank).channels.size)
    }

    @Test
    fun realUhdStaysOnItsOwnCard() {
        val sd = c("a1", name = "CCTV4K", tvg = "cctv4k")
        val uhd = c("a2", name = "CCTV4K", tvg = "cctv4k", url = "https://example.test/4k.m3u8")
        val resolution: (ChannelRoute) -> ResolutionClass? = { route ->
            if (route.url.contains("4k")) ResolutionClass.UHD4K else ResolutionClass.NORMAL
        }
        val plan = planChannelMerge(listOf(sd, uhd), SimilarMergeMode.OFF, rank, resolution)
        assertEquals(2, plan.channels.size)
        assertEquals(1, plan.channels.count { it.playbackRoutes.single().url.contains("4k") })
    }

    @Test
    fun nameSays4kButDecoded1080JoinsTheNormalCard() {
        val fake = c("a1", name = "CCTV1 4K", tvg = "cctv1")
        val plain = c("b1", name = "CCTV1", tvg = "cctv1", source = "b")
        val resolution: (ChannelRoute) -> ResolutionClass? = { ResolutionClass.NORMAL }
        assertEquals(1, planChannelMerge(listOf(fake, plain), SimilarMergeMode.OFF, rank, resolution).channels.size)
    }

    @Test
    fun lookAlikeNamesOnlyMergeWhenModeAllows() {
        val a = c("a1", name = "重庆新闻综合")
        val b = c("b1", name = "重庆新闻综合报道", source = "b")
        val off = planChannelMerge(listOf(a, b), SimilarMergeMode.OFF, rank)
        assertEquals(2, off.channels.size)
        assertEquals(1, off.stats.similarCandidates)
        assertEquals(1, planChannelMerge(listOf(a, b), SimilarMergeMode.STANDARD, rank).channels.size)
    }

    @Test
    fun sourcePriorityDecidesDisplayAndFirstRoute() {
        val a = c("a1", name = "CCTV1", tvg = "cctv1", url = "https://a.test/1.m3u8")
        val b = c("b1", name = "CCTV1 综合", tvg = "cctv1", url = "https://b.test/1.m3u8", source = "b")
        val card = planChannelMerge(listOf(b, a), SimilarMergeMode.OFF, rank).channels.single()
        assertEquals("CCTV1", card.name)
        assertEquals("a", card.playbackRoutes.first().sourceId)
    }

    /** 徽标里的"1/2"必须是最清晰的那条，不能被地址字母序抢到前面。 */
    @Test
    fun declaredResolutionOutranksUrlOrder() {
        val hd = c("a1", name = "CCTV1", tvg = "cctv1", url = "https://cdn.test/live/cctv1.m3u8")
            .copy(resolution = "1920x1080")
        val sd = c("b1", name = "CCTV1", tvg = "cctv1", url = "http://192.0.0.1/608807420", source = "b")
            .copy(resolution = "1280x720")
        val card = planChannelMerge(listOf(sd, hd), SimilarMergeMode.OFF, rank).channels.single()
        assertEquals(2, card.playbackRoutes.size)
        assertEquals("a1", card.playbackRoutes.first().originalId)
    }

    /** 没声明分辨率的线路排在已声明之后，且两次合并的顺序保持一致。 */
    @Test
    fun undeclaredResolutionSortsStablyAfterDeclared() {
        val declared = c("a1", name = "CCTV1", tvg = "cctv1", url = "https://cdn.test/live/cctv1.m3u8")
            .copy(resolution = "1280x720")
        val unknown = c("b1", name = "CCTV1", tvg = "cctv1", url = "http://192.0.0.1/608807420", source = "b")
        val first = planChannelMerge(listOf(unknown, declared), SimilarMergeMode.OFF, rank).channels.single()
        assertEquals("a1", first.playbackRoutes.first().originalId)
        val second = planChannelMerge(listOf(declared, unknown), SimilarMergeMode.OFF, rank).channels.single()
        assertEquals(first.playbackRoutes.map { it.originalId }, second.playbackRoutes.map { it.originalId })
    }

    @Test
    fun mergeIsDeterministicAndIdStable() {
        val a = c("a1", name = "CCTV1", tvg = "cctv1", url = "https://a.test/1.m3u8")
        val b = c("b1", name = "CCTV1", tvg = "cctv1", url = "https://b.test/1.m3u8", source = "b")
        val first = planChannelMerge(listOf(a, b), SimilarMergeMode.OFF, rank).channels.single()
        val second = planChannelMerge(listOf(b, a), SimilarMergeMode.OFF, rank).channels.single()
        assertEquals(first.id, second.id)
    }
}
