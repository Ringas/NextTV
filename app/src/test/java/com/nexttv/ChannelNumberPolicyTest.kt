// SPDX-License-Identifier: GPL-3.0-only
package com.nexttv

import com.nexttv.core.data.Channel
import com.nexttv.core.data.ChannelNumberPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ChannelNumberPolicyTest {
    private fun channel(id: String, number: Int) =
        Channel(id, "name-$id", "", "", "央视", "http://x/$id", "s", number = number)

    private val lineup = listOf(channel("a", 15), channel("b", 29), channel("c", 41))

    @Test fun anExistingNumberLandsOnThatChannel() {
        assertEquals("b", ChannelNumberPolicy.resolve(29, lineup)?.id)
    }

    @Test fun aMissingNumberLandsOnTheNearestChannel() {
        // 18 is a gap between 15 and 29 (a hidden channel left it unused).
        assertEquals("a", ChannelNumberPolicy.resolve(18, lineup)?.id)
        assertEquals("b", ChannelNumberPolicy.resolve(34, lineup)?.id)
    }

    @Test fun tiesGoToTheLowerNumber() {
        // 22 is exactly between 15 and 29, so the jump stays predictable.
        assertEquals("a", ChannelNumberPolicy.resolve(22, lineup)?.id)
    }

    @Test fun numbersBelowAndAboveTheLineupClampToTheEnds() {
        assertEquals("a", ChannelNumberPolicy.resolve(1, lineup)?.id)
        assertEquals("c", ChannelNumberPolicy.resolve(300, lineup)?.id)
    }

    @Test fun zeroAndEmptyLineupResolveToNothing() {
        assertNull(ChannelNumberPolicy.resolve(0, lineup))
        assertNull(ChannelNumberPolicy.resolve(15, emptyList()))
    }
}
