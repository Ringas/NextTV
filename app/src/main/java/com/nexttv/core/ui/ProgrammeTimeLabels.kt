// SPDX-License-Identifier: GPL-3.0-only
package com.nexttv.core.ui

import java.text.SimpleDateFormat
import java.time.ZoneId
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/** DateFormat is mutable: reuse per thread, and invalidate after locale/time-zone changes. */
internal object ProgrammeTimeLabels {
 private data class Formats(val locale:Locale,val zone:String,val time:SimpleDateFormat)
 private val local=ThreadLocal<Formats>()
 /**
  * 时区必须由调用方给定，不能偷懒读 TimeZone.getDefault()：
  * 节目单的时区来自源配置，设备系统时区不一定是同一个（CI 跑在 UTC 上就会暴露成
  * 「09:00 的节目显示成 01:00」）。缓存键带上 zone，交叉使用也只是重建一次。
  */
 private fun formats(zoneId:String):Formats {
  val locale=Locale.getDefault()
  val saved=local.get()
  if(saved!=null&&saved.locale==locale&&saved.zone==zoneId)return saved
  return Formats(locale,zoneId,SimpleDateFormat("HH:mm",locale).apply{timeZone=TimeZone.getTimeZone(zoneId)}).also{local.set(it)}
 }
 fun time(millis:Long)=time(millis,ZoneId.systemDefault())
 fun time(millis:Long,zone:ZoneId)=formats(zone.id).time.format(Date(millis))
}