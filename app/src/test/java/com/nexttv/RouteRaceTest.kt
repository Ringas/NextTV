// SPDX-License-Identifier: GPL-3.0-only
package com.nexttv

import com.nexttv.core.tv.RouteRaceCache
import com.nexttv.core.tv.RouteRacer
import com.nexttv.core.tv.isGatewayBusyPreloadFailure
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import com.nexttv.net.StreamHttpStatusException

class RouteRaceTest {
    @After
    fun clean() {
        RouteRaceCache.clear()
    }

    @Test
    fun uhdNeverRacesAndHdUsesTwoProbes() {
        assertEquals(1, RouteRacer.concurrencyFor(3840, 2160))
        assertEquals(2, RouteRacer.concurrencyFor(1920, 1080))
        assertEquals(3, RouteRacer.concurrencyFor(1280, 720))
        // Unknown size before the first frame: stay conservative.
        assertEquals(2, RouteRacer.concurrencyFor(0, 0))
    }

    @Test
    fun shortRaceWindowIs700ms() {
        assertEquals(700L, RouteRacer.WINDOW_MS)
    }

    @Test
    fun preloadGatewayBusyDetects429And503Only() {
        assertTrue(isGatewayBusyPreloadFailure(StreamHttpStatusException(429)))
        assertTrue(isGatewayBusyPreloadFailure(StreamHttpStatusException(503)))
        assertFalse(isGatewayBusyPreloadFailure(StreamHttpStatusException(404)))
        assertFalse(isGatewayBusyPreloadFailure(RuntimeException("timeout")))
    }

    @Test
    fun pickIsReadBackUntilItExpires() {
        RouteRaceCache.put("cctv1", 2, now = 1_000L)
        assertEquals(2, RouteRaceCache.best("cctv1", now = 1_000L))
        assertEquals(2, RouteRaceCache.best("cctv1", now = 60_000L))
        assertNull(RouteRaceCache.best("cctv1", now = 1_000L + 180_001L))
        // Expired entries are dropped, not kept around.
        assertNull(RouteRaceCache.best("cctv1", now = 1_000L + 180_002L))
    }

    @Test
    fun muteBlocksRacingForTenMinutes() {
        RouteRaceCache.mute("cctv2", now = 5_000L)
        assertTrue(RouteRaceCache.isMuted("cctv2", now = 5_000L))
        assertTrue(RouteRaceCache.isMuted("cctv2", now = 5_000L + 599_000L))
        assertFalse(RouteRaceCache.isMuted("cctv2", now = 5_000L + 600_001L))
        assertFalse(RouteRaceCache.isMuted("cctv3", now = 5_000L))
    }

    @Test
    fun clearDropsPicksAndMutes() {
        RouteRaceCache.put("cctv4", 1, now = 0L)
        RouteRaceCache.mute("cctv4", now = 0L)
        RouteRaceCache.clear()
        assertNull(RouteRaceCache.best("cctv4", now = 0L))
        assertFalse(RouteRaceCache.isMuted("cctv4", now = 0L))
    }
}