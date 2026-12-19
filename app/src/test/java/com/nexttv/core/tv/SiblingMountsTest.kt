package com.nexttv.core.tv

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 兄弟挂载的判定只认地址形状，换一份订阅源也照样成立。
 *
 * 真实场景：一份源里同一路内容可能挂在 `/relay/a.m3u8`、`/proxy/a.m3u8` 两个目录下；
 * 也可能像 1905 网关那样，另一个出口根本没写进源里（`/ysp-cast/cast/a.m3u8`）。
 * 前者靠「源里自己出现过」发现，后者靠 [SiblingMounts] 的种子，两者都不写死频道名。
 */
class SiblingMountsTest {
    @After fun reset() {
        SiblingMounts.seedsEnabled = true
        SiblingMounts.reset()
    }

    @Test fun sourceItselfCanShowTheSiblingMount() {
        SiblingMounts.learn("http://gw.test/relay/a.m3u8")
        SiblingMounts.learn("http://gw.test/proxy/a.m3u8")
        // 源里写明的兄弟排第一，兜底种子排最后：先试已知的，别多打请求。
        assertEquals(
            listOf("http://gw.test/proxy/a.m3u8", "http://gw.test/ysp-cast/cast/a.m3u8"),
            SiblingMounts.siblings("http://gw.test/relay/a.m3u8")
        )
        // 反过来也成立：兄弟关系是对称的，而 `/proxy/` 不触发种子。
        assertEquals(listOf("http://gw.test/relay/a.m3u8"), SiblingMounts.siblings("http://gw.test/proxy/a.m3u8"))
    }

    @Test fun unlistedMountIsFoundByShape() {
        SiblingMounts.learn("http://gw.test/relay/b.m3u8")
        assertEquals(listOf("http://gw.test/ysp-cast/cast/b.m3u8"), SiblingMounts.siblings("http://gw.test/relay/b.m3u8"))
        assertTrue(SiblingMounts.isSibling("http://gw.test/ysp-cast/cast/b.m3u8"))
        assertFalse(SiblingMounts.isSibling("http://gw.test/relay/b.m3u8"))
    }

    @Test fun differentHostsAreNeverMixed() {
        SiblingMounts.learn("http://a.test/relay/x.m3u8")
        SiblingMounts.learn("http://b.test/proxy/x.m3u8")
        val got = SiblingMounts.siblings("http://a.test/relay/x.m3u8")
        assertFalse(got.any { it.contains("b.test") })
    }

    @Test fun unknownHostGetsNoGuess() {
        // 没导入过的主机不猜，宁可只报「线路不可用」。
        assertTrue(SiblingMounts.siblings("http://never-seen.test/relay/x.m3u8").isEmpty())
        assertFalse(SiblingMounts.isSibling("http://never-seen.test/ysp-cast/cast/x.m3u8"))
    }

    @Test fun nonRelayDirectoriesDoNotTriggerTheSeed() {
        SiblingMounts.learn("http://gw.test/proxy/c.m3u8")
        assertTrue(SiblingMounts.siblings("http://gw.test/proxy/c.m3u8").isEmpty())
    }

    @Test fun queryAndPortAreStrippedFromTheStemButKeptInTheAddress() {
        SiblingMounts.learn("https://gw.test:8443/relay/d.m3u8?token=1")
        assertEquals(listOf("https://gw.test:8443/ysp-cast/cast/d.m3u8"), SiblingMounts.siblings("https://gw.test:8443/relay/d.m3u8?token=1"))
    }

    @Test fun bareFileNameAtHostRootIsHandled() {
        SiblingMounts.learn("http://gw.test/relay/e.m3u8")
        assertEquals(listOf("http://gw.test/ysp-cast/cast/e.m3u8"), SiblingMounts.siblings("http://gw.test/relay/e.m3u8"))
    }

    // 这一条是「不靠任何人工登记」的关键：主机自己的 4K 主清单里写着 /ysp-cast/cast/，
    // 学到之后，别的频道（完全不同的文件名）也能推出那个出口。
    @Test fun playlistBodyTeachesMountsForOtherChannels() {
        SiblingMounts.seedsEnabled = false
        SiblingMounts.learn("http://gw.test/relay/ysp-cctv164k.m3u8")
        SiblingMounts.learnPlaylist(
            "http://gw.test/relay/ysp-cctv164k.m3u8",
            "#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=40000000\n/ysp-cast/cast/ysp-cctv164k.m3u8\n",
        )
        assertEquals(
            listOf("http://gw.test/ysp-cast/cast/ysp-cctv16.m3u8"),
            SiblingMounts.siblings("http://gw.test/relay/ysp-cctv16.m3u8"),
        )
        SiblingMounts.seedsEnabled = true
    }

    @Test fun playlistLearningIgnoresOtherHostsAndSubdirectories() {
        SiblingMounts.seedsEnabled = false
        SiblingMounts.learn("http://gw.test/relay/a.m3u8")
        SiblingMounts.learnPlaylist(
            "http://gw.test/relay/a.m3u8",
            "#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=1\nhttp://other.test/cdn/a.m3u8\n1080p/index.m3u8\nhttp://gw.test/edge2/a.m3u8\n",
        )
        // 外站不算，相对子目录也不算，同主机的另一个出口算。
        assertEquals(listOf("http://gw.test/edge2/b.m3u8"), SiblingMounts.siblings("http://gw.test/relay/b.m3u8"))
        SiblingMounts.seedsEnabled = true
    }

    @Test fun mediaPlaylistSegmentsAreNotMounts() {
        // 媒体清单里一行一个分片：那是切片仓，不是出口。
        SiblingMounts.seedsEnabled = false
        SiblingMounts.learn("http://gw.test/relay/a.m3u8")
        SiblingMounts.learnPlaylist(
            "http://gw.test/relay/a.m3u8",
            "#EXTM3U\n#EXT-X-TARGETDURATION:4\n#EXTINF:4.0,\n/seg/media/fd6bfb09\n#EXTINF:4.0,\n/seg/media/26e7b211\n",
        )
        assertTrue(SiblingMounts.siblings("http://gw.test/relay/b.m3u8").isEmpty())
        SiblingMounts.seedsEnabled = true
    }

    @Test fun nonPlaylistBodyTeachesNothing() {
        SiblingMounts.seedsEnabled = false
        SiblingMounts.learn("http://gw.test/relay/a.m3u8")
        SiblingMounts.learnPlaylist("http://gw.test/relay/a.m3u8", "CCTV1综合链接请求失败：主、备用 CDN 均不可用")
        assertTrue(SiblingMounts.siblings("http://gw.test/relay/b.m3u8").isEmpty())
        SiblingMounts.seedsEnabled = true
    }

    @Test fun nonHttpSchemesAreIgnored() {
        SiblingMounts.learn("rtmp://gw.test/relay/f.m3u8")
        assertTrue(SiblingMounts.siblings("rtmp://gw.test/relay/f.m3u8").isEmpty())
    }
}