package com.nexttv.core.data

import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/** 回放地址里的时间戳按中国标准时间解释（与网关一致），不需要 java.time。 */
private val replayZone: TimeZone = TimeZone.getTimeZone("Asia/Shanghai")
private val replayStampFormat = object : ThreadLocal<SimpleDateFormat>() {
    override fun initialValue() = SimpleDateFormat("yyyyMMddHHmmss", Locale.US).apply { timeZone = replayZone }
}
private fun replayStamp(millis: Long): String = replayStampFormat.get()!!.format(Date(millis))
private fun replayFields(millis: Long): Calendar = Calendar.getInstance(replayZone).apply { timeInMillis = millis }

private val replayTokens = listOf(
    "\${(b)yyyyMMddHHmmss}", "\${(e)yyyyMMddHHmmss}", "{utc}", "{utcend}", "{lutc}",
    "{duration}", "{start}", "{end}", "{Y}", "{m}", "{d}", "{H}", "{M}", "{S}"
)

private fun replaySource(route: ChannelRoute): String? {
    val type = route.catchup.lowercase()
    if (type !in setOf("append", "default", "shift")) return null
    val source = route.catchupSource.ifBlank { if (type == "default") "?utc={utc}&lutc={lutc}" else return null }
    if (!source.startsWith("?")) return null
    if (route.catchupDays?.let { it <= 0 } == true) return null
    val remainder = replayTokens.fold(source) { value, token -> value.replace(token, "") }
    return source.takeIf { '{' !in remainder && '}' !in remainder }
}

internal fun supportsReplay(route: ChannelRoute): Boolean = replaySource(route) != null

internal fun preferredReplayRoute(channel: Channel, programme: Program, now: Long): Int {
    val routes = channel.playbackRoutes
    val eligible = routes.indices.filter { replayAddress(routes[it], programme, now) != null }
    return eligible.firstOrNull { routes[it].sourceId in programme.guideSourceIds }
        ?: eligible.firstOrNull() ?: -1
}

/** The supplied gateway's calendar placeholders use China Standard Time. */
fun replayAddress(channel:ChannelRoute, programme:Program, now:Long):String? {
    if(!supportsReplay(channel) || programme.stop>now || programme.stop<=programme.start)return null
    if(channel.catchupDays!=null && (channel.catchupDays<=0 || now-programme.start>channel.catchupDays.toLong()*86400000))return null
    var suffix=replaySource(channel) ?: return null
    val date=replayFields(programme.start)
    val beginStamp=replayStamp(programme.start)
    val endStamp=replayStamp(programme.stop)
    suffix=suffix.replace("\${(b)yyyyMMddHHmmss}",beginStamp)
        .replace("\${(e)yyyyMMddHHmmss}",endStamp)
        .replace("{utcend}",(programme.stop/1000).toString())
        .replace("{utc}",(programme.start/1000).toString())
        .replace("{lutc}",(now/1000).toString())
        .replace("{duration}",((programme.stop-programme.start)/1000).toString())
        .replace("{start}",(programme.start/1000).toString())
        .replace("{end}",(programme.stop/1000).toString())
        .replace("{Y}",date.get(Calendar.YEAR).toString())
        .replace("{m}",(date.get(Calendar.MONTH)+1).toString().padStart(2,'0'))
        .replace("{d}",date.get(Calendar.DAY_OF_MONTH).toString().padStart(2,'0'))
        .replace("{H}",date.get(Calendar.HOUR_OF_DAY).toString().padStart(2,'0'))
        .replace("{M}",date.get(Calendar.MINUTE).toString().padStart(2,'0'))
        .replace("{S}",date.get(Calendar.SECOND).toString().padStart(2,'0'))
    if(suffix.contains('{') || !suffix.startsWith("?"))return null
    val base=channel.url.substringBefore('#')
    return base+(if('?' in base)"&" else "?")+suffix.drop(1)
}
