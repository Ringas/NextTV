// SPDX-License-Identifier: GPL-3.0-only
package com.nexttv.core.tv

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The lost-callback fallback must not fire while a legitimate (slow) first
 * frame is still on its way. r8's frozen screen was a real callback loss on a
 * 720P tune; 4K cold starts legitimately take 2.6–6.2 s and must never be
 * force-revealed into an unpainted layer.
 */
class FrameRevealPolicyTest {
    @Test
    fun callbackLossNeedsTimeoutReadyAndAKnownVideoSize() {
        val ready = true
        val sized = 1280
        assertFalse(FrameRevealPolicy.revealWithoutCallback(0L, ready, sized))
        assertFalse(FrameRevealPolicy.revealWithoutCallback(3_199L, ready, sized))
        assertTrue(FrameRevealPolicy.revealWithoutCallback(3_200L, ready, sized))
        assertFalse(FrameRevealPolicy.revealWithoutCallback(5_000L, false, sized))
        assertFalse(FrameRevealPolicy.revealWithoutCallback(5_000L, ready, 0))
    }

    @Test
    fun normalTuneWindowNeverTriggersTheFallback() {
        // 720P first frame is 0.2–1.1 s; the 3.2 s gate stays well clear of it.
        assertFalse(FrameRevealPolicy.revealWithoutCallback(1_100L, true, 1920))
        assertFalse(FrameRevealPolicy.revealWithoutCallback(2_600L, true, 1920))
    }
}
