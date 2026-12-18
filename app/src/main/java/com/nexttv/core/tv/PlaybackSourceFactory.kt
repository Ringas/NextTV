// SPDX-License-Identifier: GPL-3.0-only
@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
package com.nexttv.core.tv

import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.TransferListener
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import com.nexttv.core.App
import com.nexttv.core.data.Channel
import com.nexttv.core.data.Program
import com.nexttv.core.data.playbackHeaders
import com.nexttv.core.data.playbackUserAgent
import com.nexttv.core.data.replayAddress
import com.nexttv.ResolvedStream
import com.nexttv.StreamFormatGuard
import com.nexttv.resolveStream

internal class PlaybackSourceFactory(
 private val app: App,
 private val transfer: TransferListener,
 private val isCurrent: (String, Int, Long?) -> Boolean,
) {
 suspend fun create(channel:Channel,index:Int,replay:Program?=null,onPreloadHttpFailure:((Exception)->Unit)?=null):androidx.media3.exoplayer.source.MediaSource{
  val route=channel.playbackRoutes[index]
  val src=app.channels.sources.firstOrNull{it.id==route.sourceId}
  val headers=playbackHeaders(src,app.prefs.defaultUserAgent,app.prefs.defaultReferer,route.headers)
  val ua=playbackUserAgent(headers,app.prefs.defaultUserAgent)
  if(!com.nexttv.supportsHttpPlayback(route.url))throw UnsupportedPlaybackProtocol()
  if(app.prefs.httpsOnly&&!route.url.startsWith("https://",true))throw HttpsRequired()
  val hasCredentialHeaders=headers.keys.any{!it.equals("User-Agent",true)}
  val rawUrl=replay?.let{replayAddress(route,it,System.currentTimeMillis())}?:route.url
  // 上一轮这条线路拿回来的正文不是播放列表时，这次强制探测：跟随 302 找到真正的
  // CDN 清单，避免把一段错误文本原样交给解析器。
  val mustProbe=hasCredentialHeaders||StreamFormatGuard.isSuspect(rawUrl)
  // 没有后缀的地址（网关里整类「数字路径」线路，如 /673168256）不走我们自己的
  // 嗅探：那是「先按 GET 跟一遍 302，再看正文首包像不像清单」，而播放器自己
  // 跟跳（DefaultHttpDataSource）带的是完整头部。两套策略只要有一处不同，就会
  // 出现「探针说能播、解析说不行」，观众看到「无法打开播放源」然后被跳到邻台。
  // 这类线路直接按 HLS 交给播放器，让真正要播的那条链路去决定成败。
  val plainPath=runCatching{java.net.URL(rawUrl).path.lowercase()}.getOrDefault("")
  val knownExt=listOf(".m3u8",".mp4",".ts",".mkv",".mp3",".aac").any{plainPath.endsWith(it)}
  val resolved=if(!knownExt) ResolvedStream(rawUrl,com.nexttv.HLS_MIME)
   else resolveStream(rawUrl,headers,app.prefs.httpsOnly,probe=mustProbe)
  runCatching{android.util.Log.i("ZapResolve","ch=${channel.number} ${channel.name} route=${index+1} probe=$mustProbe mime=${resolved.mime} from=$rawUrl to=${resolved.url}")}
  if(mustProbe&&resolved.mime==null)throw SourceTextError()
  if(app.prefs.httpsOnly&&!resolved.url.startsWith("https://",true))throw HttpsRequired()
  val expectedReplay=replay?.start
 // 读取给到 15 s：4K 高码率弱网下 10 s 无数据就断会误杀可恢复的流；
 // 连接保持 8 s，配合 429/5xx 快速重试与首帧看门狗，不必放大到 20 s。
  val http=DefaultHttpDataSource.Factory().setUserAgent(ua).setAllowCrossProtocolRedirects(!app.prefs.httpsOnly&&!hasCredentialHeaders).setDefaultRequestProperties(emptyMap()).setConnectTimeoutMs(8000).setReadTimeoutMs(15000)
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
   is com.nexttv.StreamHttpStatusException->it.status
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
