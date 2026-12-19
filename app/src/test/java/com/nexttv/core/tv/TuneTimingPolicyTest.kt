package com.nexttv.core.tv
import org.junit.Assert.*
import org.junit.Test
class TuneTimingPolicyTest {
 @Test fun ordinaryTuneKeepsTheStallTimeout(){ assertEquals(12000L, FirstFrameWatchdogPolicy.budgetMillis(false, false, 12000L)) }
 @Test fun softwareDecoderGetsTheSlowBudget(){ assertEquals(30000L, FirstFrameWatchdogPolicy.budgetMillis(false, true, 12000L)) }
 @Test fun retainedHandOffGetsTheSlowBudget(){ assertEquals(30000L, FirstFrameWatchdogPolicy.budgetMillis(true, false, 12000L)) }
 @Test fun slowBudgetExtendsTheHardWait(){ assertEquals(30000L, FirstFrameWatchdogPolicy.hardWaitMillis(FirstFrameWatchdogPolicy.budgetMillis(true, true, 12000L))) }
 @Test fun normalBudgetStillLeavesNoDataGuardAtFourSeconds(){
  // 冷会话 4.6 s：阈值必须比它长，否则把「建会话」错判成「没数据」
  assertEquals(7000L, FirstFrameWatchdogPolicy.zeroDataWaitMillis(12000L))
  assertEquals(10000L, FirstFrameWatchdogPolicy.zeroDataWaitMillis(30000L))
 }

 @Test fun firstZapIsNotBrowsing(){ assertTrue(AutoRecoveryPolicy.settledAfterManualZap(1000L, 0L)) }
 @Test fun rapidZapsStayInsideTheSettleWindow(){ assertFalse(AutoRecoveryPolicy.settledAfterManualZap(2500L, 1000L)) }
 @Test fun settleWindowEndsAfterTwoSeconds(){ assertTrue(AutoRecoveryPolicy.settledAfterManualZap(3000L, 1000L)) }

 // 「刚换台 2 秒内不跳」只能推迟跳台：404 在按键后几十毫秒就回来，落在窗口里，
 // 旧写法把这一次判定当成最终判定，自动换台开着也停在错误提示上。
 @Test fun fastFailureInsideTheWindowOnlyPostponesTheHop(){
  val wait = AutoRecoveryPolicy.deferMillis(1050L, 1000L)
  assertNotNull(wait)
  assertEquals(2100L, wait)
  assertTrue(1050L + wait!! >= 1000L + AutoRecoveryPolicy.MANUAL_ZAP_SETTLE_MILLIS)
 }
 @Test fun hopIsNotPostponedOnceTheWindowPassed(){
  assertNull(AutoRecoveryPolicy.deferMillis(3000L, 1000L))
  assertNull(AutoRecoveryPolicy.deferMillis(3000L, 0L))
 }
 @Test fun postponedHopKeepsItsBudgetAllowance(){
  // 推迟之后仍然受硬跳台额度约束，且只跳一次
  assertTrue(AutoRecoveryPolicy.canHop(0, 0, true, 200))
  assertFalse(AutoRecoveryPolicy.canHop(AutoRecoveryPolicy.MAX_CHANNEL_HOPS, 0, true, 200))
 }
}
