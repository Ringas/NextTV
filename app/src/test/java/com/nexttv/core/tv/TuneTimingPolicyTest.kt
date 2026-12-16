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
}
