// SPDX-License-Identifier: GPL-3.0-only
package com.nexttv

import com.nexttv.core.tv.orderByFamily
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress

/**
 * OkHttp 串行试地址，没有 Happy Eyeballs。`cdn6.cc.cd` 这类同时给出 A 与 AAAA 的
 * 域名，只要 AAAA 排在前面就会先撞 IPv6 黑洞，把 connectTimeout 整段耗完
 * （电视实测 8 秒 → 线路无响应）。排序必须保证 IPv4 在前。
 */
class Ipv4FirstDnsTest {

    private fun v4(last: Byte) = InetAddress.getByAddress(byteArrayOf(31, 13, 82, last))
    private fun v6() = InetAddress.getByAddress(
        ByteArray(16).also { it[0] = 0x2a; it[1] = 0x03.toByte() }
    )

    @Test
    fun ipv4GoesFirstWhenBothFamiliesExist() {
        val v4a = v4(33)
        val v6a = v6()
        val ordered = orderByFamily(listOf(v6a, v4a))
        assertTrue(ordered.first() is Inet4Address)
        assertEquals(v4a, ordered.first())
        assertEquals(v6a, ordered.last())
    }

    @Test
    fun ipv4OnlyStaysUntouched() {
        val list = listOf(v4(1), v4(2))
        assertEquals(list, orderByFamily(list))
    }

    @Test
    fun ipv6OnlyStaysUntouched() {
        val list = listOf(v6())
        assertEquals(list, orderByFamily(list))
    }

    @Test
    fun emptyStaysEmpty() {
        assertEquals(emptyList<InetAddress>(), orderByFamily(emptyList()))
    }

    @Test
    fun multipleIpv4KeepRelativeOrder() {
        val a = v4(1)
        val b = v4(2)
        assertEquals(listOf(b, a), orderByFamily(listOf(b, a)))
    }
}