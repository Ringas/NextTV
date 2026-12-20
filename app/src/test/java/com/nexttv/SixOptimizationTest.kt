package com.nexttv
import com.nexttv.core.data.XmltvTimeParser
import com.nexttv.core.ui.logoDiskKey
import com.nexttv.core.tv.softwareVideoBudget
import com.nexttv.core.tv.PreloadPolicy
import org.junit.Assert.*
import org.junit.Test
class SixOptimizationTest {
 @Test fun xmltvOffsets(){val p=XmltvTimeParser();assertEquals(p.parse("20261120120000 +0800"),p.parse("20261120040000 Z"));assertEquals(p.parse("20261120040000 +0000"),p.parse("20261119230000 -0500"))}
 @Test fun parserDoesNotLeakPreviousTimezone(){val p=XmltvTimeParser();val expected=p.parse("20261120120000");p.parse("20261120120000 +0900");assertEquals(expected,p.parse("20261120120000"))}
 @Test fun invalidCalendarDatesAreRejected(){val p=XmltvTimeParser();assertNull(p.parse("20260230000000 +0000"));assertNull(p.parse("20261120120000 +2460"));assertNull(p.parse("2026112012000x +0800"));assertNull(p.parse("20261120120000 rubbish"))}
 @Test fun leapYear(){val p=XmltvTimeParser();assertNotNull(p.parse("20240229000000 +0000"));assertNull(p.parse("20230229000000 +0000"))}
 @Test fun oldHashCollisionsRemainDistinct(){assertEquals("Aa".hashCode(),"BB".hashCode());assertNotEquals(logoDiskKey("Aa"),logoDiskKey("BB"));assertEquals(64,logoDiskKey("Aa").length)}
 @Test fun keyIsDeterministic(){assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",logoDiskKey("abc"))}
 @Test fun lowMemoryReducesBufferNotDirection(){assertEquals(0L,PreloadPolicy.bufferMillis(96));assertEquals(1200L,PreloadPolicy.bufferMillis(128));assertEquals(2500L,PreloadPolicy.bufferMillis(192))}

 @Test fun lowRamPreparesSourcesWithoutRepeatedDataLoads() {
  assertEquals(0L,PreloadPolicy.bufferMillis(256,lowRam=true))
  assertEquals(24_000L,PreloadPolicy.refreshIntervalMillis(256,lowRam=true))
  assertEquals(24_000L,PreloadPolicy.refreshIntervalMillis(96,lowRam=false))
  assertEquals(8_000L,PreloadPolicy.refreshIntervalMillis(256,lowRam=false))
  assertEquals(8_000L,PreloadPolicy.deepTtlMillis(256,lowRam=false))
  assertEquals(30_000L,PreloadPolicy.shallowTtlMillis(256,lowRam=false))
  // 第 2 层只留清单+开头一小段分片；低内存设备连分片也不取。
  // 2s：常见 HLS 分片是 2~4s，1s 常常连一个整片都取不到，命中后还要等片。
  assertEquals(2_000L,PreloadPolicy.lightBufferMillis(256,lowRam=false))
  assertEquals(0L,PreloadPolicy.lightBufferMillis(256,lowRam=true))
 }

 @Test fun uhdPlaybackStretchesNeighborRefreshToOneContactPerSixSeconds() {
  // 主/反方向各错开 2s，所以巡检周期 / 2 = 实际上游接触间隔。
  assertEquals(8_000L,PreloadPolicy.playbackRefreshMillis(256,lowRam=false,uhdPlaying=false))
  assertEquals(12_000L,PreloadPolicy.playbackRefreshMillis(256,lowRam=false,uhdPlaying=true))
  assertEquals(24_000L,PreloadPolicy.playbackRefreshMillis(256,lowRam=true,uhdPlaying=false))
  assertEquals(36_000L,PreloadPolicy.playbackRefreshMillis(256,lowRam=true,uhdPlaying=true))
  // 放慢后仍然小于浅条目 TTL，邻台清单不会在换台前过期。
  assertTrue(PreloadPolicy.playbackRefreshMillis(256,lowRam=false,uhdPlaying=true)<=PreloadPolicy.shallowTtlMillis(256,false))
 }

 @Test fun preloadPlanDeepensOnlyFirstCandidate() {
  assertEquals(
   listOf(
    PreloadPolicy.Target(0,0,true),
    PreloadPolicy.Target(1,0,false),
    PreloadPolicy.Target(2,0,false),
   ),
   PreloadPolicy.plan(5,4,1,1),
  )
  assertEquals(
   listOf(
    PreloadPolicy.Target(3,0,true),
    PreloadPolicy.Target(2,0,false),
    PreloadPolicy.Target(1,0,false),
   ),
   PreloadPolicy.plan(5,4,-1,1),
  )
 }

 /** 智能档只跟着 direction 走，方向来自按键/统计，不再由设置预设。 */
 @Test fun smartPlanFollowsDirectionOnly() {
  // 同一档位、只翻方向，计划整体镜像——这是"方向由运行时决定"的最小证明。
  val forward=PreloadPolicy.plan(5,4,1,1)
  val backward=PreloadPolicy.plan(5,4,-1,1)
  assertEquals(listOf(0,1,2),forward.map{it.index})
  assertEquals(listOf(3,2,1),backward.map{it.index})
  // 反方向不再占 plan 槽位：第 2 层的反向清单由 warm() 兜底取另一侧。
  assertTrue(PreloadPolicy.plan(5,4,1,1).none{it.slot==1})
  assertEquals(listOf(true,false,false),forward.map{it.deep})
 }

 @Test fun smallChannelListDoesNotDuplicateCandidates() {
  assertEquals(listOf(PreloadPolicy.Target(1,0,true)),PreloadPolicy.plan(2,0,1,1))
  // 只有两台时上下一圈是同一个邻居，方向不必再分。
  assertEquals(listOf(PreloadPolicy.Target(1,0,true)),PreloadPolicy.plan(2,0,-1,1))
  assertTrue(PreloadPolicy.plan(5,4,1,0).isEmpty())
 }

 @Test fun softwareFallbackBudget(){assertFalse(softwareVideoBudget("video/hevc",3840,2160,30f,512,8,false));assertFalse(softwareVideoBudget("video/hevc",1920,1080,30f,128,8,false));assertFalse(softwareVideoBudget("video/hevc",1920,1080,30f,256,2,false));assertTrue(softwareVideoBudget("video/hevc",1920,1080,30f,256,4,false));assertTrue(softwareVideoBudget("video/avc",1280,720,30f,192,2,false))}
}
