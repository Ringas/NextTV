package com.nexttv
import com.nexttv.core.tv.needsDualHandoff
import com.nexttv.core.tv.needsEarlyDecoderRelease
import com.nexttv.core.tv.needsTuneCard
import com.nexttv.core.tv.retainableSlot
import com.nexttv.core.tv.tuneCardTrustMs
import com.nexttv.core.tv.videoTransitionNeedsCard
import com.nexttv.core.tv.videoTransitionNeedsCover
import org.junit.Assert.*
import org.junit.Test

class VideoTransitionTest {
 @Test fun capturingMustNotBlackOutWorkingOldVideo(){assertFalse(videoTransitionNeedsCover(true,false,true,false))}
 @Test fun committedSnapshotDoesNotNeedBlackUnderlay(){assertFalse(videoTransitionNeedsCover(true,true,false,false));assertFalse(videoTransitionNeedsCover(true,true,true,true))}
 @Test fun unavailableSurfaceCanUseFallback(){assertTrue(videoTransitionNeedsCover(true,false,false,false))}
 @Test fun newFirstFrameWithoutSnapshotRevealsGradually(){assertTrue(videoTransitionNeedsCover(true,false,true,true))}
 @Test fun retentionOffCanUseRevealLayer(){assertTrue(videoTransitionNeedsCover(false,false,true,false));assertTrue(videoTransitionNeedsCover(false,false,true,true))}

 // 4K 切出实测：旧层仍在屏 + 位图已抓到，卡不能再盖上去（否则就是“4K 必现闪黑”）。
 @Test fun retainedBitmapOrWorkingOldLayerSuppressesCard(){
  assertFalse(videoTransitionNeedsCard(true,true,false))
  assertFalse(videoTransitionNeedsCard(true,false,true))
  assertFalse(videoTransitionNeedsCard(true,true,true))
 }
 @Test fun cardOnlyWhenNothingToShow(){
  assertTrue(videoTransitionNeedsCard(true,false,false))
  // 保留画面关掉时仍走原来的黑底/遮罩路径。
  assertFalse(videoTransitionNeedsCard(false,false,false))
 }

 @Test fun fourKHlgToFourKHlgForcesTuneCard(){
  // COLOR_TRANSFER_HLG = 7, ST2084 = 6 in Media3
  assertTrue(needsTuneCard(true, true, 7, 7))
  assertTrue(needsTuneCard(true, true, 7, 6))
  assertTrue(needsTuneCard(true, true, 6, 7))
  // 起播前 targetHdrHint 常为 0，仍必须立刻盖卡
  assertTrue(needsTuneCard(true, true, 7, 0))
 }

 @Test fun fourKSdrToFourKSdrDoesNotForceTuneCard(){
  assertFalse(needsTuneCard(true, true, 0, 0))
 }

 @Test fun hdOrMixedDoesNotForceTuneCard(){
  assertFalse(needsTuneCard(false, false, 7, 7))
  assertFalse(needsTuneCard(true, false, 7, 7))
  assertFalse(needsTuneCard(false, true, 7, 0))
 }

 @Test fun dualHandoffOnlyWhenFourKInvolved(){
  assertTrue(needsDualHandoff(true, false, 0, 0))
  assertTrue(needsDualHandoff(false, true, 0, 0))
  assertTrue(needsDualHandoff(true, true, 0, 0))
  assertFalse(needsDualHandoff(false, false, 7, 0))
 }

 @Test fun earlyDecoderReleaseOnlyUhdToUhd(){
  assertTrue(needsEarlyDecoderRelease(true, true))
  assertFalse(needsEarlyDecoderRelease(true, false))
  assertFalse(needsEarlyDecoderRelease(false, true))
  assertFalse(needsEarlyDecoderRelease(false, false))
 }

 @Test fun tuneCardTrustWindow(){
  assertEquals(0L, tuneCardTrustMs(false, false))
  assertEquals(0L, tuneCardTrustMs(true, true))
  assertEquals(2_000L, tuneCardTrustMs(true, false))
 }

 @Test fun retainableSlotRequiresMatchingGeneration(){
  assertEquals(0, retainableSlot(3, 3, 1))
  assertEquals(1, retainableSlot(3, 1, 3))
  assertEquals(-1, retainableSlot(3, 1, 2))
  assertEquals(-1, retainableSlot(-1, 1, 1))
 }
}
