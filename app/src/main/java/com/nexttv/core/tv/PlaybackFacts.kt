package com.nexttv.core.tv

import com.nexttv.resolutionLabel
import com.nexttv.audioChannelLabel
import com.nexttv.videoCodecLabel
import com.nexttv.transferRateLabel

/** One owner for each visible technical fact. No raw MIME/debug state in the viewing UI. */
internal fun playbackFacts(routeCount:Int,routeIndex:Int,height:Int,mime:String?,channels:Int,bytesPerSecond:Long?):List<String> = buildList {
 if(routeCount>1)add("线路 ${routeIndex+1}/$routeCount")
 if(height>0)add(resolutionLabel(height))
 videoCodecLabel(mime)?.let{add(it)}
 if(channels>0)add(audioChannelLabel(channels))
 if(bytesPerSecond!=null&&bytesPerSecond>=0)add(transferRateLabel(bytesPerSecond,showBytes=false))
}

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
