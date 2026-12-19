// SPDX-License-Identifier: GPL-3.0-only
package com.nexttv.core.data

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * 分族只认 URL 形态，不认具体写法：这些用例断言的是「规则本身」，换一份订阅源
 * 也一样成立，不需要改测试里的期望值。
 */
class RouteTopologyTest {
    private val gw = "192.168.9.115:1905"

    @Before
    fun setUp() = RouteTopology.reset()

    @After
    fun tearDown() = RouteTopology.reset()

    @Test
    fun sharedPathSegmentBecomesOneFamily() {
        // relay 下 3 条、每条再下一段都不同 → relay 是上游分组，落到 host/relay。
        RouteTopology.reindex(
            listOf(
                "http://$gw/relay/ysp-cctv1.m3u8",
                "http://$gw/relay/ysp-cctv2.m3u8",
                "http://$gw/relay/ysp-cctv3.m3u8",
            ),
        )
        val a = RouteTopology.prefix("http://$gw/relay/ysp-cctv1.m3u8")
        val b = RouteTopology.prefix("http://$gw/relay/ysp-cctv3.m3u8")
        assertEquals("$gw/relay", a)
        assertEquals(a, b)
    }

    @Test
    fun distinctNamesUnderOneHostStayApart() {
        // 同一个 host 下、每条各占一个名字（只被自己用）→ 各自成族，不连坐。
        RouteTopology.reindex(
            listOf(
                "http://$gw/hnntv-13",
                "http://$gw/fengshows-info.flv",
                "http://$gw/iqilu-sdtv",
            ),
        )
        val hn = RouteTopology.prefix("http://$gw/hnntv-13")
        val feng = RouteTopology.prefix("http://$gw/fengshows-info.flv")
        val iqilu = RouteTopology.prefix("http://$gw/iqilu-sdtv")
        assertEquals(3, setOf(hn, feng, iqilu).size)
        assertTrue(hn.endsWith("/hnntv-13"))
    }

    @Test
    fun numericIdsAreSeparateUntilEvidenceMergesThem() {
        // 54 个纯数字短链：结构上每段只用一次，先各成一族（宁可分细）；
        // 真属于同一家会在运行时由 302 终点合并，见 LineFamilyTest。
        val urls = (1..5).map { "http://$gw/60880742$it" }
        RouteTopology.reindex(urls)
        assertEquals(5, urls.map(RouteTopology::prefix).toSet().size)
    }

    @Test
    fun deeperSharedSegmentIsIncludedOnce() {
        RouteTopology.reindex(
            listOf(
                "https://cdn3.indevs.in/stream/a.m3u8",
                "https://cdn3.indevs.in/stream/b.m3u8",
            ),
        )
        assertEquals("cdn3.indevs.in/stream", RouteTopology.prefix("https://cdn3.indevs.in/stream/a.m3u8"))
    }

    @Test
    fun hostIsLowercasedButPathsAreNotConfused() {
        RouteTopology.reindex(listOf("https://Live.Ysp.CC/live/a.m3u8", "https://Live.Ysp.CC/live/b.m3u8"))
        assertEquals("live.ysp.cc/live", RouteTopology.prefix("https://LIVE.YSP.CC/live/a.m3u8"))
    }

    @Test
    fun rootLevelFilesFallBackToHost() {
        // 根目录下每条一个文件：第一段只被自己用，族名仍是它自己（分细），
        // 但同一份清单里两条不同频道的族名不会相等。
        RouteTopology.reindex(listOf("http://a.example/cctv1.m3u8", "http://a.example/cctv2.m3u8"))
        assertNotEquals(
            RouteTopology.prefix("http://a.example/cctv1.m3u8"),
            RouteTopology.prefix("http://a.example/cctv2.m3u8"),
        )
    }

    @Test
    fun worksWithoutIndexButFiner() {
        // 索引没建过（例如刚启动还没刷新频道）时不能崩，也不能把所有台并成一家。
        RouteTopology.reset()
        val a = RouteTopology.prefix("http://$gw/relay/a.m3u8")
        val b = RouteTopology.prefix("http://$gw/relay/b.m3u8")
        assertEquals("$gw/relay", a)
        assertEquals(a, b)
    }

    @Test
    fun onlyTwoLevelsAreUsed() {
        RouteTopology.reindex(
            listOf(
                "http://g.example/vod/aa/1.m3u8",
                "http://g.example/vod/aa/2.m3u8",
                "http://g.example/vod/bb/3.m3u8",
                "http://g.example/vod/bb/4.m3u8",
            ),
        )
        // vod 被 4 条共用 → 带上；aa 被 2 条共用 → 也带上（深度上限 2 段）；
        // 再往下就是文件名，永不加进族名。
        assertEquals("g.example/vod/aa", RouteTopology.prefix("http://g.example/vod/aa/1.m3u8"))
    }

    @Test
    fun duplicateRoutesDoNotPromoteAChannelSegment() {
        // 同一条线路写两遍（zbds 源里 zohi 就是这样）：重复不能被当成「两个频道共用」，
        // 否则第二段会被抬成上游段，同一个上游被切成两族。
        val a = "http://z.example/video/ch-1/index.m3u8"
        val b = "http://z.example/video/ch-2/index.m3u8"
        RouteTopology.reindex(listOf(a, b, a))
        assertEquals("z.example/video", RouteTopology.prefix(a))
        assertEquals("z.example/video", RouteTopology.prefix(b))
    }

    @Test
    fun unparsableUrlFallsIntoOther() {
        assertEquals(RouteTopology.OTHER, RouteTopology.prefix("not a url"))
        assertEquals(RouteTopology.OTHER, RouteTopology.prefix(""))
    }
}