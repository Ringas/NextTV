package com.nexttv.core.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** First-install defaults must never leak into an existing install. */
class LegacyDefaultWritesTest {

    @Test
    fun cleanInstallKeepsTheNewDefaults() {
        assertNull(legacyDefaultWrites(upgraded = false, hasHide = false, hasMerge = false, crossSource = false))
    }

    @Test
    fun upgradeWithoutStoredSwitchesKeepsHidingOffAndMergeOff() {
        val writes = legacyDefaultWrites(upgraded = true, hasHide = false, hasMerge = false, crossSource = false)
        assertEquals(false, writes?.hideUnavailableRoutes)
        assertEquals("off", writes?.mergeSimilarMode)
    }

    @Test
    fun upgradeWithLegacyCrossSourceKeepsStandardMerge() {
        // "" used to resolve to STANDARD through this legacy switch; the upgrade
        // must pin that resolved value instead of falling back to the new default.
        val writes = legacyDefaultWrites(upgraded = true, hasHide = false, hasMerge = false, crossSource = true)
        assertEquals("standard", writes?.mergeSimilarMode)
    }

    @Test
    fun upgradeNeverOverridesASwitchTheUserAlreadyTouched() {
        val writes = legacyDefaultWrites(upgraded = true, hasHide = true, hasMerge = true, crossSource = true)
        assertNull(writes?.hideUnavailableRoutes)
        assertNull(writes?.mergeSimilarMode)
    }
}
