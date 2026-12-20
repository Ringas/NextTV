package com.nexttv.core.tv

import com.nexttv.format.resolutionLabel
import com.nexttv.format.audioChannelLabel
import com.nexttv.format.transferRateLabel

/** Compact identity row: route, resolution, audio channels, actual receive speed.
 *  The route badge is always concrete once the channel has any route at all — the
 *  viewer needs "2/2" to know how many routes exist and which one is in use. Only a
 *  channel with zero routes gets a dash; resolution/audio/speed keep their own dash
 *  until the player actually reports them. */
internal fun playbackIdentityFacts(routeCount:Int,routeIndex:Int,height:Int,channels:Int,bytesPerSecond:Long?):List<String> = listOf(
 routeBadge(routeCount,routeIndex),resolutionLabel(height),audioChannelLabel(channels),transferRateLabel(bytesPerSecond)
)

internal fun routeBadge(routeCount:Int,routeIndex:Int):String {
 val total = routeCount.coerceAtLeast(0)
 if (total <= 0) return "—"
 return "${routeIndex.coerceIn(0,total-1)+1}/$total"
}
