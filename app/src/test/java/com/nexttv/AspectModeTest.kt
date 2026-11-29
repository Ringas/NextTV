package com.nexttv

import com.nexttv.core.tv.ASPECT_MODE_AUTO
import com.nexttv.core.tv.resolveAspectMode
import org.junit.Assert.assertEquals
import org.junit.Test

class AspectModeTest {
 @Test fun manualModesAreNeverReinterpreted(){
  assertEquals(0,resolveAspectMode(0,4f/3f,16f/9f))
  assertEquals(1,resolveAspectMode(1,4f/3f,16f/9f))
  assertEquals(2,resolveAspectMode(2,4f/3f,16f/9f))
 }

 @Test fun autoPicksFitForMatchingAspect(){
  assertEquals(0,resolveAspectMode(ASPECT_MODE_AUTO,16f/9f,16f/9f))
 }

 @Test fun autoPicksZoomForSmallOverflow(){
  assertEquals(1,resolveAspectMode(ASPECT_MODE_AUTO,1.85f,16f/9f))
 }

 @Test fun autoKeepsFitForLargeMismatch(){
  assertEquals(0,resolveAspectMode(ASPECT_MODE_AUTO,4f/3f,16f/9f))
  assertEquals(0,resolveAspectMode(ASPECT_MODE_AUTO,16f/9f,4f/3f))
 }

 @Test fun autoStaysFitUntilSourceSizeIsKnown(){
  assertEquals(0,resolveAspectMode(ASPECT_MODE_AUTO,0f,16f/9f))
 }
}
