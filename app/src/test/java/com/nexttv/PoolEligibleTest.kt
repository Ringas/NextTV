// SPDX-License-Identifier: GPL-3.0-only
package com.nexttv

import com.nexttv.core.tv.poolEligible
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 连接池的准入闸门。判据只有一条：**只放 https**。
 *
 * 明文台走 `192.168.9.115:1905` 网关，TCP 握手不足 1 ms，换到 OkHttp 只会多付
 * 拦截器与请求构建开销（手机 A/B 实测 ff 中位 949 → 1509 ms）。所以这些 URL
 * 必须留在 DefaultHttpDataSource 上，行为与改造前完全一致。
 */
class PoolEligibleTest {

    @Test
    fun httpsIsEligible() {
        assertTrue(poolEligible("https://cdn6.cc.cd/163189/tvbxh"))
        assertTrue(poolEligible("https://english-livebkali.cgtn.com/live/encgtn_0.m3u8"))
    }

    @Test
    fun plainHttpGatewayNeverGoesToPool() {
        assertFalse(poolEligible("http://192.168.9.115:1905/624878271"))
        assertFalse(poolEligible("http://192.168.9.115:1905/proxy/hkstv-live.m3u8"))
        assertFalse(poolEligible("http://english-livetx.cgtn.com/hls/yypdyyctzb_hd.m3u8"))
    }

    @Test
    fun schemeCaseDoesNotMatter() {
        assertTrue(poolEligible("HTTPS://cdn6.cc.cd/163189/tvbxh"))
    }

    @Test
    fun nonHttpSchemesAreRejected() {
        assertFalse(poolEligible("rtmp://example.com/live"))
        assertFalse(poolEligible("udp://239.0.0.1:1234"))
        assertFalse(poolEligible("file:///sdcard/a.m3u8"))
        assertFalse(poolEligible(""))
    }

    @Test
    fun unparseableHttpsStaysOnLegacyStack() {
        // 解析不出 host 的地址一律留在原实现上：宁可放弃复用，也不能让台播不出来。
        // 注意方括号占位符不在此列——HttpUrl 会把它们百分号编码后照常接受。
        assertFalse(poolEligible("https://"))
        assertFalse(poolEligible("https://example.com:99999999/a.m3u8"))
    }
}