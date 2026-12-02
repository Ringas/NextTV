package com.nexttv

import com.nexttv.core.tv.startupPhases
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class StartupPhasesTest {
 // Live HLS: READY lands after the first frame. The old math clamped this to a
 // zero frame span and the dialog printed "—" for a real 4.5 s first frame.
 @Test fun readyAfterFirstFrameStillReportsFrameSpan() {
  val phases = startupPhases(tuneStarted = 1_000, firstByteAt = 1_100, readyAt = 5_600, firstFrameAt = 5_549)
  assertEquals(4_549, phases.totalMs)
  assertEquals(100, phases.prepareMs)
  assertEquals(0, phases.packetMs)
  assertEquals(4_449, phases.frameMs)
 }

 @Test fun readyAtSameInstantAsFirstFrameIsNotAFrameSpan() {
  // Same tick is ambiguous, so it is charged to frame wait. The point of the
  // fix is that a rendered first frame never reads as "—".
  val phases = startupPhases(tuneStarted = 1_000_000, firstByteAt = 1_003_800, readyAt = 1_004_549, firstFrameAt = 1_004_549)
  assertEquals(4_549, phases.totalMs)
  assertEquals(3_800, phases.prepareMs)
  assertEquals(0, phases.packetMs)
  assertEquals(749, phases.frameMs)
 }

 @Test fun missingReadyKeepsWholeSpanAsFrameWait() {
  val phases = startupPhases(tuneStarted = 1_000, firstByteAt = 4_000, readyAt = 0, firstFrameAt = 6_000)
  assertEquals(5_000, phases.totalMs)
  assertEquals(3_000, phases.prepareMs)
  assertEquals(0, phases.packetMs)
  assertEquals(2_000, phases.frameMs)
 }

 @Test fun phasesAlwaysSumToTotal() {
  val cases = listOf(
   longArrayOf(1_000, 1_100, 5_600, 5_549),
   longArrayOf(1_000_000, 1_003_800, 1_004_549, 1_004_549),
   longArrayOf(1_000, 4_000, 0, 6_000),
   longArrayOf(1_000, 0, 0, 2_000),
   longArrayOf(1_000, 2_000, 1_500, 3_000),
   longArrayOf(0, 0, 0, 0),
  )
  for (c in cases) {
   val p = startupPhases(c[0], c[1], c[2], c[3])
   assertEquals(p.totalMs, p.prepareMs + p.packetMs + p.frameMs)
   assertTrue(p.prepareMs >= 0 && p.packetMs >= 0 && p.frameMs >= 0)
  }
 }

 @Test fun notRenderedYetReportsNothing() {
  val phases = startupPhases(tuneStarted = 1_000, firstByteAt = 1_200, readyAt = 1_300, firstFrameAt = 0)
  assertEquals(0, phases.totalMs)
  assertEquals(0, phases.prepareMs)
 }
}
