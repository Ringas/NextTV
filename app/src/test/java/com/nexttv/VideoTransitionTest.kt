package com.nexttv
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
}

