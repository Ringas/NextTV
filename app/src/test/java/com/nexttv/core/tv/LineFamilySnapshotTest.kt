// SPDX-License-Identifier: GPL-3.0-only
package com.nexttv.core.tv

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import com.nexttv.core.data.RouteTopology

/** 硬证据（终点、出画）能跨重启带走：存下来再灌回去，结论要一模一样。 */
class LineFamilySnapshotTest {
    private val routes = listOf(
        "http://gw.example:1905/relay/1.m3u8",
        "http://gw.example:1905/relay/2.m3u8",
        "http://cdn.example:8080/live/ch1/index.m3u8",
    )

    @After
    fun tearDown() {
        LineFamily.reset(); FamilyCooldown.reset(); RouteTopology.reset()
    }

    @Test
    fun learnedAndSplitSurviveRestore() {
        RouteTopology.reindex(routes)
        LineFamily.reset(); FamilyCooldown.reset()

        LineFamily.noteResolved(routes[0], "http://migu.example/live/x.m3u8")
        FamilyCooldown.mute(LineFamily.of(routes[1]), 30_000)
        assertTrue(LineFamily.notePlayed(routes[1]))

        val snap = LineFamily.snapshot()
        assertEquals(1, snap.upstream.size)
        assertEquals(1, snap.split.size)

        // 模拟进程重启：内存清空，再从快照恢复。
        LineFamily.reset(); FamilyCooldown.reset(); RouteTopology.reindex(routes)
        LineFamily.restore(snap.upstream, snap.split)

        assertEquals("up:migu.example", LineFamily.of(routes[0]))
        assertTrue("拆过的前缀恢复后仍按拆开的算", LineFamily.of(routes[1]).startsWith("sp:"))

        // 恢复出来的 「已学到终点」 仍然阻止它被出画反证覆盖。
        FamilyCooldown.mute("st:192.168.9.115:1905/relay", 30_000)
        assertFalse(LineFamily.notePlayed(routes[0]))
        FamilyCooldown.reset()
    }
}
