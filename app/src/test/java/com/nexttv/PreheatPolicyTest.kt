// SPDX-License-Identifier: GPL-3.0-only
package com.nexttv

import com.nexttv.core.tv.GatewayContactBudget
import com.nexttv.core.tv.PreheatBudget
import com.nexttv.core.tv.PreheatPolicy
import com.nexttv.core.tv.RouteTimingBook
import com.nexttv.core.tv.ZapDirectionHistory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PreheatPolicyTest {
 @Test fun `停留不足 3 秒不预热`() {
  assertEquals(PreheatPolicy.Layer.NONE,PreheatPolicy.layerFor(0))
  assertEquals(PreheatPolicy.Layer.NONE,PreheatPolicy.layerFor(1_999))
  assertFalse(PreheatPolicy.manifestDue(1_999))
 }

 @Test fun `3 秒进清单层 8 秒进主方向真播 20 秒进次方向真播`() {
  assertEquals(PreheatPolicy.Layer.MANIFEST,PreheatPolicy.layerFor(2_000))
  assertEquals(PreheatPolicy.Layer.MANIFEST,PreheatPolicy.layerFor(7_999))
  assertEquals(PreheatPolicy.Layer.DEEP_PRIMARY,PreheatPolicy.layerFor(8_000))
  assertEquals(PreheatPolicy.Layer.DEEP_PRIMARY,PreheatPolicy.layerFor(19_999))
  assertEquals(PreheatPolicy.Layer.DEEP_SECONDARY,PreheatPolicy.layerFor(20_000))
  assertTrue(PreheatPolicy.deepPrimaryDue(8_000))
  assertTrue(PreheatPolicy.deepSecondaryDue(20_000))
  assertFalse(PreheatPolicy.deepSecondaryDue(19_999))
 }

 @Test fun `4K 只做清单层`() {
  assertTrue(PreheatPolicy.deepAllowed(false))
  assertFalse(PreheatPolicy.deepAllowed(true))
  assertTrue(PreheatPolicy.manifestAllowed(true))
 }

 @Test fun `三层接入：4K 只到第 2 层（1层+2层），非 4K 三层全接入`() {
  assertEquals(
   setOf(PreheatPolicy.LAYER_RACE,PreheatPolicy.LAYER_LIGHT),
   PreheatPolicy.layersFor(isUhd=true),
  )
  assertEquals(
   setOf(PreheatPolicy.LAYER_RACE,PreheatPolicy.LAYER_LIGHT,PreheatPolicy.LAYER_DEEP),
   PreheatPolicy.layersFor(isUhd=false),
  )
  assertTrue(PreheatPolicy.raceAllowed(isUhd=true))
  assertTrue(PreheatPolicy.raceAllowed(isUhd=false))
  assertTrue(PreheatPolicy.lightAllowed(isUhd=true))
  assertTrue(PreheatPolicy.lightAllowed(isUhd=false))
  assertFalse(PreheatPolicy.deepAllowed(isUhd=true))
  assertTrue(PreheatPolicy.deepAllowed(isUhd=false))
 }

 @Test fun `相邻两台预热错开至少 2 秒且不并发`() {
  assertFalse(PreheatPolicy.manifestOppositeDue(3_999))
  assertTrue(PreheatPolicy.manifestOppositeDue(4_000))
  assertEquals(2_000L,PreheatPolicy.staggerRemaining(1_000,1_000))
  assertEquals(0L,PreheatPolicy.staggerRemaining(1_000,3_000))
  assertEquals(0L,PreheatPolicy.staggerRemaining(0,500))
 }

 @Test fun `换台窗口在途上限 3 路 平时 2 路`() {
  var now=1_000L
  val budget=PreheatBudget{now}
  budget.onTune(now)
  assertTrue(budget.acquire("a",now))
  assertTrue(budget.acquire("b",now))
  assertTrue(budget.acquire("c",now))
  assertFalse(budget.acquire("d",now))
  budget.release();budget.release();budget.release()
  now+=PreheatBudget.TUNE_WINDOW_MS+1
  assertTrue(budget.acquire("a",now))
  assertTrue(budget.acquire("b",now))
  assertFalse(budget.acquire("c",now))
 }

 @Test fun `最近十次换台方向统计主方向`() {
  val history=ZapDirectionHistory()
  assertEquals(1,history.dominantDirection(1))
  assertEquals(-1,history.dominantDirection(-1))
  repeat(6){history.record(-1)}
  repeat(4){history.record(1)}
  assertEquals(-1,history.dominantDirection(1))
  repeat(10){history.record(1)}
  assertEquals(1,history.dominantDirection(-1))
  assertEquals(10,history.size())
 }

 @Test fun `等边界不超过半秒级 不忙等`() {
  val gap=PreheatPolicy.untilNextBoundary(3_100)
  assertTrue("gap=$gap",gap in 50..2_000)
 }

 @Test fun `每台 6 次接触封顶`() {
  var now=1_000L
  val budget=PreheatBudget{now}
  repeat(6){assertTrue(budget.acquire("c1",now));budget.release()}
  assertEquals(6,budget.channelContacts("c1"))
  assertFalse(budget.acquire("c1",now))
  assertTrue(budget.canContact("c2",now))
 }

 @Test fun `每分钟 12 次接触封顶`() {
  var now=1_000L
  val budget=PreheatBudget{now}
  var granted=0
  repeat(12){
   // 在途名额只有 2，取到就立刻还
   if(budget.acquire("c${it}",now)){granted++;budget.release()}
  }
  assertEquals(12,granted)
  assertFalse(budget.acquire("cX",now))
  now+=PreheatBudget.WINDOW_MS+1
  assertTrue(budget.acquire("cY",now))
 }

 @Test fun `在途不超过 2 路`() {
  val now=5_000L
  val budget=PreheatBudget{now}
  assertTrue(budget.acquire("a",now))
  assertTrue(budget.acquire("b",now))
  assertFalse(budget.acquire("c",now))
  assertEquals(2,budget.inFlightCount())
  budget.release()
  assertTrue(budget.acquire("c",now))
 }

 @Test fun `真播并发成功三次放宽到 2 遇 429 立刻减半`() {
  var now=10_000L
  val budget=PreheatBudget{now}
  assertEquals(1,budget.deepLimit)
  repeat(3){budget.noteDeepSuccess()}
  assertEquals(2,budget.deepLimit)
  budget.noteThrottle(now)
  assertEquals(1,budget.deepLimit)
  assertTrue(budget.cooling(now))
  assertFalse(budget.canStartDeep(now))
  now+=PreheatBudget.WINDOW_MS+1
  assertFalse(budget.cooling(now))
  assertTrue(budget.canStartDeep(now))
 }

 @Test fun `竞速与预热共用全局每分钟 12 次额度`() {
  GatewayContactBudget.reset()
  var now=1_000L
  val budget=PreheatBudget(GatewayContactBudget.window){now}
  assertTrue(GatewayContactBudget.tryReserve(2,now))
  repeat(10){assertTrue(budget.acquire("c${it}",now));budget.release()}
  assertEquals(12,GatewayContactBudget.countLastMinute(now))
  assertFalse(budget.acquire("cX",now))
  assertFalse(GatewayContactBudget.tryReserve(1,now))
  assertEquals(12,GatewayContactBudget.countLastMinute(now))
  now+=PreheatBudget.WINDOW_MS+1
  assertTrue(GatewayContactBudget.tryReserve(2,now))
  GatewayContactBudget.reset()
 }

 @Test fun `换台清掉上一台计数`() {
  val now=1_000L
  val budget=PreheatBudget{now}
  repeat(6){assertTrue(budget.acquire("old",now));budget.release()}
  budget.onTune()
  assertEquals(0,budget.channelContacts("old"))
  // 分钟额度是全局的，换台不重置，避免换台绕开每分钟上限。
  assertEquals(6,budget.contactsLastMinute(now))
 }

 @Test fun `耗时账本只统计成功样本 且不作为判死依据`() {
  val book=RouteTimingBook()
  book.record("r1",120,900,true)
  book.record("r1",130,1_100,true)
  book.record("r1",5_000,-1,false)
  assertEquals(1_100,book.medianFirstFrame("r1"))
  assertEquals(3,book.samples("r1").size)
  assertEquals(-1,book.medianFirstFrame("r2"))
 }

 @Test fun `首包中位数要够 3 个样本才给结论`() {
  val book=RouteTimingBook()
  book.record("r1",400,900,true)
  book.record("r2",500,900,true)
  assertEquals(-1,book.typicalFirstByte())
  book.record("r3",600,900,true)
  assertEquals(500,book.typicalFirstByte())
 }
}