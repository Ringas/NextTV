package com.nexttv

import com.nexttv.core.data.ChannelRoute
import com.nexttv.core.data.raceCandidates
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 竞速候选排序：只要多线路就参与，不看画质档，能播优先。 */
class RaceCandidatesTest {

 private fun route(url: String, w: Int, h: Int) = ChannelRoute(url, "a", url, resolution = "${w}x$h")
 private fun unknown(url: String) = ChannelRoute(url, "a", url)

 /** CCTV1 的原始形态：1080p 主线路 + 未声明备线，旧逻辑筛完只剩 1 条，从未竞速。 */
 @Test fun unknownSiblingJoinsRace() {
  val routes = listOf(route("hd", 1920, 1080), unknown("relay"))
  assertEquals(listOf(0, 1), raceCandidates(routes, 0))
 }

 /** 未声明档不一定比首选高，但必须有资格被探一次。 */
 @Test fun unknownRouteIsRacedEvenWhenPreferredIsUnknown() {
  val routes = listOf(unknown("relay"), route("hd", 1920, 1080))
  assertEquals(listOf(0, 1), raceCandidates(routes, 0))
 }

 /** 单线路没有"选"可言，不竞速。 */
 @Test fun singleRouteNeverRaces() {
  assertTrue(raceCandidates(listOf(route("only", 1920, 1080)), 0).isEmpty())
 }

 /** 首选始终排在第一位：它就是 0.7 秒窗口里最先被探的那条。 */
 @Test fun preferredLeadsTheBatch() {
  val routes = listOf(
   route("a720", 1280, 720),
   route("b4k", 3840, 2160),
   route("c1080", 1920, 1080),
   unknown("dunknown")
  )
  // 首选 4K 在第一位，备线里 1080p 优先于 720p。
  assertEquals(listOf(1, 2), raceCandidates(routes, 1))
  // 首选是 720p 时，备线仍按分辨率挑出 4K，说明候选项没有被档位收缩。
  assertEquals(listOf(0, 1), raceCandidates(routes, 0))
 }

 /** 一次最多 2 条：留 1 次接触给起播，合计不超 3 次。 */
 @Test fun batchIsCappedAtTwo() {
  val routes = listOf(route("a", 1920, 1080), route("b", 1920, 1080), route("c", 1280, 720), unknown("d"))
  assertEquals(2, raceCandidates(routes, 0).size)
 }

 /** 首选之外按声明分辨率降序，未声明排最后。 */
 @Test fun restOrderedByDeclaredPixelsDescending() {
  val routes = listOf(route("a720", 1280, 720), route("b4k", 3840, 2160), unknown("cunknown"))
  // 首选是 720p：备线里 4K 优先，未声明的排最后，但 limit=2 时只取到 4K。
  assertEquals(listOf(0, 1), raceCandidates(routes, 0))
  // limit 放开时应看到完整顺序：720p -> 4K -> 未声明。
  assertEquals(listOf(0, 1, 2), raceCandidates(routes, 0, limit = 3))
 }

 /** 首选越界时不崩，用全量线路按档位排序兜底。 */
 @Test fun invalidPreferredFallsBackToOrdering() {
  val routes = listOf(route("a720", 1280, 720), route("b4k", 3840, 2160))
  assertEquals(listOf(1, 0), raceCandidates(routes, 9))
 }
}