package com.nexttv.core.tv
import org.junit.Assert.*
import org.junit.Test
/** 4K 深预热闸门：默认浅预热，只有链路明显有余量且缓冲够厚才深预热。 */
class PreloadDeepPolicyTest {
 private val mbps=1_000_000L
 @Test fun simpleChannelsKeepDeepWarm(){
  // 1080P 及以下维持原行为：深预热的几个分片正是秒开换台的来源。
  assertTrue(PreloadDeepPolicy.allowsDeep(false,0L,0,0L,0L,100L))
 }
 @Test fun uhdIsShallowUntilBufferIsThick(){
  assertEquals(false,PreloadDeepPolicy.allowsDeep(true,150L*mbps,40_000_000,7_500L,0L,100L))
 }
 @Test fun uhdNeedsThreeTimesBitrate(){
  // 40 Mbps 4K 要 120 Mbps 余量；119 Mbps 仍算吃紧。
  assertFalse(PreloadDeepPolicy.allowsDeep(true,119L*mbps,40_000_000,20_000L,0L,100L))
  assertTrue(PreloadDeepPolicy.allowsDeep(true,120L*mbps,40_000_000,20_000L,0L,100L))
 }
 @Test fun unknownBitrateStaysShallow(){
  assertFalse(PreloadDeepPolicy.allowsDeep(true,500L*mbps,0,30_000L,0L,100L))
 }
 @Test fun rebufferFreezesDeepWarm(){
  val now=1_000L
  val until=PreloadDeepPolicy.backoffUntil(now)
  assertEquals(now+600_000L,until)
  // 即使吞吐突然变好，冻结窗口内也只做浅预热。
  assertFalse(PreloadDeepPolicy.allowsDeep(true,999L*mbps,40_000_000,30_000L,until,now+1L))
  assertTrue(PreloadDeepPolicy.allowsDeep(true,999L*mbps,40_000_000,30_000L,until,until+1L))
 }
}
