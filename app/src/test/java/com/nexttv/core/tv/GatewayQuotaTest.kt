package com.nexttv.core.tv
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

/**
 * 全局网关闸门的口径（全部来自 Mac 直连 192.168.9.115:1905 的实测）：
 *  - 任意 ~10.5 s 滑窗只放行 5 个「不同频道」，第 6 个返回 147 B 限流文案；
 *  - 触发后必须完全静默 ≈5 s，期间每发一次都在续命；
 *  - 预热、快检、预览、自动跳台都走同一个窗口，不能各记各的账；
 *  - 预热档位（configure）决定背景额度：mode 1/2 → 1 条，mode 3 → 2 条。
 */
class GatewayQuotaTest {
 @Before fun reset(){GatewayQuota.reset()}

 /** 窗口与上限必须等于实测值，不能凭感觉放大。 */
 @Test fun measuredWindowAndLimit(){
  assertEquals(10_500L,GatewayQuota.WINDOW_MILLIS)
  assertEquals(5,GatewayQuota.LIMIT)
 }

 /** 5 个不同频道填满窗口，第 6 个必须等到最老一条过期。 */
 @Test fun sixthDistinctChannelWaitsForTheWindowToSlide(){
  repeat(5){i->assertEquals(0L,GatewayQuota.reserveForeground("ch$i",i*100L))}
  assertTrue(GatewayQuota.reserveForeground("ch5",600L)>0L)
  assertEquals(0L,GatewayQuota.reserveForeground("ch5",GatewayQuota.WINDOW_MILLIS+120L))
 }

 /** 同一个频道再来一次（回看、重试、同台换线路）不占新额度。 */
 @Test fun repeatingTheSameChannelNeverEatsAnotherSlot(){
  repeat(5){i->assertEquals(0L,GatewayQuota.reserveForeground("ch$i",i*10L))}
  repeat(20){assertEquals(0L,GatewayQuota.reserveForeground("ch0",500L))}
 }

 /** 落台之后 WARM_QUIET 内的预热一律放弃；窗口过后立刻允许（预热要抢在 2 s 判死之前）。 */
 @Test fun warmStaysQuietFor2_5sAfterATune(){
  assertEquals(0L,GatewayQuota.reserveForeground("ch0",0L))
  assertFalse(GatewayQuota.reserveWarm("n1",GatewayQuota.WARM_QUIET_AFTER_TUNE_MILLIS-1))
  assertTrue(GatewayQuota.reserveWarm("n1",GatewayQuota.WARM_QUIET_AFTER_TUNE_MILLIS))
 }

 /** 预热必须在一秒内就能发：它要赶在跳台判死（2 s）之前给出结论。 */
 @Test fun warmStartsInsideTheFirstSecond(){
  assertEquals(0L,GatewayQuota.reserveForeground("ch0",0L))
  assertTrue(GatewayQuota.reserveWarm("n1",1_000L))
 }

 /** 跳台期间预热与快检硬关：否则等额度时又被插一条，等待会从 4 s 拖到 9 s。 */
 @Test fun failoverBlocksWarmAndBackgroundCompletely(){
  GatewayQuota.configure(3)
  assertEquals(0L,GatewayQuota.reserveForeground("ch0",0L))
  GatewayQuota.setFailoverActive(true)
  assertFalse(GatewayQuota.reserveWarm("n1",3_000L))
  assertFalse(GatewayQuota.reserveBackground("p1",7_000L))
  // 前台与跳台本身不受影响。
  assertEquals(0L,GatewayQuota.reserveForeground("n1",3_100L))
  GatewayQuota.setFailoverActive(false)
  assertTrue(GatewayQuota.reserveWarm("n2",4_000L))
 }

 /** 启动快扫只在窗口干净时开始，不能和用户第一次落台抢额度。 */
 @Test fun windowIsQuietOnlyWhenNothingIsHeld(){
  assertTrue(GatewayQuota.windowQuiet(0L))
  assertEquals(0L,GatewayQuota.reserveForeground("ch0",0L))
  assertFalse(GatewayQuota.windowQuiet(5_000L))
  assertTrue(GatewayQuota.windowQuiet(GatewayQuota.WINDOW_MILLIS+1))
 }

 /**
  * 双预热档（mode 3）：预热与快检共享 2 条背景预算，仍然给前台留 3 条。
  * 窗口里 1 个在播 + 2 个预热 = 3 条，还能再落 2 台；第 3 台必须等最老一条过期。
  */
 @Test fun warmAndBackgroundShareATwoSlotBudget(){
  GatewayQuota.configure(3)
  assertEquals(0L,GatewayQuota.reserveForeground("ch0",0L))
  assertTrue(GatewayQuota.reserveWarm("n1",GatewayQuota.WARM_QUIET_AFTER_TUNE_MILLIS+10L))
  assertTrue(GatewayQuota.reserveWarm("n2",GatewayQuota.WARM_QUIET_AFTER_TUNE_MILLIS+20L))
  assertFalse(GatewayQuota.reserveWarm("n3",GatewayQuota.WARM_QUIET_AFTER_TUNE_MILLIS+30L))
  assertFalse(GatewayQuota.reserveBackground("p1",GatewayQuota.WARM_QUIET_AFTER_TUNE_MILLIS+40L))
  // 窗口里 1 在播 + 2 预热 = 3 条，还能再落 2 台；第 3 台要等窗口滑动。
  assertEquals(0L,GatewayQuota.reserveForeground("ch1",GatewayQuota.WARM_QUIET_AFTER_TUNE_MILLIS+50L))
  assertEquals(0L,GatewayQuota.reserveForeground("ch2",GatewayQuota.WARM_QUIET_AFTER_TUNE_MILLIS+60L))
  assertTrue(GatewayQuota.reserveForeground("ch3",GatewayQuota.WARM_QUIET_AFTER_TUNE_MILLIS+70L)>0L)
  assertEquals(0L,GatewayQuota.reserveForeground("ch3",GatewayQuota.WINDOW_MILLIS+600L))
 }

 /** 快检/预览在落台后 6 s 内不发。 */
 @Test fun backgroundWaits6sAfterATune(){
  assertEquals(0L,GatewayQuota.reserveForeground("ch0",0L))
  assertFalse(GatewayQuota.reserveBackground("routeA",GatewayQuota.BACKGROUND_QUIET_AFTER_TUNE_MILLIS-1))
  assertTrue(GatewayQuota.reserveBackground("routeA",GatewayQuota.BACKGROUND_QUIET_AFTER_TUNE_MILLIS))
 }

 /** 被网关拒之后全局静默 5.5 s：连前台也要等，因为那段时间网关本身已暂停解析。 */
 @Test fun throttleSilencesEveryClass(){
  val silence=GatewayQuota.markThrottled(1_000L)
  assertEquals(GatewayQuota.THROTTLE_SILENCE_MILLIS,silence)
  assertTrue(GatewayQuota.reserveForeground("chA",1_100L)>0L)
  assertFalse(GatewayQuota.reserveWarm("n1",1_200L))
  assertFalse(GatewayQuota.reserveBackground("p1",1_300L))
  assertEquals(-1L,GatewayQuota.hopWait("h1",1_400L,reserveUserSlot=true))
  assertEquals(0L,GatewayQuota.reserveForeground("chA",1_000L+GatewayQuota.THROTTLE_SILENCE_MILLIS+50L))
 }

 /**
  * 快跳永远给用户留一条额度：1 次用户换台 + 3 跳 = 4 条，第 4 条后面必须还能
  * 立刻落一次用户按键（窗口上限 5 条）。
  */
 @Test fun fastHopsNeverEatTheSlotTheViewerNeedsNext(){
  assertEquals(0L,GatewayQuota.reserveForeground("user",0L))
  assertEquals(0L,GatewayQuota.hopWait("h1",100L,reserveUserSlot=true))
  assertEquals(0L,GatewayQuota.hopWait("h2",200L,reserveUserSlot=true))
  assertEquals(0L,GatewayQuota.hopWait("h3",300L,reserveUserSlot=true))
  // 窗口里 4 条（用户 + 3 跳）：快跳必须停下等，才留得住第 5 条。
  assertTrue(GatewayQuota.hopWait("h4",400L,reserveUserSlot=true)>0L)
  // 而用户自己的下一次按键必须立刻放行。
  assertEquals(0L,GatewayQuota.reserveForeground("user2",500L))
 }

 /** 巡航段才允许用满窗口，且一个窗口最多 5 跳。 */
 @Test fun cruiseHopsMayFillTheWindowButStopAtFive(){
  assertEquals(0L,GatewayQuota.reserveForeground("user",0L))
  var at=100L
  repeat(4){i->assertEquals(0L,GatewayQuota.hopWait("c$i",at,reserveUserSlot=false));at+=1_000L}
  // 5 条已满，第 6 个不同频道要等窗口滑动。
  assertTrue(GatewayQuota.hopWait("c9",at,reserveUserSlot=false)>0L)
 }

 /** 慢按 2.2 s/台：10.5 s 内最多 5 台，2.2 s 的节奏永远不会到第 6 个。 */
 @Test fun aTwoPointTwoSecondCadenceNeverExceedsTheGateway(){
  var at=0L
  repeat(12){i->assertEquals(0L,GatewayQuota.reserveForeground("ch$i",at));at+=2_200L}
 }

 /** 只有「窗口里仅剩在播那一条」时，才允许第二个预热（双预热档）。 */
 @Test fun secondWarmOnlyWhenTheWindowOnlyHoldsThePlayingChannel(){
  GatewayQuota.configure(3)
  assertEquals(0L,GatewayQuota.reserveForeground("ch0",0L))
  assertTrue(GatewayQuota.reserveWarm("n1",GatewayQuota.WARM_QUIET_AFTER_TUNE_MILLIS+10L))
  assertTrue(GatewayQuota.reserveWarm("up1",GatewayQuota.WARM_QUIET_AFTER_TUNE_MILLIS+20L))
  // 已经落过第二台之后，第三个预热必须让路。
  assertEquals(0L,GatewayQuota.reserveForeground("ch1",GatewayQuota.WARM_QUIET_AFTER_TUNE_MILLIS+30L))
  assertFalse(GatewayQuota.reserveWarm("n2",GatewayQuota.WARM_QUIET_AFTER_TUNE_MILLIS+40L))
 }

 /** 诊断串要能直接看出窗口占用、档位与静默状态。 */
 @Test fun diagnosticsExposeTheWindow(){
  GatewayQuota.reserveForeground("ch0",0L)
  GatewayQuota.markThrottled(0L)
  val text=GatewayQuota.diagnostics(0L)
  assertTrue(text.contains("gate=1/5"))
  assertTrue(text.contains("silentMs="))
  assertTrue(text.contains("mode="))
 }

 // ---------------- 三档动态额度 ----------------

 /** mode 0（预热关）：背景额度为 0，预热与快检一律不发。 */
 @Test fun modeZeroDisablesAllBackgroundRequests(){
  GatewayQuota.configure(0)
  assertEquals(0L,GatewayQuota.reserveForeground("ch0",0L))
  assertFalse(GatewayQuota.reserveWarm("n1",3_000L))
  assertFalse(GatewayQuota.reserveBackground("p1",7_000L))
  assertEquals(0,GatewayQuota.configuredPreloadMode())
 }

 /** mode 1/2（单频道）：只有 1 条背景额度，第二个预热被挡。 */
 @Test fun singleChannelModeAllowsOnlyOneWarm(){
  GatewayQuota.configure(1)
  assertEquals(0L,GatewayQuota.reserveForeground("ch0",0L))
  assertTrue(GatewayQuota.reserveWarm("n1",1_000L))
  assertFalse(GatewayQuota.reserveWarm("n2",1_100L))
  assertEquals(1,GatewayQuota.configuredPreloadMode())
 }

 /** mode 3（双频道）：2 条背景额度，上下台两个预热都能拿到。 */
 @Test fun dualChannelModeAllowsTwoWarms(){
  GatewayQuota.configure(3)
  assertEquals(0L,GatewayQuota.reserveForeground("ch0",0L))
  assertTrue(GatewayQuota.reserveWarm("n1",1_000L))
  assertTrue(GatewayQuota.reserveWarm("n2",1_100L))
  assertFalse(GatewayQuota.reserveWarm("n3",1_200L))
  assertEquals(3,GatewayQuota.configuredPreloadMode())
 }
}
