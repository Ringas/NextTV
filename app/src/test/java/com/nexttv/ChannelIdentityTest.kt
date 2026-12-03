package com.nexttv

import com.nexttv.core.data.*
import org.junit.Assert.*
import org.junit.Test

class ChannelIdentityTest {
    @Test
    fun cctvFormsCollapse() {
        assertEquals("cctv1", ChannelIdentity.canonicalTvgId("CCTV-1"))
        assertEquals("cctv1", ChannelIdentity.canonicalTvgId("cctv1.cn"))
        assertEquals("cctv5plus", ChannelIdentity.canonicalTvgId("CCTV5+"))
        assertEquals("cctv1", ChannelIdentity.canonicalName("CCTV-1 综合"))
        assertEquals("cctv8", ChannelIdentity.canonicalName("中央八套"))
    }

    @Test
    fun presentationWordsDoNotSplitChannels() {
        assertEquals(ChannelIdentity.canonicalName("湖南卫视"), ChannelIdentity.canonicalName("湖南卫视 高清"))
        assertEquals(ChannelIdentity.canonicalName("CCTV5"), ChannelIdentity.canonicalName("CCTV5 1080P"))
        assertEquals("news", ChannelIdentity.canonicalName("News（国际）"))
    }

    @Test
    fun fullWidthFoldsToAscii() {
        assertEquals(ChannelIdentity.canonicalName("CCTV1"), ChannelIdentity.canonicalName("ＣＣＴＶ１"))
    }

    @Test
    fun streamFingerprintIgnoresVolatileQueryOnly() {
        assertEquals(
            ChannelIdentity.urlFingerprint("https://a.test/live/1.m3u8?token=1&expires=99"),
            ChannelIdentity.urlFingerprint("https://A.test/live/1.m3u8?token=2&sign=x"),
        )
        assertNotEquals(
            ChannelIdentity.urlFingerprint("https://a.test/live/1.m3u8?id=1"),
            ChannelIdentity.urlFingerprint("https://a.test/live/1.m3u8?id=2"),
        )
    }

    @Test
    fun onlyRealResolutionEscapesTheNormalCard() {
        assertEquals(ResolutionClass.NORMAL, ResolutionClass.of(1920, 1080))
        assertEquals(ResolutionClass.NORMAL, ResolutionClass.of(1280, 720))
        assertEquals(ResolutionClass.UHD4K, ResolutionClass.of(3840, 2160))
        assertEquals(ResolutionClass.UHD8K, ResolutionClass.of(7680, 4320))
        assertEquals(ResolutionClass.UHD4K, ResolutionClass.hint("CCTV4K"))
        assertEquals(ResolutionClass.NORMAL, ResolutionClass.hint("CCTV1"))
    }
}
