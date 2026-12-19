// SPDX-License-Identifier: GPL-3.0-only
package com.nexttv.core.tv

import com.nexttv.core.data.RouteTopology
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * 分族的三级证据：结构 → 302 终点 → 出画反证。
 *
 * 所有期望值都由「URL 形态」和「观测到的行为」推出，没有一处写死某家上游的名字，
 * 所以换订阅源时这些用例仍然成立。
 */
class LineFamilyTest {
    private var now = 1_000L
    private val gw = "192.168.9.115:1905"

    @Before
    fun setUp() {
        RouteTopology.reset()
        LineFamily.reset()
        FamilyCooldown.reset()
    }

    @After
    fun tearDown() {
        RouteTopology.reset()
        LineFamily.reset()
        FamilyCooldown.reset()
    }

    @Test
    fun structuralFamiliesStayApartWithoutAnyUpstreamName() {
        RouteTopology.reindex(
            listOf(
                "http://$gw/relay/ysp-cctv1.m3u8",
                "http://$gw/relay/ysp-cctv2.m3u8",
                "http://$gw/proxy/chongqing-6.m3u8",
                "http://$gw/proxy/hkstv-live.m3u8",
            ),
        )
        val relay = LineFamily.of("http://$gw/relay/ysp-cctv1.m3u8")
        val proxy = LineFamily.of("http://$gw/proxy/chongqing-6.m3u8")
        assertEquals("st:$gw/relay", relay)
        assertEquals("st:$gw/proxy", proxy)
        assertNotEquals(relay, proxy)
    }

    @Test
    fun resolvedHostMergesRoutesThatOnlyDifferByPathId() {
        // 实测：54 个纯数字 id 全部 302 到同一个 miguvideo 边缘主机。结构上它们各
        // 自成一族，跟到终点之后应当并成一家。
        val a = "http://$gw/608807420"
        val b = "http://$gw/631780532"
        RouteTopology.reindex(listOf(a, b))
        assertNotEquals(LineFamily.of(a), LineFamily.of(b))
        LineFamily.noteResolved(a, "http://gslbmgsplive.miguvideo.com/migu/kailu/cctv1/index.m3u8?x=1")
        LineFamily.noteResolved(b, "http://gslbmgsplive.miguvideo.com/migu/kailu/cctv2/index.m3u8?x=2")
        assertEquals("up:gslbmgsplive.miguvideo.com", LineFamily.of(a))
        assertEquals(LineFamily.of(a), LineFamily.of(b))
    }

    @Test
    fun sameHostRedirectTeachesNothing() {
        val url = "http://$gw/relay/ysp-cctv1.m3u8"
        LineFamily.noteResolved(url, "http://$gw/relay/other.m3u8")
        assertEquals("st:$gw/relay", LineFamily.of(url))
    }

    @Test
    fun routesWithoutRedirectKeepTheirStructuralFamily() {
        val url = "http://$gw/relay/ysp-cctv1.m3u8"
        RouteTopology.reindex(listOf(url))
        LineFamily.notePlayed(url)
        assertEquals("st:$gw/relay", LineFamily.of(url))
    }

    @Test
    fun playingWhileFamilyCoolingSplitsThatPrefix() {
        RouteTopology.reindex(
            listOf(
                "http://$gw/relay/ysp-cctv1.m3u8",
                "http://$gw/relay/ysp-cctv2.m3u8",
            ),
        )
        val a = "http://$gw/relay/ysp-cctv1.m3u8"
        val b = "http://$gw/relay/ysp-cctv2.m3u8"
        FamilyCooldown.mute(LineFamily.of(a), 17_000L)
        assertTrue(LineFamily.notePlayed(a))
        assertEquals("sp:$gw/relay", LineFamily.of(a))
        // 同前缀一起拆：这本就是同一个上游，没必要一条一条学。
        assertEquals(LineFamily.of(a), LineFamily.of(b))
        // 第二次不重复记。
        assertFalse(LineFamily.notePlayed(a))
    }

    @Test
    fun noSplitWhenFamilyIsNotCooling() {
        RouteTopology.reindex(listOf("http://$gw/relay/ysp-cctv1.m3u8"))
        assertFalse(LineFamily.notePlayed("http://$gw/relay/ysp-cctv1.m3u8"))
        assertEquals("st:$gw/relay", LineFamily.of("http://$gw/relay/ysp-cctv1.m3u8"))
    }

    @Test
    fun upstreamEvidenceWinsOverSplit() {
        val url = "http://$gw/608807420"
        RouteTopology.reindex(listOf(url))
        LineFamily.noteResolved(url, "http://gslbmgsplive.miguvideo.com/a/index.m3u8")
        FamilyCooldown.mute(LineFamily.of(url), 5_000L)
        assertFalse(LineFamily.notePlayed(url))
        assertEquals("up:gslbmgsplive.miguvideo.com", LineFamily.of(url))
    }

    @Test
    fun unresolvedUrlFallsIntoOther() {
        assertEquals(LineFamily.OTHER, LineFamily.of("not a url"))
        assertEquals(LineFamily.OTHER, LineFamily.of(""))
    }

    @Test
    fun gatewayReportedCooldownMutesOnlyThatFamily() {
        val family = FamilyCooldowns { now }
        val body = "CCTV1综合链接请求失败：官方 CDN 刚回 403（疑似限流），冷却中，17 秒后再向官方请求"
        val ms = GatewayCooldown.upstreamCooldownMs(body)
        assertEquals(17_000L, ms)
        family.mute("gw/relay", ms!!)
        assertTrue(family.cooling("gw/relay"))
        assertFalse(family.cooling("gw/proxy"))
        assertEquals(17_000L, family.remainingMs("gw/relay"))
        now += 17_000L
        assertFalse(family.cooling("gw/relay"))
    }

    @Test
    fun deadCdnMessageYieldsFixedCooldown() {
        val body = "CCTV2财经链接请求失败：主、备用 CDN 均不可用（live-dtocnc-cdn.ysp.cc / hlsliveali-cdn.ysp.cctv）"
        assertEquals(15_000L, GatewayCooldown.upstreamCooldownMs(body))
    }

    @Test
    fun unknownWordingStillCoolsTheFamily() {
        // 换一份订阅源，没人保证它还写中文、还写「冷却中」。正文确实不是播放列表，
        // 就按「短文本告警 = 上游明确拒绝」冷却这一族，不认具体措辞。
        assertEquals(15_000L, GatewayCooldown.upstreamCooldownMs("502 Bad Gateway"))
        // 整页 HTML 多半是网关自己的错误皮肤，按更保守（更短）的值处理。
        assertEquals(8_000L, GatewayCooldown.upstreamCooldownMs("<html><body>Forbidden</body></html>"))
        assertNull(GatewayCooldown.upstreamCooldownMs("   "))
    }

    @Test
    fun throttleIsDetectedByBehaviourNotByWording() {
        // 换源之后没人保证正文还是这句话：中文措辞不再参与判定。
        val body = "当前请求疑似播放器批量探测，已暂停解析，请稍后再试"
        assertFalse(GatewayCooldown.isThrottleBody(body))
        // 行为判据：短时间内被拒了三条**不同**地址，就是我们撞了网关额度。
        GatewayCooldown.reset()
        assertFalse(GatewayCooldown.noteRejection("http://a.test/1"))
        assertFalse(GatewayCooldown.noteRejection("http://a.test/1"))
        assertFalse(GatewayCooldown.noteRejection("http://a.test/2"))
        assertTrue(GatewayCooldown.noteRejection("http://a.test/3"))
        // 判过之后清零，别让一次批量把后面几十秒都按下去。
        assertFalse(GatewayCooldown.noteRejection("http://a.test/4"))
        GatewayCooldown.reset()
    }

    @Test
    fun englishThrottleWordingIsRecognised() {
        assertTrue(GatewayCooldown.isThrottleBody("429 Too Many Requests"))
        assertTrue(GatewayCooldown.isThrottleBody("slow down please"))
    }

    @Test
    fun cooldownIsClampedToSaneRange() {
        assertEquals(3_000L, GatewayCooldown.upstreamCooldownMs("冷却中，1 秒后再试"))
        assertEquals(60_000L, GatewayCooldown.upstreamCooldownMs("冷却中，9999 秒后再试"))
    }
}