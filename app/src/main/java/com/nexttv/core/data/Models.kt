// SPDX-License-Identifier: GPL-3.0-only
// Next TV — Compose for TV implementation.
package com.nexttv.core.data

import java.util.Locale

data class ChannelRoute(val url: String, val sourceId: String, val originalId: String, val catchup:String="", val catchupSource:String="", val catchupDays:Int?=null,val headers:Map<String,String> = emptyMap(),val tvgId:String="",val channelName:String="", val resolution:String=""){
    /** SHA-256 of source/url/headers; safe for logs, journals and SharedPreferences. */
    val healthKey: String by lazy(LazyThreadSafetyMode.NONE) { RouteKeys.of(this) }
    /** Declared pixels (`3840x2160` -> 8294400); 0 when the playlist declared none. */
    val routePixels: Long by lazy(LazyThreadSafetyMode.NONE) { resolutionPixels(resolution) }
}

/** 一个直播频道；合并身份保留首条 ID，线路保留各自源配置。 */
data class Channel(
    val id: String,
    val name: String,
    val tvgId: String,
    val logo: String,
    val group: String,
    val url: String,
    val sourceId: String,
    val number: Int = 0,
    val routes: List<ChannelRoute> = emptyList(),
    val catchup:String="", val catchupSource:String="", val catchupDays:Int?=null, val headers:Map<String,String> = emptyMap(), val resolution:String=""
) {
    val playbackRoutes: List<ChannelRoute> get() = routes.ifEmpty { listOf(ChannelRoute(url, sourceId, id,catchup,catchupSource,catchupDays,headers,tvgId,name,resolution)) }

    val groupName: String
        get() = group.ifBlank { DEFAULT_GROUP }

    companion object {
        const val DEFAULT_GROUP = "未分组"
    }
}

/** 播放源。kind = url 表示远程订阅地址，file 表示本地导入的文件 */
data class Source(
    val id: String,
    val name: String,
    val url: String,
    val kind: String = KIND_URL,
    val epgUrl: String = "",
    val userAgent: String = "",
    val referer: String = "",
    /** 自定义请求头，每行 "Key: Value" */
    val headers: String = "",
    val enabled: Boolean = true,
    val autoUpdate: Boolean = true,
    val channelCount: Int = 0,
    /** 最近一次解析被跳过的非 HTTP(S) 频道数 */
    val unsupportedCount: Int = 0,
    /** 最近一次解析发现并丢弃的重复条目（同流或同名同地址）。 */
    val duplicateCount: Int = 0,
    val lastUpdate: Long = 0L,
    val lastError: String = ""
) {
    val isFile: Boolean get() = kind == KIND_FILE

    companion object {
        const val KIND_URL = "url"
        const val KIND_FILE = "file"
    }
}

/**
 * Pixels declared by a playlist row (`3840x2160`, `1920×1080`, `1080p`, `4K`).
 *
 * Used only to keep route racing inside one quality tier: a 4-route channel is
 * usually 2160p + 1080p + 720p + a backup, not four equal backups, so picking
 * the fastest route blindly would trade picture quality for speed.
 */
internal fun resolutionPixels(declared: String): Long {
    val text = declared.trim().lowercase(Locale.ROOT)
    if (text.isEmpty()) return 0L
    val match = Regex("(\\d{3,5})\\s*[x×*]\\s*(\\d{3,5})").find(text)
    if (match != null) {
        val width = match.groupValues[1].toLongOrNull() ?: 0L
        val height = match.groupValues[2].toLongOrNull() ?: 0L
        if (width > 0 && height > 0) return width * height
    }
    return when {
        "2160p" in text || "4k" in text || "uhd" in text -> 3840L * 2160L
        "1440p" in text -> 2560L * 1440L
        "1080p" in text || "fhd" in text -> 1920L * 1080L
        "720p" in text -> 1280L * 720L
        "576p" in text -> 1024L * 576L
        "480p" in text -> 854L * 480L
        else -> 0L
    }
}

/** 节目单中的一条节目 */
data class Program(
    val channelKey: String,
    val title: String,
    val desc: String,
    val start: Long,
    val stop: Long,
    val guideSourceIds: List<String> = emptyList(),
)
