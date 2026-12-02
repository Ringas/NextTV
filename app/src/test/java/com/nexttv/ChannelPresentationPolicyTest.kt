// SPDX-License-Identifier: GPL-3.0-only
package com.nexttv

import com.nexttv.core.data.Channel
import com.nexttv.core.data.ChannelPresentationPolicy
import com.nexttv.core.data.ChannelRepository
import com.nexttv.core.data.ChannelRoute
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ChannelPresentationPolicyTest {
    private fun channel(id: String, number: Int, routes: Int, group: String = "央视"): Channel {
        val list = (0 until routes).map { index ->
            ChannelRoute(
                url = "http://test/$id/$index",
                sourceId = "s1",
                originalId = id,
            )
        }
        return Channel(
            id = id,
            name = id,
            tvgId = id,
            logo = "",
            group = group,
            url = list.first().url,
            sourceId = "s1",
            number = number,
            routes = list,
        )
    }

    @Test fun hiddenChannelsLeaveGapsInsteadOfRenumberingTheirNeighbours() {
        val a = channel("a", 10, 2)
        val b = channel("b", 37, 2)
        val deadMulti = channel("deadMulti", 60, 2)
        val deadSingle = channel("deadSingle", 90, 1)
        val result = ChannelPresentationPolicy.build(
            channels = listOf(a, b, deadMulti, deadSingle),
            hideUnavailable = true,
            isAvailable = { it.id == "a" || it.id == "b" },
        )

        assertEquals(listOf("a", "b"), result.normal.map { it.id })
        // The whole point of the stable numbering: 10 and 37 survive a health
        // probe that hides 60 and 90, instead of becoming 1 and 2.
        assertEquals(listOf(10, 37), result.normal.map { it.number })
        assertEquals(listOf("deadMulti", "deadSingle"), result.hidden.map { it.id })
        assertTrue(result.hidden.all { it.group == ChannelRepository.GROUP_HIDDEN })
        assertTrue(result.hidden.all { it.number == 0 })
    }

    @Test fun channelWithOneDeadRouteButAnotherUsableStaysNormal() {
        // Channel-level availability is "any route usable"; one dead route alone
        // must not move the whole channel into the hidden group.
        val partial = channel("partial", 7, 3)
        val result = ChannelPresentationPolicy.build(
            channels = listOf(partial),
            hideUnavailable = true,
            isAvailable = { true },
        )

        assertEquals(listOf("partial"), result.normal.map { it.id })
        assertEquals(listOf(7), result.normal.map { it.number })
        assertTrue(result.hidden.isEmpty())
    }

    @Test fun nothingHiddenKeepsSourceNumbers() {
        val result = ChannelPresentationPolicy.build(
            channels = listOf(channel("a", 3, 2), channel("b", 11, 2)),
            hideUnavailable = true,
            isAvailable = { true },
        )

        assertEquals(listOf(3, 11), result.normal.map { it.number })
        assertTrue(result.hidden.isEmpty())
    }

    @Test fun hidingDisabledKeepsTheFullLineupAndNoHiddenGroup() {
        val result = ChannelPresentationPolicy.build(
            channels = listOf(channel("a", 3, 2), channel("b", 11, 2)),
            hideUnavailable = false,
            isAvailable = { false },
        )

        assertEquals(listOf("a", "b"), result.normal.map { it.id })
        assertEquals(listOf(3, 11), result.normal.map { it.number })
        assertFalse(result.normal.isEmpty())
        assertTrue(result.hidden.isEmpty())
    }
}
