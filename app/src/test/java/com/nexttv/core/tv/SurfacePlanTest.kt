package com.nexttv.core.tv
import org.junit.Assert.*
import org.junit.Test
class SurfacePlanTest {
 @Test fun withoutRetainedFrameEverythingIsDropped(){
  val p = surfacePlan(keepFrame = true, currentActiveIndex = 1, hadFrame = false)
  assertEquals(0, p.activeIndex); assertEquals(-1, p.previousIndex); assertFalse(p.hideUntilFrame); assertTrue(p.detachAll)
 }
 @Test fun retainSessionHandsOverToTheOtherLayer(){
  val p = surfacePlan(keepFrame = true, currentActiveIndex = 0, hadFrame = true)
  assertEquals(1, p.activeIndex); assertEquals(0, p.previousIndex); assertTrue(p.hideUntilFrame); assertFalse(p.detachAll)
 }
 @Test fun secondRetainReturnsToLayerZero(){
  val p = surfacePlan(keepFrame = true, currentActiveIndex = 1, hadFrame = true)
  assertEquals(0, p.activeIndex); assertEquals(1, p.previousIndex)
 }
 @Test fun keepFrameOffAlwaysUsesLayerZeroAndDetachesAll(){
  val p = surfacePlan(keepFrame = false, currentActiveIndex = 1, hadFrame = true)
  assertEquals(0, p.activeIndex); assertEquals(-1, p.previousIndex); assertTrue(p.detachAll)
 }
 @Test fun staleIndexIsNormalised(){
  assertEquals(0, surfacePlan(false, 7, false).activeIndex)
  // Any index other than 1 counts as layer 0, so a retain hand-off goes to 1.
  val p = surfacePlan(true, -3, true)
  assertEquals(1, p.activeIndex); assertEquals(0, p.previousIndex)
 }
 // A failed or still-pending tune clears the first-frame flag but leaves the
 // previous channel on screen. That picture must keep the hand-off alive instead
 // of being released into a black frame on the next zap.
 @Test fun failedTuneStillKeepsTheVisiblePreviousLayer(){
  val p = surfacePlan(keepFrame = true, currentActiveIndex = 1, hadFrame = false, retainedLayerIndex = 0)
  assertEquals(1, p.activeIndex); assertEquals(0, p.previousIndex); assertFalse(p.detachAll)
 }
 @Test fun pendingTuneOnTheOtherLayerHandsOverFromLayerOne(){
  val p = surfacePlan(keepFrame = true, currentActiveIndex = 0, hadFrame = false, retainedLayerIndex = 1)
  assertEquals(0, p.activeIndex); assertEquals(1, p.previousIndex); assertFalse(p.detachAll)
 }
 @Test fun noVisibleLayerStillDetachesEverything(){
  val p = surfacePlan(keepFrame = true, currentActiveIndex = 1, hadFrame = false, retainedLayerIndex = -1)
  assertTrue(p.detachAll); assertEquals(0, p.activeIndex); assertEquals(-1, p.previousIndex)
 }
 @Test fun keepFrameOffIgnoresTheRetainedLayer(){
  val p = surfacePlan(keepFrame = false, currentActiveIndex = 1, hadFrame = false, retainedLayerIndex = 0)
  assertTrue(p.detachAll); assertEquals(0, p.activeIndex)
 }
}
