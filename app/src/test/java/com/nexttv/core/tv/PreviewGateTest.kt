package com.nexttv.core.tv
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

class PreviewGateTest {
 @Before fun reset(){ PreviewGate.reset() }

 @Test fun quietWindowAfterTuneBlocksEveryPreview(){
  PreviewGate.onTune(now = 10_000L)
  assertFalse(PreviewGate.acquire("a", now = 10_500L))
  assertFalse(PreviewGate.acquire("a", now = 15_900L))
 }
 @Test fun previewsResumeAfterQuietWindow(){
  PreviewGate.onTune(now = 10_000L)
  assertTrue(PreviewGate.acquire("a", now = 16_000L))
 }
 @Test fun onlyTwoChannelsPerWindow(){
  PreviewGate.onTune(now = 0L)
  assertTrue(PreviewGate.acquire("a", now = 7_000L))
  assertTrue(PreviewGate.acquire("b", now = 7_100L))
  assertFalse(PreviewGate.acquire("c", now = 7_200L))
 }
 @Test fun sameChannelDoesNotSpendTwice(){
  PreviewGate.onTune(now = 0L)
  assertTrue(PreviewGate.acquire("a", now = 7_000L))
  assertTrue(PreviewGate.acquire("a", now = 7_100L))
  assertTrue(PreviewGate.acquire("b", now = 7_200L))
  assertEquals(0, PreviewGate.skipped)
 }
 @Test fun windowSlidesSoPreviewRecovers(){
  PreviewGate.onTune(now = 0L)
  assertTrue(PreviewGate.acquire("a", now = 7_000L))
  assertTrue(PreviewGate.acquire("b", now = 7_000L))
  assertFalse(PreviewGate.acquire("c", now = 7_000L))
  assertTrue(PreviewGate.acquire("c", now = 16_100L))
 }
 @Test fun tuneClearsTheWindow(){
  PreviewGate.onTune(now = 0L)
  assertTrue(PreviewGate.acquire("a", now = 7_000L))
  PreviewGate.onTune(now = 7_500L)
  assertFalse(PreviewGate.acquire("b", now = 8_000L))
  assertTrue(PreviewGate.acquire("b", now = 13_600L))
 }
}