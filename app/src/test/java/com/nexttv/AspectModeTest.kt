package com.nexttv

import com.nexttv.core.tv.ASPECT_2_35
import com.nexttv.core.tv.ASPECT_4_3
import com.nexttv.core.tv.ASPECT_16_9
import com.nexttv.core.tv.ASPECT_CROP
import com.nexttv.core.tv.ASPECT_FILL
import com.nexttv.core.tv.ASPECT_ORIGINAL
import com.nexttv.core.tv.playbackFrameAspect
import org.junit.Assert.assertEquals
import org.junit.Test

class AspectModeTest {
 @Test fun originalUsesSourceFrame(){
  assertEquals(4f/3f,playbackFrameAspect(ASPECT_ORIGINAL,4f/3f),0.0001f)
  assertEquals(16f/9f,playbackFrameAspect(ASPECT_ORIGINAL,16f/9f),0.0001f)
 }

 @Test fun originalFallsBackToScreenUntilSizeIsKnown(){
  assertEquals(0f,playbackFrameAspect(ASPECT_ORIGINAL,0f),0.0001f)
 }

 @Test fun fillAndCropUseScreenFrame(){
  assertEquals(0f,playbackFrameAspect(ASPECT_FILL,4f/3f),0.0001f)
  assertEquals(0f,playbackFrameAspect(ASPECT_CROP,4f/3f),0.0001f)
 }

 @Test fun fixedFramesIgnoreSourceAspect(){
  assertEquals(4f/3f,playbackFrameAspect(ASPECT_4_3,16f/9f),0.0001f)
  assertEquals(16f/9f,playbackFrameAspect(ASPECT_16_9,4f/3f),0.0001f)
  assertEquals(2.35f,playbackFrameAspect(ASPECT_2_35,16f/9f),0.0001f)
 }
}
