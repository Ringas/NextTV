package com.nexttv

import com.nexttv.core.tv.RouteRacer
import org.junit.Assert.*
import org.junit.Test

/**
 * 网关里有一部分线路：多码率主清单完全合法，变体清单却回「地址格式错误」纯文本。
 * 只看第一层会把这种线路当成好线路，切过去就是几十秒黑屏。
 */
class RouteRacerVariantTest {
    private val master = """
        #EXTM3U
        #EXT-X-STREAM-INF:PROGRAM-ID=1,BANDWIDTH=2084544
        01.m3u8?msisdn=abc&ProgramID=608807420
    """.trimIndent()

    @Test fun resolvesRelativeVariantAgainstThePlaylist() {
        val uri = RouteRacer.firstVariant(master, "http://192.168.9.115:1905/608807420")
        assertEquals("http://192.168.9.115:1905/01.m3u8?msisdn=abc&ProgramID=608807420", uri)
    }

    @Test fun plainMediaPlaylistHasNoVariant() {
        assertNull(RouteRacer.firstVariant("#EXTM3U\n#EXTINF:4.0,\nseg1.ts\n", "http://h/a.m3u8"))
    }

    @Test fun keepsAbsoluteVariantUrls() {
        val uri = RouteRacer.firstVariant(master, "https://cdn.example.com/live/playlist.m3u8")
        assertEquals("https://cdn.example.com/live/01.m3u8?msisdn=abc&ProgramID=608807420", uri)
    }

    @Test fun skipsDirectivesBetweenTheTagAndTheUri() {
        val withKeys = """
            #EXTM3U
            #EXT-X-STREAM-INF:BANDWIDTH=800000
            #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="aac"
            aac/index.m3u8
            #EXT-X-STREAM-INF:BANDWIDTH=2000000
            hd/index.m3u8
        """.trimIndent()
        assertEquals("http://h/aac/index.m3u8", RouteRacer.firstVariant(withKeys, "http://h/live.m3u8"))
    }
}