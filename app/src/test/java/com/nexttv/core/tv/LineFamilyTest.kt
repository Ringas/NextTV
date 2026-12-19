// SPDX-License-Identifier: GPL-3.0-only
package com.nexttv.core.tv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LineFamilyTest {
    private var now = 1_000L

    @Test
    fun relayAndNumericAndProxyAreDifferentFamilies() {
        val relay = LineFamily.of("http://192.168.9.115:1905/relay/ysp-cctv1.m3u8")
        val numeric = LineFamily.of("http://192.168.9.115:1905/608807420")
        val proxy = LineFamily.of("http://192.168.9.115:1905/proxy/weishi.m3u8")
        assertEquals(LineFamily.RELAY, relay)
        assertEquals(LineFamily.NUMERIC, numeric)
        assertEquals(LineFamily.PROXY, proxy)
        assertTrue(setOf(relay, numeric, proxy).size == 3)
    }

    @Test
    fun directThirdPartyHostKeepsItsOwnFamily() {
        val a = LineFamily.of("https://live-dtocnc-cdn.ysp.cc/live/a.m3u8")
        val b = LineFamily.of("https://LIVE-DTOCNC-CDN.ysp.cc/live/b.m3u8")
        assertEquals(a, b)
        assertTrue(a.startsWith("live-dtocnc-cdn.ysp.cc"))
    }

    @Test
    fun sameGatewayHostWithDifferentNamedPathsAreDifferentFamilies() {
        // 1905 网关里这些名字路径各走各的上游，不能因为 host 相同就连坐。
        val hn = LineFamily.of("http://192.168.9.115:1905/hnntv-13")
        val feng = LineFamily.of("http://192.168.9.115:1905/fengshows-info.flv")
        val iqilu = LineFamily.of("http://192.168.9.115:1905/iqilu-sdtv")
        assertEquals(3, setOf(hn, feng, iqilu).size)
        assertTrue(hn.endsWith("/hnntv-13"))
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
        family.mute(LineFamily.RELAY, ms!!)
        assertTrue(family.cooling(LineFamily.RELAY))
        assertFalse(family.cooling(LineFamily.NUMERIC))
        assertEquals(17_000L, family.remainingMs(LineFamily.RELAY))
        now += 17_000L
        assertFalse(family.cooling(LineFamily.RELAY))
    }

    @Test
    fun deadCdnMessageYieldsFixedCooldown() {
        val body = "CCTV2财经链接请求失败：主、备用 CDN 均不可用（live-dtocnc-cdn.ysp.cc / hlsliveali-cdn.ysp.cctv）"
        assertEquals(15_000L, GatewayCooldown.upstreamCooldownMs(body))
    }

    @Test
    fun throttledBodyIsNotTreatedAsFamilyCooldown() {
        // 网关自身限流走全局冷却，不能顺带把整族停掉。
        val body = "当前请求疑似播放器批量探测，已暂停解析，请稍后再试"
        assertTrue(GatewayCooldown.isThrottleBody(body))
        assertNull(GatewayCooldown.upstreamCooldownMs(body))
    }

    @Test
    fun cooldownIsClampedToSaneRange() {
        assertEquals(3_000L, GatewayCooldown.upstreamCooldownMs("冷却中，1 秒后再试"))
        assertEquals(60_000L, GatewayCooldown.upstreamCooldownMs("冷却中，9999 秒后再试"))
    }
}