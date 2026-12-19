package com.nexttv
import com.nexttv.core.data.*
import com.nexttv.core.data.Channel
import org.junit.Assert.*
import org.junit.Test
class ChannelRoutesTest {
 @Test fun soleRouteRetriesExactlyOnce(){val r=RouteRecovery();r.reset(0);assertEquals(0,r.next(1,0));assertNull(r.next(1,0));r.reset(0);assertEquals(0,r.next(1,0))}
 @Test fun alternatesTryEachOnceAndManualChangeResets(){val r=RouteRecovery();r.reset(1);assertEquals(2,r.next(3,1));assertEquals(0,r.next(3,2));assertNull(r.next(3,0));r.reset(2);assertEquals(0,r.next(3,2))}

 private fun route(url:String,w:Int,h:Int)=ChannelRoute(url,"a",url,resolution="${w}x$h")

 /** 1080p 挂了要先找同台的另一条 1080p，而不是把画面降到 720p。 */
 @Test fun failoverStaysInSameTierFirst(){
  val routes=listOf(route("hd1",1920,1080),route("hd2",1920,1080),route("sd",1280,720))
  val r=RouteRecovery();r.reset(0)
  assertEquals(1,r.nextPreferSameTier(routes,0))
  assertEquals(2,r.nextPreferSameTier(routes,1))
  assertNull(r.nextPreferSameTier(routes,2))
 }

 /** 能播优先于画质：同档、降档都没有备线时，宁可抬档也要先把画面给出来。 */
 @Test fun failoverUpgradesOnlyAsLastResort(){
  val routes=listOf(route("sd",1280,720),route("uhd",3840,2160),route("hd",1920,1080))
  val r=RouteRecovery();r.reset(0)
  // 720p 出发：同档无、降档无、未知无 → 抬到最近的一档 1080p，而不是直接判死。
  assertEquals(2,r.nextPreferSameTier(routes,0))
  // 1080p 作为基准继续找：只剩 4K。
  assertEquals(1,r.nextPreferSameTier(routes,2))
  assertNull(r.nextPreferSameTier(routes,1))
  // 只要还有同档/降档可选，就仍然优先：1080p 出发先降到 720p，不会直奔 4K。
  val r2=RouteRecovery();r2.reset(2)
  assertEquals(0,r2.nextPreferSameTier(routes,2))
 }

 /** 源没声明分辨率（像素 0）时退回顺序轮转，别把兜底能力丢了。 */
 @Test fun unknownResolutionFallsBackToRotation(){
  val routes=listOf(ChannelRoute("a","a",""),ChannelRoute("b","b",""))
  val r=RouteRecovery();r.reset(0)
  assertEquals(1,r.nextPreferSameTier(routes,0))
  assertNull(r.nextPreferSameTier(routes,1))
 }

 /** 主线路声明 1080p、备线未声明分辨率：备线仍要被试，不能整台判死（CCTV1 实测跳台）。 */
 @Test fun unknownSiblingRouteIsStillTried(){
  val routes=listOf(route("hd",1920,1080),ChannelRoute("u","u","http://unknown"))
  val r=RouteRecovery();r.reset(0)
  assertEquals(1,r.nextPreferSameTier(routes,0))
  assertNull(r.nextPreferSameTier(routes,1))
 }

 /** 未声明备线只是兜底：同档/降档都落空才用它，已知的更高档仍然绝不选。 */
 @Test fun unknownSiblingIsFallbackNotUpgrade(){
  val routes=listOf(route("hd",1920,1080),route("uhd",3840,2160),ChannelRoute("u","u","http://unknown"))
  val r=RouteRecovery();r.reset(0)
  assertEquals(2,r.nextPreferSameTier(routes,0))
 }
}
