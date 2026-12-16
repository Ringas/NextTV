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

    /** 同一个台在两类分组各出现一次（江苏卫视 卫视 / 4K专区），合成一张卡、沿用本体分组。 */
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

    /** 普通台（CCTV16）源里只给了一条 4K 线路，就是央视的一张卡，画质记 4K。 */
    @Test
    fun normalChannelWithOnlyUhdRouteStaysInItsGroup() {
        val cctv16 = c("b1", name = "CCTV16奥林匹克", tvg = "CCTV16奥林匹克", group = "央视")
        val resolution: (ChannelRoute) -> ResolutionClass? = { ResolutionClass.UHD4K }
        val plan = planChannelMerge(listOf(cctv16), SimilarMergeMode.OFF, rank, resolution)
        assertEquals(1, plan.channels.size)
        assertEquals("央视", plan.channels.first().group)
    }

    /** 名字带 4K、源里也只给了 4K 线路：仍然按源里的 group-title 归组，不再搬进 4K 专区。 */
    @Test
    fun named4kChannelKeepsItsSourceGroup() {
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

    /** 广东4K超高清 与广东卫视的流/ID/名字三条都不相同：各自一张卡，广东那条留在地方综合。 */
    @Test
    fun uhdVersionWithDifferentIdentityStaysItsOwnCard() {
        val gd = c("g1", name = "广东卫视", tvg = "广东卫视", group = "卫视")
        val gdzj = c("g2", name = "广东珠江频道", tvg = "广东珠江频道", group = "地方综合")
        val gd4k = c("g3", name = "广东4K超高清", tvg = "广东4K超高清", group = "地方综合", url = "https://example.test/gd4k.m3u8")
        val plan = planChannelMerge(listOf(gd, gdzj, gd4k), SimilarMergeMode.OFF, rank)
        assertEquals(3, plan.channels.size)
        assertEquals("卫视", plan.channels.single { it.name == "广东卫视" }.group)
        assertEquals("地方综合", plan.channels.single { it.name == "广东4K超高清" }.group)
        assertTrue(plan.channels.none { it.group == "4K专区" })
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

    // ---- 统一身份规则：台号 + 落款，画质只是画质 ----

    /** CCTV-4K / CCTV-8K 是独立频道：与 CCTV4中文国际、CCTV8电视剧 各自一张卡。 */
    @Test
    fun ultraHdCctvChannelsNeverJoinTheirNormalNeighbour() {
        val list = listOf(
            c("n1", name = "CCTV4中文国际", tvg = "CCTV4中文国际", group = "央视"),
            c("n2", name = "CCTV8电视剧", tvg = "CCTV8电视剧", group = "央视"),
            c("u1", name = "CCTV4K超高清", tvg = "CCTV4K超高清", group = "央视", url = "https://s.test/ysp-cctv4k.m3u8"),
            c("u2", name = "CCTV8K超高清", tvg = "CCTV8K超高清", group = "央视", url = "https://s.test/ysp-cctv8k.m3u8"),
        )
        val plan = planChannelMerge(list, SimilarMergeMode.OFF, rank)
        assertEquals(4, plan.channels.size)
        assertEquals(0, plan.stats.conflicts)
        assertTrue(plan.channels.any { it.name == "CCTV4K超高清" })
        assertTrue(plan.channels.any { it.name == "CCTV8K超高清" })
    }

    /** 台号相同、落款不同：CCTV4 的三个地区版本不是一个台。 */
    @Test
    fun cctvRegionalVariantsStayApart() {
        val list = listOf(
            c("a1", name = "CCTV4中文国际", tvg = "CCTV4中文国际", group = "央视"),
            c("a2", name = "CCTV4欧洲", tvg = "CCTV4欧洲", group = "央视", url = "https://s.test/eu.m3u8"),
            c("a3", name = "CCTV4美洲", tvg = "CCTV4美洲", group = "央视", url = "https://s.test/am.m3u8"),
        )
        assertEquals(3, planChannelMerge(list, SimilarMergeMode.OFF, rank).channels.size)
    }

    /** 同一台既有 4K 线路又有普通线路：合一张卡，4K 线路排前面。 */
    @Test
    fun sameChannelWith4kFeedIsOneCard() {
        val plain = c("a1", name = "CCTV16奥林匹克", tvg = "CCTV16奥林匹克", group = "央视")
        val ultra = c(
            "a2", name = "CCTV16奥林匹克4K", tvg = "CCTV16奥林匹克4K", group = "央视",
            url = "https://s.test/cctv16-4k.m3u8",
        )
        val resolution: (ChannelRoute) -> ResolutionClass? = { route ->
            if (route.url.contains("-4k")) ResolutionClass.UHD4K else ResolutionClass.NORMAL
        }
        val card = planChannelMerge(listOf(plain, ultra), SimilarMergeMode.OFF, rank, resolution).channels.single()
        assertEquals(2, card.playbackRoutes.size)
        assertTrue(card.playbackRoutes.first().url.contains("-4k"))
        assertEquals("央视", card.group)
    }

    /** 地方台的 4K 线路同理：江苏卫视 + 江苏卫视4K 一张卡。 */
    @Test
    fun provincialChannelWith4kFeedIsOneCard() {
        val plain = c("a1", name = "江苏卫视", tvg = "江苏卫视", group = "卫视")
        val ultra = c(
            "a2", name = "江苏卫视4K", tvg = "江苏卫视4K", group = "卫视",
            url = "https://s.test/js-4k.m3u8",
        )
        val card = planChannelMerge(listOf(plain, ultra), SimilarMergeMode.OFF, rank).channels.single()
        assertEquals(2, card.routes.size)
    }

    /** 括号里的「海外版」不是一个装饰词：大湾区卫视 与 海外版 各自一张卡。 */
    @Test
    fun parenthesisedEditionIsItsOwnCard() {
        val main = c("a1", name = "大湾区卫视", tvg = "大湾区卫视", group = "广东")
        val oversea = c(
            "a2", name = "大湾区卫视（海外版）", tvg = "大湾区卫视（海外版）", group = "广东",
            url = "https://s.test/gba-oversea.m3u8",
        )
        assertEquals(2, planChannelMerge(listOf(main, oversea), SimilarMergeMode.OFF, rank).channels.size)
    }

    /** 合集组（央视频）不参与归属：整套台被抄进合集组时，卡仍回到「央视」「卫视」。 */
    @Test
    fun containerGroupDoesNotOwnTheCard() {
        val raw = """
            #EXTM3U
            #EXTINF:-1 tvg-id="CCTV1综合" group-title="央视频",CCTV1综合
            http://s.test/mirror-cctv1.m3u8
            #EXTINF:-1 tvg-id="CCTV1综合" group-title="央视",CCTV1综合
            http://s.test/cctv1.m3u8
            #EXTINF:-1 tvg-id="北京卫视" group-title="央视频",北京卫视
            http://s.test/mirror-bj.m3u8
            #EXTINF:-1 tvg-id="北京卫视" group-title="卫视",北京卫视
            http://s.test/bj.m3u8
            #EXTINF:-1 tvg-id="CCTV风云剧场" group-title="央视频",CCTV风云剧场
            http://s.test/fy.m3u8
        """.trimIndent()
        val parsed = M3uParser.parse(raw, "a").channels
        val plan = planChannelMerge(parsed, SimilarMergeMode.OFF, rank)
        assertEquals(3, plan.channels.size)
        assertEquals("央视", plan.channels.single { it.name == "CCTV1综合" }.group)
        assertEquals("卫视", plan.channels.single { it.name == "北京卫视" }.group)
        // 只出现在合集组里的台，仍然留在合集组，不会掉进未分组
        assertEquals("央视频", plan.channels.single { it.name == "CCTV风云剧场" }.group)
    }
}
