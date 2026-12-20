// SPDX-License-Identifier: GPL-3.0-only
package com.nexttv

import com.nexttv.core.tv.orderV6First
import org.junit.Assert.assertEquals
import org.junit.Test
import java.net.InetAddress

/**
 * 403 重试用的排序：IPv6 排最前，纯 IPv4 域名保持原序。
 *
 * 现场依据见 AdaptiveDns 注释：同一个 CCTV 分片 URL，IPv4 边缘 403、IPv6 边缘 200。
 */
class V6FirstDnsTest {

    private fun addr(s: String): InetAddress = InetAddress.getByName(s)

    @Test
    fun `ipv6 first when both families exist`() {
        val v4 = addr("183.66.107.137")
        val v6 = addr("240e:930:c200:400::b8")
        assertEquals(listOf(v6, v4), orderV6First(listOf(v4, v6)))
    }

    @Test
    fun `ipv4 only keeps order`() {
        val a = addr("1.1.1.1")
        val b = addr("2.2.2.2")
        assertEquals(listOf(a, b), orderV6First(listOf(a, b)))
    }

    @Test
    fun `ipv6 only keeps order`() {
        val a = addr("240e::1")
        val b = addr("240e::2")
        assertEquals(listOf(a, b), orderV6First(listOf(a, b)))
    }

    @Test
    fun `empty stays empty`() {
        assertEquals(emptyList<InetAddress>(), orderV6First(emptyList()))
    }
}