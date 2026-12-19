// SPDX-License-Identifier: GPL-3.0-only
package com.nexttv

import com.nexttv.core.data.M3uParser
import com.nexttv.core.data.SimilarMergeMode
import com.nexttv.core.data.planChannelMerge
import com.nexttv.core.data.resolutionPixels
import org.junit.Assert.assertEquals
import org.junit.Test

class RouteResolutionTest {
    @Test
    fun declaredResolutionBecomesPixels() {
        assertEquals(3840L * 2160L, resolutionPixels("3840x2160"))
        assertEquals(1920L * 1080L, resolutionPixels("1920×1080"))
        assertEquals(1280L * 720L, resolutionPixels("720p"))
        assertEquals(3840L * 2160L, resolutionPixels("4K"))
        assertEquals(1920L * 1080L, resolutionPixels("1080p"))
        assertEquals(0L, resolutionPixels(""))
        assertEquals(0L, resolutionPixels("auto"))
    }

    @Test
    fun parserCarriesXResolutionIntoTheRoute() {
        val parsed = M3uParser.parse(
            """
            #EXTM3U
            #EXTINF:-1 tvg-id="js" tvg-name="江苏卫视" x-resolution="3840x2160",江苏卫视
            http://gw.test/relay/4k.m3u8
            """.trimIndent(),
            "provider",
        )
        val route = parsed.channels.single().playbackRoutes.single()
        assertEquals("3840x2160", route.resolution)
        assertEquals(3840L * 2160L, route.routePixels)
    }

    @Test
    fun mergedMixesKeepEachRoutesOwnQuality() {
        val text = """
            #EXTM3U
            #EXTINF:-1 tvg-id="js" tvg-name="江苏卫视" x-resolution="3840x2160",江苏卫视
            http://gw.test/relay/4k.m3u8
            #EXTINF:-1 tvg-id="js" tvg-name="江苏卫视" x-resolution="1920x1080",江苏卫视
            http://gw.test/proxy/1080.m3u8
        """.trimIndent()
        val channel = planChannelMerge(
            M3uParser.parse(text, "provider").channels,
            SimilarMergeMode.STANDARD,
            mapOf("provider" to 0),
        ).channels.single()
        assertEquals(2, channel.playbackRoutes.size)
        // 4K 那条排在最前面，说明合并后仍能按声明分辨率区分档位。
        assertEquals(3840L * 2160L, channel.playbackRoutes.maxOf { it.routePixels })
        assertEquals(1920L * 1080L, channel.playbackRoutes.minOf { it.routePixels })
    }
}