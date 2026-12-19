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

 // ---- 额度跟着上游反馈走：被推回来就降档并静默，安静久了再慢慢加回 ----

 @Test fun throttlePausesAndCutsOneSlot(){
  assertEquals(PreviewGate.BASE_LIMIT, PreviewGate.currentLimit())
  PreviewGate.onThrottle(now = 8_000L)
  assertEquals(1, PreviewGate.currentLimit())
  // 静默期内一条都不发，哪怕额度用光也能从 skipped 看出来。
  assertFalse(PreviewGate.acquire("a", now = 9_000L))
  // 静默过去、窗口也空了：只剩一格额度。
  assertTrue(PreviewGate.acquire("a", now = 20_500L))
  assertFalse(PreviewGate.acquire("b", now = 20_600L))
 }

 @Test fun oneThrottleStormCostsOneSlot(){
  PreviewGate.onThrottle(now = 8_000L)
  PreviewGate.onThrottle(now = 8_300L)   // 同一波
  assertEquals(1, PreviewGate.currentLimit())
 }

 @Test fun repeatedThrottlesCanReachZero(){
  PreviewGate.onThrottle(now = 0L)
  PreviewGate.onThrottle(now = 5_000L)
  assertEquals(0, PreviewGate.currentLimit())
  // 额度 0：静默过后仍然一条不发，直到恢复节奏把它加回来。
  assertFalse(PreviewGate.acquire("a", now = 20_000L))
  assertFalse(PreviewGate.acquire("a", now = 44_000L))
 }

 @Test fun allowanceClimbsBackAfterQuiet(){
  PreviewGate.onThrottle(now = 0L)      // 2 → 1
  PreviewGate.onThrottle(now = 5_000L)  // 1 → 0
  assertEquals(0, PreviewGate.currentLimit())
  // 每安静 45 s 加一档；第一次 acquire 触发恢复。
  PreviewGate.acquire("a", now = 50_000L)
  assertEquals(1, PreviewGate.currentLimit())
  PreviewGate.acquire("b", now = 100_000L)
  assertEquals(2, PreviewGate.currentLimit())
  // 不会超过初值。
  PreviewGate.acquire("c", now = 200_000L)
  assertEquals(PreviewGate.BASE_LIMIT, PreviewGate.currentLimit())
 }

 @Test fun quietTuneStillWinsOverRecovery(){
  PreviewGate.onThrottle(now = 0L)
  PreviewGate.onTune(now = 60_000L)
  assertFalse(PreviewGate.acquire("a", now = 61_000L))
  assertTrue(PreviewGate.acquire("a", now = 66_500L))
 }

 /** 接线：网关闸门一合，预览必须跟着降档——不用自己认 429 或限流正文。 */
 @Test fun gatewayMuteDrivesThePreviewGate(){
  assertEquals(PreviewGate.BASE_LIMIT, PreviewGate.currentLimit())
  GatewayCooldown.mute(ms = 100L)
  assertEquals(PreviewGate.BASE_LIMIT - 1, PreviewGate.currentLimit())
  GatewayCooldown.reset()
 }
}