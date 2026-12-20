// SPDX-License-Identifier: GPL-3.0-only
@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
package com.nexttv.core.tv

import com.nexttv.core.log.LogTags

import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.datasource.TransferListener
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import com.nexttv.core.App
import com.nexttv.core.data.Channel
import com.nexttv.core.data.Program
import com.nexttv.core.data.playbackHeaders
import com.nexttv.core.data.playbackUserAgent
import com.nexttv.core.data.replayAddress
import com.nexttv.net.ResolvedStream
import com.nexttv.net.StreamFormatGuard
import com.nexttv.net.resolveStream

/**
 * 局域网明文地址（私有 IP / 回环）。对这类地址做一次探测只花一个局域网 RTT，
 * 拿到的却是「这条线路的正文到底是不是清单」这个确定性答案，所以值得探。
 * 走公网的 https 台不在此列：那里一次探测要多付一次 TLS 握手（实测 0.6–10.8 s
 * 波动），代价远大于收益。
 */
internal fun isLanHttp(url: String): Boolean {
    if (!url.startsWith("http://", true)) return false
    val host = runCatching { java.net.URI(url).host }.getOrNull() ?: return false
    if (host == "localhost" || host.startsWith("127.")) return true
    if (host.startsWith("192.168.") || host.startsWith("10.")) return true
    if (host.startsWith("172.")) {
        val second = host.split('.').getOrNull(1)?.toIntOrNull() ?: return false
        return second in 16..31
    }
    return false
}

internal class PlaybackSourceFactory(
 private val app: App,
 private val transfer: TransferListener,
 private val isCurrent: (String, Int, Long?) -> Boolean,
 /** 本轮解析出的最终地址（可能是 cast 通道），会话据此判断这次失败该记在哪条路上。 */
 internal val onResolved: (String, String) -> Unit = { _, _ -> },
) {
 suspend fun create(channel:Channel,index:Int,replay:Program?=null,onPreloadHttpFailure:((Exception)->Unit)?=null):androidx.media3.exoplayer.source.MediaSource{
  val route=channel.playbackRoutes[index]
  // 缓存里的频道不一定刚被解析过（冷启动直接读缓存），这里补一次「地址形状」登记：
  // 兜底找兄弟出口要用它，纯字符串运算，不发请求。
  channel.playbackRoutes.forEach{runCatching{SiblingMounts.learn(it.url)}}
  val src=app.channels.sources.firstOrNull{it.id==route.sourceId}
  val headers=playbackHeaders(src,app.prefs.defaultUserAgent,app.prefs.defaultReferer,route.headers)
  val ua=playbackUserAgent(headers,app.prefs.defaultUserAgent)
  if(!com.nexttv.net.supportsHttpPlayback(route.url))throw UnsupportedPlaybackProtocol()
  if(app.prefs.httpsOnly&&!route.url.startsWith("https://",true))throw HttpsRequired()
  val hasCredentialHeaders=headers.keys.any{!it.equals("User-Agent",true)}
  val rawUrl=replay?.let{replayAddress(route,it,System.currentTimeMillis())}?:route.url
  // 上一轮这条线路拿回来的正文不是播放列表时，这次强制探测：跟随 302 找到真正的
  // CDN 清单，避免把一段错误文本原样交给解析器。内网网关地址也强制探测：那只是
  // 一个局域网 RTT（实测 3–5 ms），却能把「网关把上游 403 包装成 200 + 错误正文」
  // 当场认出来，省掉「播放器撞一次、整体重建一次」的两三秒——CCTV16 5.7 秒起播
  // 里有一半是这么浪费掉的。
  val mustProbe=hasCredentialHeaders||StreamFormatGuard.isSuspect(rawUrl)||isLanHttp(rawUrl)
  // 没有后缀的地址（网关里整类「数字路径」线路，如 /673168256）不走我们自己的
  // 嗅探：那是「先按 GET 跟一遍 302，再看正文首包像不像清单」，而播放器自己
  // 跟跳（DefaultHttpDataSource）带的是完整头部。两套策略只要有一处不同，就会
  // 出现「探针说能播、解析说不行」，观众看到「无法打开播放源」然后被跳到邻台。
  // 这类线路直接按 HLS 交给播放器，让真正要播的那条链路去决定成败。
  val plainPath=runCatching{java.net.URL(rawUrl).path.lowercase()}.getOrDefault("")
  val knownExt=listOf(".m3u8",".mp4",".ts",".mkv",".mp3",".aac").any{plainPath.endsWith(it)}
  val resolved=if(!knownExt) ResolvedStream(rawUrl,com.nexttv.net.HLS_MIME)
   else resolveStream(rawUrl,headers,app.prefs.httpsOnly,probe=mustProbe)
  runCatching{android.util.Log.i(LogTags.RESOLVE,"ch=${channel.number} ${channel.name} route=${index+1} probe=$mustProbe mime=${resolved.mime} from=$rawUrl to=${resolved.url}")}
  if(mustProbe&&resolved.mime==null)throw SourceTextError()
  // playbackRoutes 里存的永远是 m3u 给的原地址（relay），cast 替换只发生在这一次
  // 解析里，不会回写。所以在这里记：解析出真清单就说明这条 cast 通道是通的，
  // 下次进同一个台可以直接用，不必再撞一次 relay 的假 200。
  if(com.nexttv.net.SiblingFallback.isSibling(resolved.url))com.nexttv.net.SiblingFallback.remember(channel.id,resolved.url)
  onResolved(channel.id,resolved.url)
  if(app.prefs.httpsOnly&&!resolved.url.startsWith("https://",true))throw HttpsRequired()
  val expectedReplay=replay?.start
 // 读取给到 15 s：4K 高码率弱网下 10 s 无数据就断会误杀可恢复的流；
 // 连接保持 8 s，配合 429/5xx 快速重试与首帧看门狗，不必放大到 20 s。
  val http=NextHttpDataSourceFactory().setUserAgent(ua).setAllowCrossProtocolRedirects(!app.prefs.httpsOnly&&!hasCredentialHeaders).setDefaultRequestProperties(emptyMap()).setConnectTimeoutMs(8000).setReadTimeoutMs(15000)
  http.setTransferListener(object:androidx.media3.datasource.TransferListener {
   override fun onTransferInitializing(s:androidx.media3.datasource.DataSource,d:androidx.media3.datasource.DataSpec,n:Boolean){}
   override fun onTransferStart(s:androidx.media3.datasource.DataSource,d:androidx.media3.datasource.DataSpec,n:Boolean){}
   override fun onTransferEnd(s:androidx.media3.datasource.DataSource,d:androidx.media3.datasource.DataSpec,n:Boolean){}
   override fun onBytesTransferred(s:androidx.media3.datasource.DataSource,d:androidx.media3.datasource.DataSpec,n:Boolean,bytes:Int){if(isCurrent(channel.id,index,expectedReplay))transfer.onBytesTransferred(s,d,n,bytes)}
  })
  val factory=DefaultMediaSourceFactory(OriginScopedHttpDataSourceFactory(http,resolved.url,headers))
  // 429/503 这类"源侧瞬时拒绝"在实测里 1 s 内就恢复，最划算的做法是在同一条连接
  // 上悄悄重试两下，而不是让播放器整体报错、再走一次重建。
  factory.setLoadErrorHandlingPolicy(object:androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy(){
   override fun getRetryDelayMsFor(info:androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy.LoadErrorInfo):Long {
    // 预热遇到 404/410 或 429/5xx 立即上抛：429/503 要马上全局止血，不在后台继续重试。
    if(onPreloadHttpFailure!=null&&(isConfirmedPreloadFailure(info.exception)||isGatewayBusyPreloadFailure(info.exception))){
     onPreloadHttpFailure(info.exception);return C.TIME_UNSET
    }
    val status=httpStatus(info.exception)
    if(status==429||(status!=null&&status in 500..599))return if(info.errorCount<=2)300L*info.errorCount else C.TIME_UNSET
    return super.getRetryDelayMsFor(info)
   }
   override fun getMinimumLoadableRetryCount(dataType:Int):Int=if(onPreloadHttpFailure!=null)3 else 4
  })
  return factory.createMediaSource(MediaItem.Builder().setMediaId("${channel.id}:$index:${System.nanoTime()}").setUri(resolved.url).setMimeType(resolved.mime).build())
 }
}

private fun httpStatus(error:Throwable):Int?=
 generateSequence(error){it.cause}.take(12).mapNotNull{it->
  when(it){
   is androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException->it.responseCode
   is com.nexttv.net.StreamHttpStatusException->it.status
   else->null
  }
 }.firstOrNull()
internal fun isConfirmedPreloadFailure(error:Throwable):Boolean {
 val status=httpStatus(error)
 return status==404||status==410
}
/** 预热侧遇到网关忙（429/5xx）要立刻上抛并全局止血。 */
internal fun isGatewayBusyPreloadFailure(error:Throwable):Boolean=
 GatewayCooldown.isGatewayBusyCode(httpStatus(error))
