package com.nexttv.core.tv
import org.junit.Assert.*
import org.junit.Test
class TuneTimingPolicyTest {
 @Test fun ordinaryTuneKeepsTheStallTimeout(){ assertEquals(12000L, FirstFrameWatchdogPolicy.budgetMillis(false, false, 12000L)) }
 @Test fun softwareDecoderGetsTheSlowBudget(){ assertEquals(30000L, FirstFrameWatchdogPolicy.budgetMillis(false, true, 12000L)) }
 @Test fun retainedHandOffGetsTheSlowBudget(){ assertEquals(30000L, FirstFrameWatchdogPolicy.budgetMillis(true, false, 12000L)) }
 @Test fun slowBudgetExtendsTheHardWait(){ assertEquals(30000L, FirstFrameWatchdogPolicy.hardWaitMillis(FirstFrameWatchdogPolicy.budgetMillis(true, true, 12000L))) }
 @Test fun normalBudgetStillLeavesNoDataGuardAtFourSeconds(){
  assertEquals(4000L, FirstFrameWatchdogPolicy.zeroDataWaitMillis(12000L))
  assertEquals(10000L, FirstFrameWatchdogPolicy.zeroDataWaitMillis(30000L))
 }

 @Test fun firstZapIsNotBrowsing(){ assertTrue(AutoRecoveryPolicy.settledAfterManualZap(1000L, 0L)) }
 @Test fun rapidZapsStayInsideTheSettleWindow(){ assertFalse(AutoRecoveryPolicy.settledAfterManualZap(2500L, 1000L)) }
 @Test fun cruiseWindowOpensAfterTwoAndAHalfSeconds(){ assertTrue(AutoRecoveryPolicy.settledAfterManualZap(3_600L, 1_000L)) }

 /** A gateway that refuses a burst is retried in place before any card or hop. */
 @Test fun sourceRefusalIsRetriedInPlaceBeforeAnyHop(){
  assertTrue(AutoRecoveryPolicy.canRetryUnplayableSource(0))
  assertTrue(AutoRecoveryPolicy.canRetryUnplayableSource(1))
  assertFalse(AutoRecoveryPolicy.canRetryUnplayableSource(2))
 }
 @Test fun sourceRetryBacksOffAndClamps(){
  assertEquals(900L, AutoRecoveryPolicy.sourceRetryDelayMillis(0))
  assertEquals(1800L, AutoRecoveryPolicy.sourceRetryDelayMillis(1))
  assertEquals(1800L, AutoRecoveryPolicy.sourceRetryDelayMillis(9))
 }
 /** The gateway names its own recovery time; retrying earlier only burns the budget. */
 @Test fun gatewayThrottleAnswerWaitsItsOwnRecoveryWindow(){
  assertTrue(AutoRecoveryPolicy.isGatewayThrottleText("分钟段视频：短时间内连续请求了 11 个不同频道，已暂停解析；停止探测约 5 秒后自动恢复"))
  assertFalse(AutoRecoveryPolicy.isGatewayThrottleText("播放源返回错误内容：地址格式错误"))
  assertTrue(AutoRecoveryPolicy.canRetryUnplayableSource(0,true))
  assertFalse(AutoRecoveryPolicy.canRetryUnplayableSource(1,true))
  assertEquals(5300L,AutoRecoveryPolicy.sourceRetryDelayMillis(0,true))
 }
 /** 11 channels inside one window tripped the gateway; the floor keeps a run well under it. */
 @Test fun tuneFloorKeepsARunBelowTheGatewayThreshold(){
  // 实测：~9 s 窗口只放行 5 个不同频道，第 6 个被拒；1.9/2.0/2.2 s 各 30 台全过，
  // 1.8 s 第 11 台被拒。地板取 2.2 s，比网关的边界再留一档。
  assertTrue(ZapBurstPolicy.MIN_TUNE_GAP_MILLIS >= 2_200L)
 }
 /**
  * 跳台分两段：前 3 跳即时（永远给用户留一条网关额度），第 4–5 跳必须等用户
  * 停手才继续，到第 6 跳直接停。这条是「5 次」这个数字的全部含义。
  */
 @Test fun hopsAreThreeFastThenTwoCruise(){
  assertEquals(AutoRecoveryPolicy.HopPhase.FAST, AutoRecoveryPolicy.hopPhase(0, 0L))
  assertEquals(AutoRecoveryPolicy.HopPhase.FAST, AutoRecoveryPolicy.hopPhase(2, 0L))
  // 快跳额度用完了，但用户可能还在按：不说话，等停手。
  assertEquals(AutoRecoveryPolicy.HopPhase.WAIT, AutoRecoveryPolicy.hopPhase(3, 0L))
  assertEquals(AutoRecoveryPolicy.HopPhase.WAIT, AutoRecoveryPolicy.hopPhase(3, 2_499L))
  // 停手之后转为巡航，还会再跳两台。
  assertEquals(AutoRecoveryPolicy.HopPhase.CRUISE, AutoRecoveryPolicy.hopPhase(3, 2_500L))
  assertEquals(AutoRecoveryPolicy.HopPhase.CRUISE, AutoRecoveryPolicy.hopPhase(4, 9_000L))
  // 到顶。
  assertEquals(AutoRecoveryPolicy.HopPhase.NONE, AutoRecoveryPolicy.hopPhase(5, 9_000L))
 }
 @Test fun fastHopsLeaveOneQuotaSlotForTheViewer(){
  // 1 次用户换台 + 3 跳 = 4 条，网关窗口是 5 条：第 5 条必须留给用户下一次按键。
  assertEquals(3, AutoRecoveryPolicy.HOP_FAST_LIMIT)
  assertTrue(AutoRecoveryPolicy.HOP_TOTAL_LIMIT - AutoRecoveryPolicy.HOP_FAST_LIMIT == 2)
 }
 /**
  * 快跳上限随预热档位下调：预热占的额度就是观众按键的额度，
  * 任何档位下「在播 + 预热 + 快跳」都不超过 4 条，前台永远留 1 条。
  */
 @Test fun fastHopsShrinkAsPreloadGrows(){
  assertEquals(3, AutoRecoveryPolicy.fastLimit(0)) // 预热关：1 在播 + 0 预热 + 3 跳 = 4
  assertEquals(2, AutoRecoveryPolicy.fastLimit(1)) // 单频道：1 + 1 + 2 = 4
  assertEquals(2, AutoRecoveryPolicy.fastLimit(2))
  assertEquals(1, AutoRecoveryPolicy.fastLimit(3)) // 双频道：1 + 2 + 1 = 4
  // 越界值收敛到预热关，避免非法档位放大快跳。
  assertEquals(3, AutoRecoveryPolicy.fastLimit(-1))
  assertEquals(1, AutoRecoveryPolicy.fastLimit(9))
 }
 /** mode 3 下第 2 跳就进 WAIT：双预热占了 2 条，快跳只允许 1 台。 */
 @Test fun dualPreloadPushesSecondHopOutOfFastPhase(){
  assertEquals(AutoRecoveryPolicy.HopPhase.FAST, AutoRecoveryPolicy.hopPhase(0, 0L, 3))
  assertEquals(AutoRecoveryPolicy.HopPhase.WAIT, AutoRecoveryPolicy.hopPhase(1, 0L, 3))
  assertEquals(AutoRecoveryPolicy.HopPhase.CRUISE, AutoRecoveryPolicy.hopPhase(1, 2_500L, 3))
 }
 @Test fun cruiseSubtitleCountsTheChannelsTried(){
  assertEquals("正在寻找可用频道 4/5", AutoRecoveryPolicy.hopSubtitle(3))
  assertEquals("正在寻找可用频道 5/5", AutoRecoveryPolicy.hopSubtitle(4))
 }
}
