// SPDX-License-Identifier: GPL-3.0-only
package com.nexttv.core.tv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 串行通道自测量：不认 URL 字面，只比**同一条地址**在「单独在飞」和「并发在飞」
 * 两种条件下的表现。
 */
class SerialShapeTest {

    private val prefix = "http://h:1905/proxy"
    private val a = "http://h:1905/proxy/a.m3u8"
    private val b = "http://h:1905/proxy/b.m3u8"

    private fun ok(url: String, ms: Long) = BatchProbe(url, ms, 200, true)
    private fun timedOut(url: String, ms: Long = 710) = BatchProbe(url, ms, null, false)

    @Test
    fun parallelChannelNeverLearnsSerial() {
        val shape = SerialShape()
        // 实测形状：/relay 3 并发各 375 ms，单跑也是 375 ms 量级。
        shape.observeSolo(prefix, a, 375, 0)
        shape.observeSolo(prefix, b, 380, 0)
        repeat(4) { shape.observeBatch(prefix, listOf(ok(a, 380), ok(b, 390)), 1_000L + it) }
        assertFalse(shape.isSerial(prefix, 2_000))
    }

    @Test
    fun queuedTimeoutIsEvidenceOnceTheSameUrlIsFastAlone() {
        val shape = SerialShape()
        // 单跑 460 ms（预算内），并发里撞满 700 ms 预算：排队，不是线路坏。
        // 这一批同时含「单独通」「并发不通」两个事实，一次就足以定案。
        shape.observeSolo(prefix, a, 460, 0)
        shape.observeSolo(prefix, b, 470, 0)
        shape.observeBatch(prefix, listOf(ok(a, 470), timedOut(b)), 1_000)
        assertTrue(shape.isSerial(prefix, 1_100))
    }

    @Test
    fun queuedTimeoutNeedsTheSoloBaseline() {
        val shape = SerialShape()
        // 没有底速：不知道那条地址单独跑要多久，可能是线路本身慢。
        repeat(4) { shape.observeBatch(prefix, listOf(ok(a, 470), timedOut(b)), 1_000L + it) }
        assertFalse(shape.isSerial(prefix, 2_000))
    }

    @Test
    fun deadRouteIsNotEvidence() {
        val shape = SerialShape()
        // 一条好一条死：死的那条从没单独通过，说明它本来就不通，不是排队。
        shape.observeSolo(prefix, a, 30, 0)
        repeat(4) { shape.observeBatch(prefix, listOf(ok(a, 35), timedOut(b)), 1_000L + it) }
        assertFalse(shape.isSerial(prefix, 2_000))
    }

    @Test
    fun slowerUnderConcurrencyIsEvidence() {
        val shape = SerialShape()
        shape.observeSolo(prefix, a, 210, 0)
        shape.observeSolo(prefix, b, 210, 0)
        // 并发后同一条地址变成 420 ms：正好两倍，形如排队。
        shape.observeBatch(prefix, listOf(ok(a, 420), ok(b, 430)), 1_000)
        shape.observeBatch(prefix, listOf(ok(a, 420), ok(b, 430)), 2_000)
        assertTrue(shape.isSerial(prefix, 2_100))
    }

    @Test
    fun differentUrlDoesNotBorrowTheBaseline() {
        val shape = SerialShape()
        // a 有底速，b 没有：不能拿 a 的底速给 b 的耗时作证。
        shape.observeSolo(prefix, a, 200, 0)
        repeat(4) { shape.observeBatch(prefix, listOf(ok(a, 900), ok(b, 950)), 1_000L + it) }
        // a 自己被压慢了 4.5 倍，这本身就是证据；但 b 没有底速不参与。
        assertTrue(shape.isSerial(prefix, 2_000))
    }

    @Test
    fun verdictAppliesToTheWholeDirectory() {
        val shape = SerialShape()
        shape.observeSolo(prefix, a, 210, 0)
        shape.observeSolo(prefix, b, 210, 0)
        shape.observeBatch(prefix, listOf(ok(a, 420), ok(b, 430)), 1_000)
        shape.observeBatch(prefix, listOf(ok(a, 420), ok(b, 430)), 2_000)
        assertTrue(shape.isSerial(prefix, 2_100))
        // 排队是上游那个目录的调度策略，同目录其它地址同样生效。
        assertTrue(shape.isSerial("http://h:1905/proxy", 2_100))
        assertFalse(shape.isSerial("http://h:1905/relay", 2_100))
    }

    @Test
    fun learnedVerdictExpires() {
        val shape = SerialShape(ttlMs = 600_000)
        shape.observeSolo(prefix, a, 210, 0)
        shape.observeSolo(prefix, b, 210, 0)
        shape.observeBatch(prefix, listOf(ok(a, 420), ok(b, 430)), 1_000)
        shape.observeBatch(prefix, listOf(ok(a, 420), ok(b, 430)), 1_100)
        assertTrue(shape.isSerial(prefix, 1_200))
        assertFalse(shape.isSerial(prefix, 1_100 + 600_001))
    }

    @Test
    fun fastChannelBelowFloorIsIgnored() {
        val shape = SerialShape()
        // 底速 5 ms 的通道，60 ms 也可能是建连抖动，不进入判定。
        shape.observeSolo(prefix, a, 5, 0)
        repeat(4) { shape.observeBatch(prefix, listOf(ok(a, 60), ok(b, 65)), 1_000L + it) }
        assertFalse(shape.isSerial(prefix, 2_000))
    }

    @Test
    fun verdictIsRevokedWhenTheChannelRecovers() {
        val shape = SerialShape()
        shape.observeSolo(prefix, a, 210, 0)
        shape.observeSolo(prefix, b, 210, 0)
        shape.observeBatch(prefix, listOf(ok(a, 420), ok(b, 430)), 1_000)
        shape.observeBatch(prefix, listOf(ok(a, 420), ok(b, 430)), 1_100)
        assertTrue(shape.isSerial(prefix, 1_200))
        // 上游扩容/改了实现：并发不再排队，怀疑必须撤销，否则一直白降并发。
        repeat(2) { shape.observeBatch(prefix, listOf(ok(a, 215), ok(b, 220)), 2_000L + it) }
        assertFalse(shape.isSerial(prefix, 2_100))
    }

    @Test
    fun prefixIsStructureNotVocabulary() {
        assertEquals(
            "http://192.168.9.115:1905/relay",
            prefixOf("http://192.168.9.115:1905/relay/ysp-cctv1.m3u8?token=1"),
        )
        assertEquals(
            "http://192.168.9.115:1905/ysp-cast/cast",
            prefixOf("http://192.168.9.115:1905/ysp-cast/cast/ysp-cctv1.m3u8"),
        )
        // 同一主机不同目录是两条通道，不能互相作证。
        assertFalse(
            prefixOf("http://h:1905/relay/a.m3u8") == prefixOf("http://h:1905/ysp-cast/a.m3u8"),
        )
        // 没有目录的地址归到主机根。
        assertEquals("http://h", prefixOf("http://h/673168256"))
        assertEquals("http://h", prefixOf("http://h"))
        // 默认端口、大小写、查询串不参与身份。
        assertEquals("http://example.com/a", prefixOf("HTTP://Example.COM:80/a/b.m3u8"))
        assertEquals("https://h/a", prefixOf("https://h:443/a/b.m3u8"))
        // IPv6 字面量里的冒号不能被当成端口分隔。
        assertEquals(
            "http://[2409:8087:8:21::18]:6610/a",
            prefixOf("http://[2409:8087:8:21::18]:6610/a/b.m3u8"),
        )
        assertNull(prefixOf("not a url"))
        assertNull(prefixOf("http:///a.m3u8"))
    }
}