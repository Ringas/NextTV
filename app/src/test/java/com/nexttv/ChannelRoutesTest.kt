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

 /** 同档没有备线时只向下降，绝不把 720p 换成 4K。 */
 @Test fun failoverNeverUpgradesTier(){
  val routes=listOf(route("sd",1280,720),route("uhd",3840,2160),route("hd",1920,1080))
  val r=RouteRecovery();r.reset(0)
  // 720p 已经是这一台里最低的一档，没有更低的可选，就只能收手。
  assertNull(r.nextPreferSameTier(routes,0))
  // 从 1080p 出发时，4K 不在候选里，只能降到 720p。
  val r2=RouteRecovery();r2.reset(2)
  assertEquals(0,r2.nextPreferSameTier(routes,2))
  assertNull(r2.nextPreferSameTier(routes,0))
 }

 /** 源没声明分辨率（像素 0）时退回顺序轮转，别把兜底能力丢了。 */
 @Test fun unknownResolutionFallsBackToRotation(){
  val routes=listOf(ChannelRoute("a","a",""),ChannelRoute("b","b",""))
  val r=RouteRecovery();r.reset(0)
  assertEquals(1,r.nextPreferSameTier(routes,0))
  assertNull(r.nextPreferSameTier(routes,1))
 }
}
