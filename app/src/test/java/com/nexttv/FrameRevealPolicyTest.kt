package com.nexttv
import com.nexttv.core.tv.FrameRevealPolicy
import org.junit.Assert.*
import org.junit.Test
class FrameRevealPolicyTest {
 @Test fun slowColdStartIsNotTreatedAsLostCallback(){
  assertFalse(FrameRevealPolicy.revealWithoutCallback(2_000L,true,1920))
  assertFalse(FrameRevealPolicy.revealWithoutCallback(3_000L,true,1920))
 }
 @Test fun readyDecoderWithoutCallbackRevealsAfterWindow(){
  assertTrue(FrameRevealPolicy.revealWithoutCallback(FrameRevealPolicy.NO_FRAME_REVEAL_MILLIS,true,1920))
  assertTrue(FrameRevealPolicy.revealWithoutCallback(5_000L,true,3840))
 }
 @Test fun notReadyOrUnknownSizeKeepsWaiting(){
  assertFalse(FrameRevealPolicy.revealWithoutCallback(9_000L,false,1920))
  assertFalse(FrameRevealPolicy.revealWithoutCallback(9_000L,true,0))
 }
}
