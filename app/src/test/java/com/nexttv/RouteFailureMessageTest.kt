package com.nexttv

import com.nexttv.core.tv.PlaybackSession
import com.nexttv.core.tv.routeFailureMessage
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 「这个台的所有线路都暂时不可用」是终态结论，只有每条线路都走完（或已被证实
 * 不可播）才能说。其余情况一律只怪当前这一条——否则观众手动切到一条坏线路时，
 * 会被告知整台都没救，而其实别的线路正好好地在播。
 */
class RouteFailureMessageTest {
    @Test
    fun manualSwitchToABadRouteNeverClaimsTheWholeChannelIsDead() {
        assertEquals(
            PlaybackSession.MSG_ROUTE_UNAVAILABLE,
            routeFailureMessage(
                routeCount = 2, healthySibling = true, allProvenDead = false,
                allRoutesTried = false, browsing = true, searchPaused = false, reason = "x",
            ),
        )
    }

    @Test
    fun aHealthySiblingOutranksAnEverythingTriedCount() {
        // 三条都走过，但有一条中间播成功过、并没有被判死：仍然只说这一条不行。
        assertEquals(
            PlaybackSession.MSG_ROUTE_UNAVAILABLE,
            routeFailureMessage(
                routeCount = 3, healthySibling = true, allProvenDead = false,
                allRoutesTried = true, browsing = true, searchPaused = false, reason = "x",
            ),
        )
    }

    @Test
    fun everyRouteProvenDeadIsTheRealWholeChannelVerdict() {
        assertEquals(
            PlaybackSession.MSG_ALL_ROUTES_DEAD,
            routeFailureMessage(
                routeCount = 2, healthySibling = false, allProvenDead = true,
                allRoutesTried = false, browsing = false, searchPaused = false, reason = "x",
            ),
        )
    }

    @Test
    fun everyRouteActuallyTriedIsAlsoTheWholeChannelVerdict() {
        assertEquals(
            PlaybackSession.MSG_ALL_ROUTES_DEAD,
            routeFailureMessage(
                routeCount = 3, healthySibling = false, allProvenDead = false,
                allRoutesTried = true, browsing = false, searchPaused = false, reason = "x",
            ),
        )
    }

    @Test
    fun singleRouteChannelTalksAboutItsOwnSource() {
        assertEquals(
            "源暂时繁忙，请稍后重试",
            routeFailureMessage(
                routeCount = 1, healthySibling = false, allProvenDead = true,
                allRoutesTried = false, browsing = false, searchPaused = false,
                reason = "源暂时繁忙，请稍后重试",
            ),
        )
    }
}