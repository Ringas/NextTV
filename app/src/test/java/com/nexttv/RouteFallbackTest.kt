package com.nexttv

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * CCTV16 那一类「网关 200 + 非清单正文」的回归用例。
 *
 * 真实故障（04:26）：`/relay/ysp-cctv16.m3u8` 回 `200 + application/json`，
 * 正文是中文 403 告警，旧 [streamMime] 因为后缀先判成 HLS，探针形同虚设，
 * 播放器撞了两次 `Input does not start with #EXTM3U`，最后被判两条线全坏跳台。
 */
class RouteFallbackTest {
    private val relay = "http://192.168.9.115:1905/relay/ysp-cctv16.m3u8"
    private val cast = "http://192.168.9.115:1905/ysp-cast/cast/ysp-cctv16.m3u8"

    @Before fun warm() {
        com.nexttv.core.tv.SiblingMounts.reset()
        com.nexttv.SiblingFallback.reset()
        // 订阅源里出现的目录，导入时就是这样逐条喂进 SiblingMounts 的。
        com.nexttv.core.tv.SiblingMounts.learn(relay)
        com.nexttv.core.tv.SiblingMounts.learn("http://192.168.9.115:1905/proxy/jstv-670.m3u8")
    }

    @After fun cool() {
        com.nexttv.core.tv.SiblingMounts.reset()
        com.nexttv.SiblingFallback.reset()
    }

    @Test fun relayFindsSiblingMount() {
        assertEquals(listOf(cast), com.nexttv.core.tv.SiblingMounts.siblings(relay))
        assertTrue(SiblingFallback.isSibling(cast))
        assertFalse(SiblingFallback.isSibling(relay))
        // 兄弟关系是对称的：站在兄弟出口上看，源里的目录同样是它的兄弟候选
        // （但那条线已经判死，调用方不会再用它）。
        assertEquals(listOf(relay), com.nexttv.core.tv.SiblingMounts.siblings(cast))
    }

    @Test fun siblingStaysAvailableAcrossRepeatedTunes() {
        val id = "test-reuse"
        assertEquals(cast, SiblingFallback.take(id, relay))
        // 旧实现：take 一旦发出地址就锁 30 秒，这里第二次会拿到 null，
        // 于是「出画后立刻再切回来」只能退回 relay 再死一次。
        assertEquals(cast, SiblingFallback.take(id, relay))
    }

    @Test fun rememberedSiblingIsPreferredOverDerived() {
        val id = "test-remember"
        val other = "http://192.168.9.115:1905/ysp-cast/cast/ysp-cctv16-hd.m3u8"
        SiblingFallback.remember(id, other)
        assertEquals(other, SiblingFallback.take(id, relay))
    }

    @Test fun rememberIgnoresPrimaryUrl() {
        val id = "test-remember-relay"
        SiblingFallback.remember(id, relay)
        assertEquals(cast, SiblingFallback.take(id, relay))
    }

    @Test fun cooldownOnlyAfterSiblingAlsoFails() {
        val id = "test-fail"
        assertEquals(cast, SiblingFallback.take(id, relay))
        SiblingFallback.markFailed(id)
        assertNull(SiblingFallback.take(id, relay))
    }

    @Test fun errorBodyBeatsPlaylistSuffix() {
        val json = """{"code":500,"msg":"CCTV16 奥林匹克 失败：主源、备源 CDN 均不可用"}"""
        assertNull(streamMime(relay, "application/json;charset=UTF-8", json))
        assertNull(streamMime(relay, "text/html;charset=UTF-8", "<!doctype html><html>403</html>"))
        assertNull(streamMime(relay, "", "CCTV16奥林匹克 失败：主源、备源 CDN 均不可用，30 秒后重试"))
    }

    @Test fun realPlaylistBodyIsStillHls() {
        assertEquals(HLS_MIME, streamMime(relay, "application/json;charset=UTF-8", "#EXTM3U\n#EXT-X-VERSION:3\n"))
    }

    @Test fun suffixStillDecidesWhenNoBodyWasRead() {
        assertEquals(HLS_MIME, streamMime(relay, ""))
        assertEquals(HLS_MIME, streamMime("https://example.test/live", "application/x-mpegurl"))
        assertNull(streamMime("http://host/live.ts", "video/mp2t"))
    }

    @Test fun binaryPrefixFallsBackToSuffix() {
        // 二进制分片没有清单头，但含 NUL：不能按「错误正文」否掉。
        assertEquals(HLS_MIME, streamMime("http://host/a.m3u8", "", "G\u0000\u0003"))
        assertNull(streamMime("http://host/noext", "", "G\u0000\u0003"))
    }

    @Test fun throttleBodyIsRecognisedAsGatewayBusy() {
        val body = "央视频：短时间内连续请求了 7 个不同频道，疑似播放器批量探测，已暂停解析；停止 10 秒后重试"
        assertTrue(com.nexttv.core.tv.GatewayCooldown.isThrottleBody(body))
        assertFalse(com.nexttv.core.tv.GatewayCooldown.isThrottleBody("#EXTM3U\n#EXT-X-VERSION:3"))
        // 上游 403 的中文错误正文不是限流，不该让预热停 3 秒。
        assertFalse(com.nexttv.core.tv.GatewayCooldown.isThrottleBody("CCTV16 奥林匹克 失败：主源、备源 CDN 均不可用"))
    }

    // 内网明文地址一探只花一个局域网 RTT，换来「正文是不是清单」的确定答案；
    // 公网 https 台探一次要多付一次 TLS 握手，不划算。
    @Test fun lanHttpIsProbedButPublicHttpsIsNot() {
        assertTrue(com.nexttv.core.tv.isLanHttp("http://192.168.9.115:1905/relay/ysp-cctv16.m3u8"))
        assertTrue(com.nexttv.core.tv.isLanHttp("http://10.0.0.2/live.m3u8"))
        assertTrue(com.nexttv.core.tv.isLanHttp("http://172.16.3.4/live.m3u8"))
        assertTrue(com.nexttv.core.tv.isLanHttp("http://127.0.0.1:8787/live.m3u8"))
        assertFalse(com.nexttv.core.tv.isLanHttp("http://172.32.3.4/live.m3u8"))
        assertFalse(com.nexttv.core.tv.isLanHttp("http://example.test/live.m3u8"))
        assertFalse(com.nexttv.core.tv.isLanHttp("https://192.168.9.115/live.m3u8"))
    }
}