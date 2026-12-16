package com.nexttv

import com.nexttv.core.data.*
import org.junit.Assert.*
import org.junit.Test

class ChannelIdentityTest {
    private fun key(raw: String) = ChannelIdentity.identityKey(raw)

    @Test
    fun cctvFormsCollapse() {
        assertEquals("cctv1", key("CCTV-1"))
        assertEquals("cctv1", key("cctv1.cn"))
        assertEquals("cctv5plus", key("CCTV5+"))
        assertEquals("cctv1", key("CCTV-1 综合"))
        assertEquals("cctv8", key("中央八套"))
        assertEquals("cctv1", key("中央一台"))
        assertEquals("cctv5plus", key("CCTV5+体育赛事"))
        assertEquals("cctv16", key("CCTV16奥林匹克"))
    }

    @Test
    fun presentationWordsDoNotSplitChannels() {
        assertEquals(key("湖南卫视"), key("湖南卫视 高清"))
        assertEquals(key("CCTV5"), key("CCTV5 1080P"))
        assertEquals(key("江苏卫视"), key("江苏卫视4K"))
        assertEquals(key("江苏卫视"), key("江苏卫视 超高清"))
    }

    @Test
    fun fullWidthFoldsToAscii() {
        assertEquals(key("CCTV1"), key("ＣＣＴＶ１"))
    }

    /** 4K / 8K 紧贴 CCTV 台号时是独立频道：CCTV-4K、CCTV-8K 不与 CCTV4、CCTV8 同键。 */
    @Test
    fun ultraHdCctvChannelsAreSeparateIdentities() {
        assertEquals("cctv4k", key("CCTV4K超高清"))
        assertEquals("cctv8k", key("CCTV8K超高清"))
        assertEquals(key("CCTV4K超高清"), key("CCTV-4K"))
        assertNotEquals(key("CCTV4K超高清"), key("CCTV4中文国际"))
        assertNotEquals(key("CCTV8K超高清"), key("CCTV8电视剧"))
        assertNotEquals(key("CCTV4K超高清"), key("CCTV4"))
    }

    /** 台号后面的落款是身份的一部分：CCTV4 的三个地区版本各自成台。 */
    @Test
    fun cctvVariantsKeepTheirOwnIdentity() {
        assertEquals("cctv4", key("CCTV4中文国际"))
        assertEquals("cctv4", key("CCTV4"))
        assertEquals("cctv4#欧洲", key("CCTV4欧洲"))
        assertEquals("cctv4#美洲", key("CCTV4美洲"))
        assertNotEquals(key("CCTV4欧洲"), key("CCTV4美洲"))
        assertNotEquals(key("CCTV4欧洲"), key("CCTV4中文国际"))
    }

    /** 4K 写在落款之后（同一台的画质档）不改变身份，同一台的 4K 线路仍进同一张卡。 */
    @Test
    fun qualitySuffixAfterTheVariantKeepsIdentity() {
        assertEquals(key("CCTV16奥林匹克"), key("CCTV16奥林匹克4K"))
        assertEquals(key("CCTV16奥林匹克"), key("CCTV16 超高清"))
        assertEquals("cctv16", key("CCTV16奥林匹克4K"))
    }

    /** 括号里的内容不是装饰：海外版是另一个台。 */
    @Test
    fun parenthesisedVariantIsIdentity() {
        assertEquals("news国际", key("News（国际）"))
        assertEquals("大湾区卫视海外版", key("大湾区卫视（海外版）"))
        assertNotEquals(key("大湾区卫视（海外版）"), key("大湾区卫视"))
        // 括号里只有画质词时仍然视为同一台
        assertEquals(key("湖南卫视"), key("湖南卫视（高清）"))
    }

    /** 台名带 4K 但没有同名普通台时，身份就是它自己；有同名普通台时并成一张。 */
    @Test
    fun namedUhdChannelsFollowTheirOwnIdentity() {
        assertNotEquals(key("广东4K超高清"), key("广东卫视"))
        assertEquals("苏州", key("苏州4K"))
        assertEquals(key("广东4K超高清"), key("广东4K"))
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