package com.nexttv

import com.nexttv.core.tv.stallRatioPct
import org.junit.Assert.assertEquals
import org.junit.Test

class PlaybackMetricsTest {
 @Test fun noFrameYetReportsUnknown() {
  assertEquals(-1.0, stallRatioPct(stalledMs = 13_800, sinceFirstFrameMs = 0), 0.0001)
 }

 @Test fun thirteenSecondsInATwentySecondWindowIsMostOfIt() {
  assertEquals(69.0, stallRatioPct(stalledMs = 13_800, sinceFirstFrameMs = 20_000), 0.0001)
 }

 @Test fun sameStallIsMinorAfterTenMinutes() {
  assertEquals(2.3, stallRatioPct(stalledMs = 13_800, sinceFirstFrameMs = 600_000), 0.0001)
 }

 @Test fun cleanPlaybackIsZero() {
  assertEquals(0.0, stallRatioPct(stalledMs = 0, sinceFirstFrameMs = 120_000), 0.0001)
 }

 // A stale counter must never print above 100%.
 @Test fun ratioIsClamped() {
  assertEquals(100.0, stallRatioPct(stalledMs = 30_000, sinceFirstFrameMs = 10_000), 0.0001)
 }
}
