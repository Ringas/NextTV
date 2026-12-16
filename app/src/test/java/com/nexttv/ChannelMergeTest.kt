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
        group: String = "新闻",
    ) = Channel(id, name, tvg, "", group, url, source, headers = headers)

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

    /** A141 画质合卡：普通台的 1080p 与 4K 线路合成一张卡，4K 那条排在前面。 */
    @Test
    fun uhdAndNormalQualityShareOneCard() {
        val hd = c("a1", name = "CCTV5", tvg = "cctv5")
        val uhd = c("a2", name = "CCTV5", tvg = "cctv5", url = "https://example.test/cctv5-4k.m3u8")
        val resolution: (ChannelRoute) -> ResolutionClass? = { route ->
            if (route.url.contains("-4k")) ResolutionClass.UHD4K else ResolutionClass.NORMAL
        }
        val plan = planChannelMerge(listOf(hd, uhd), SimilarMergeMode.OFF, rank, resolution)
        val card = plan.channels.single()
        assertEquals(2, card.playbackRoutes.size)
        assertTrue(card.playbackRoutes.first().url.contains("-4k"))
        assertEquals(1, plan.stats.qualityMerged)
        assertEquals(1, plan.stats.multiRoute)
        assertEquals("新闻", card.group)
    }

    /** 同名但分属「央视」与「4K专区」的两条线路也只留一张卡，编号不会再跳号。 */
    @Test
    fun sameChannelInTwoGroupsCollapsesIntoOneCard() {
        val cctv = c("a1", name = "CCTV16奥林匹克", tvg = "cctv16").copy(group = "央视")
        val ultra = c("a2", name = "CCTV16奥林匹克", tvg = "cctv16", url = "https://example.test/uhd.m3u8")
            .copy(group = "4K专区")
        val resolution: (ChannelRoute) -> ResolutionClass? = { route ->
            if (route.url.contains("uhd")) ResolutionClass.UHD4K else ResolutionClass.NORMAL
        }
        val plan = planChannelMerge(listOf(cctv, ultra), SimilarMergeMode.OFF, rank, resolution)
        val card = plan.channels.single()
        assertEquals(2, card.playbackRoutes.size)
        // 同一台只留一张卡，并回普通分组「央视」。
        assertEquals("央视", card.group)
    }

    /** 真播放列表形状：同一台在「央视」和「4K专区」各一条，合卡后只剩一张、线路按画质排。 */
    @Test
    fun crossGroupQualityDuplicatesBecomeOneCardEach() {
        val raw = """
            #EXTM3U
            #EXTINF:-1 tvg-id="cctv1" group-title="央视",CCTV1综合
            http://s.test/cctv1.m3u8
            #EXTINF:-1 tvg-id="cctv1" group-title="4K专区",CCTV1综合
            http://s.test/cctv1-4k.m3u8
            #EXTINF:-1 tvg-id="cctv16" group-title="央视",CCTV16奥林匹克
            http://s.test/cctv16.m3u8
            #EXTINF:-1 tvg-id="cctv16" group-title="4K专区",CCTV16奥林匹克
            http://s.test/cctv16-4k.m3u8
        """.trimIndent()
        val parsed = M3uParser.parse(raw, "a").channels
        assertEquals(4, parsed.size)
        val resolution: (ChannelRoute) -> ResolutionClass? = { route ->
            if (route.url.contains("-4k")) ResolutionClass.UHD4K else ResolutionClass.NORMAL
        }
        val plan = planChannelMerge(parsed, SimilarMergeMode.OFF, rank, resolution)
        assertEquals(2, plan.channels.size)
        plan.channels.forEach { card ->
            assertEquals(2, card.playbackRoutes.size)
            assertTrue(card.playbackRoutes.first().url.contains("-4k"))
            // 普通台带了一条 4K 线路，仍然留在「央视」，不搬到 4K 专区。
            assertEquals("央视", card.group)
        }
        assertEquals(2, plan.stats.qualityMerged)
    }

    /** 名字本身就是 4K 台的（CCTV4K、CCTV8K），即使归一化后与 CCTV4/CCTV8 同号也不许并。 */
    @Test
    fun standAloneUhdChannelsStayIndependent() {
        val cctv4 = c("a1", name = "CCTV4中文国际", tvg = "cctv4")
        val cctv4k = c("a2", name = "CCTV4K超高清", tvg = "cctv4k", url = "https://example.test/4k.m3u8")
        val cctv8 = c("a3", name = "CCTV8电视剧", tvg = "cctv8")
        val cctv8k = c("a4", name = "CCTV8K超高清", tvg = "cctv8k", url = "https://example.test/8k.m3u8")
        val plan = planChannelMerge(
            listOf(cctv4, cctv4k, cctv8, cctv8k), SimilarMergeMode.OFF, rank,
        ) { route -> if (route.url.contains("4k")) ResolutionClass.UHD4K else null }
        assertEquals(4, plan.channels.size)
        assertEquals(2, plan.channels.count { it.group == "4K专区" })
        assertEquals(listOf("CCTV4K超高清", "CCTV8K超高清"), plan.channels.filter { it.group == "4K专区" }.map { it.name })
    }

    /** 4K 专区里名字不带 4K 的条目（江苏卫视），并回它本来所在的卫视分组。 */
    @Test
    fun uhdLineIn4kGroupReturnsToItsOwnGroup() {
        val normal = c("a1", name = "江苏卫视", tvg = "js").copy(group = "卫视")
        val uhd = c("a2", name = "江苏卫视", tvg = "js", url = "https://example.test/js-4k.m3u8")
            .copy(group = "4K专区")
        val resolution: (ChannelRoute) -> ResolutionClass? = { route ->
            if (route.url.contains("-4k")) ResolutionClass.UHD4K else null
        }
        val card = planChannelMerge(listOf(normal, uhd), SimilarMergeMode.OFF, rank, resolution).channels.single()
        assertEquals(2, card.playbackRoutes.size)
        assertEquals("卫视", card.group)
        assertEquals("江苏卫视", card.name)
    }

    /** 只有 4K 线路的台（CCTV4K）单独一张卡留在 4K 专区，不与 CCTV4 混。 */
    @Test
    fun uhdOnlyChannelKeepsItsOwnCard() {
        val cctv4 = c("a1", name = "CCTV4中文国际", tvg = "cctv4")
        val cctv4k = c("a2", name = "CCTV4K超高清", tvg = "cctv4k", url = "https://example.test/cctv4k.m3u8")
        val resolution: (ChannelRoute) -> ResolutionClass? = { route ->
            if (route.url.contains("4k")) ResolutionClass.UHD4K else ResolutionClass.NORMAL
        }
        val plan = planChannelMerge(listOf(cctv4, cctv4k), SimilarMergeMode.OFF, rank, resolution)
        assertEquals(2, plan.channels.size)
        val card = plan.channels.single { it.name == "CCTV4K超高清" }
        assertEquals("4K专区", card.group)
        assertEquals("CCTV4中文国际", plan.channels.single { it.group != "4K专区" }.name)
    }

    /** 普通台（CCTV16）源里只给了一条 4K 线路，仍然只是央视的一张卡，不进 4K 专区。 */
    @Test
    fun normalChannelWithOnlyUhdRouteStaysInItsGroup() {
        val cctv16 = c("b1", name = "CCTV16奥林匹克", tvg = "CCTV16奥林匹克", group = "央视")
        val resolution: (ChannelRoute) -> ResolutionClass? = { ResolutionClass.UHD4K }
        val plan = planChannelMerge(listOf(cctv16), SimilarMergeMode.OFF, rank, resolution)
        assertEquals(1, plan.channels.size)
        assertEquals("央视", plan.channels.first().group)
    }

    /** 名字带 4K 但手里还有一条普通线路时，回到本组，不当超高清专用台。 */
    @Test
    fun uhdNameWithNormalRouteFallsBackToItsGroup() {
        val a = c("c1", name = "苏州4K", tvg = "苏州4K", group = "地方综合")
        val b = c("c2", name = "苏州4K", tvg = "苏州4K", group = "地方综合", url = "https://example.test/sz720.m3u8")
        val resolution: (ChannelRoute) -> ResolutionClass? = { route ->
            if (route.url.contains("720")) ResolutionClass.NORMAL else ResolutionClass.UHD4K
        }
        val plan = planChannelMerge(listOf(a, b), SimilarMergeMode.OFF, rank, resolution)
        assertEquals(1, plan.channels.size)
        assertEquals("地方综合", plan.channels.first().group)
        assertEquals(2, plan.channels.first().routes.size)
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
