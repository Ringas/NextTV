// SPDX-License-Identifier: GPL-3.0-only
package com.nexttv.core.data

/** One recovery pass per channel: each alternate once; a sole route gets one retry. */
class RouteRecovery {
 private val attempted=mutableSetOf<Int>()
 private var retriedSingle=false
 fun reset(index:Int){attempted.clear();attempted+=index;retriedSingle=false}
 fun next(count:Int,current:Int):Int? {
  if(count==1){if(retriedSingle)return null;retriedSingle=true;return 0}
  for(step in 1 until count){val i=(current+step)%count;if(attempted.add(i))return i}
  return null
 }

 /**
  * 换线路时的画质顺序：同档 → 降档 → 未知档 → 升档（兜底）。
  *
  * 顺序轮转的问题是：1080p 挂了可能被换到同台的 720p，而同台其实还有另一条
  * 1080p，所以先按画质分档走。但「能播」优先于「画质」：同档、降档、未知档都
  * 没有可用备线时，宁可抬一档也要先把画面给出来——整台判死远比画质差严重。
  * 未知档（源没声明分辨率）不参与分档比较，排在已知档之后试。
  *
  * 历史教训：曾把「绝不往上跳」当硬约束，结果「1080p 主线路 + 未声明备线」的
  * 频道一条线路失败就整台判死（CCTV1 实测：route=1/2 只试了第 1 条，709 ms 后
  * 直接跳台）。
  */
 fun nextPreferSameTier(routes:List<ChannelRoute>,current:Int):Int? {
  val cur=routes.getOrNull(current)?.routePixels?:0L
  if(cur<=0L)return next(routes.size,current)
  for(i in routes.indices){
   if(i==current)continue
   if(routes[i].routePixels==cur&&attempted.add(i))return i
  }
  val lower=routes.indices.filter{i->routes[i].routePixels in 1L until cur}.sortedByDescending{routes[it].routePixels}
  for(i in lower)if(attempted.add(i))return i
  // 备线档位未知（0）不等于"更高档"，只是源没声明：同档与降档都落空时仍要试一次，
  // 否则「声明 1080p 的主线路 + 未声明的备线」会因一条线路失败就整台判死
  // （CCTV1 实测：route=1/2 只试了第 1 条，709 ms 后直接跳台）。
  for(step in 1 until routes.size){
   val i=(current+step)%routes.size
   if(routes[i].routePixels==0L&&attempted.add(i))return i
  }
  // 兜底抬档：能播优先于画质。同档、降档、未知档都没得选时，宁可上档也要出画面。
  val higher=routes.indices.filter{i->i!=current&&routes[i].routePixels>cur}.sortedBy{routes[it].routePixels}
  for(i in higher)if(attempted.add(i))return i
  return null
 }
}
