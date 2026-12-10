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
import com.nexttv.hasMediaExtension
import com.nexttv.resolveStream

internal class PlaybackSourceFactory(
 private val app: App,
 private val transfer: TransferListener,
 private val isCurrent: (String, Int, Long?) -> Boolean,
) {
 suspend fun create(channel:Channel,index:Int,replay:Program?=null,onPreloadHttpFailure:((Exception)->Unit)?=null,chargeQuota:Boolean=true):androidx.media3.exoplayer.source.MediaSource{
  val route=channel.playbackRoutes[index]
  val src=app.channels.sources.firstOrNull{it.id==route.sourceId}
  val headers=playbackHeaders(src,app.prefs.defaultUserAgent,app.prefs.defaultReferer,route.headers)
  val ua=playbackUserAgent(headers,app.prefs.defaultUserAgent)
  if(!com.nexttv.supportsHttpPlayback(route.url))throw UnsupportedPlaybackProtocol()
  if(app.prefs.httpsOnly&&!route.url.startsWith("https://",true))throw HttpsRequired()
  val hasCredentialHeaders=headers.keys.any{!it.equals("User-Agent",true)}
  val address=replay?.let{replayAddress(route,it,System.currentTimeMillis())}?:route.url
  // A gateway may answer an extension-less live URL with a 200 that is actually
  // an HLS playlist or a plain-text rejection. Sniff it once (512 B, sequential,
  // no extra concurrency) instead of trusting the URL shape: feeding a playlist
  // to a progressive TS source is what produced 「不支持该媒体或清单格式」.
  val sniff=hasCredentialHeaders||!hasMediaExtension(address)
  // 落台是前台请求：先向全局网关额度申请一条，窗口满时等待而不是硬顶。
  // key 用频道 id，窗口内同一个频道的重复解析（回看、重试）不占新额度。
  //
  // 预热（PlaybackPreloader）自己已经按 WARM 档领过额度，调用时传 chargeQuota=false：
  // 否则它会以「前台」身份再占一条，把用户真正按键的落台堵在窗口门口——这曾
  // 是「开了换台预加载之后越换越卡」的根因。
  val resolved=resolveStream(address,headers,app.prefs.httpsOnly,probe=sniff,quotaKey=channel.id.takeIf{chargeQuota})
  resolved.notice?.let{throw StreamNotMediaException(it)}
  if(app.prefs.httpsOnly&&!resolved.url.startsWith("https://",true))throw HttpsRequired()
  val expectedReplay=replay?.start
  val http=DefaultHttpDataSource.Factory().setUserAgent(ua).setAllowCrossProtocolRedirects(!app.prefs.httpsOnly&&!hasCredentialHeaders).setDefaultRequestProperties(emptyMap()).setConnectTimeoutMs(8000).setReadTimeoutMs(10000)
  http.setTransferListener(object:androidx.media3.datasource.TransferListener {
   override fun onTransferInitializing(s:androidx.media3.datasource.DataSource,d:androidx.media3.datasource.DataSpec,n:Boolean){}
   override fun onTransferStart(s:androidx.media3.datasource.DataSource,d:androidx.media3.datasource.DataSpec,n:Boolean){}
   override fun onTransferEnd(s:androidx.media3.datasource.DataSource,d:androidx.media3.datasource.DataSpec,n:Boolean){}
   override fun onBytesTransferred(s:androidx.media3.datasource.DataSource,d:androidx.media3.datasource.DataSpec,n:Boolean,bytes:Int){if(isCurrent(channel.id,index,expectedReplay))transfer.onBytesTransferred(s,d,n,bytes)}
  })
  val factory=DefaultMediaSourceFactory(OriginScopedHttpDataSourceFactory(http,resolved.url,headers))
  // 关键（r40）：媒体源内部不再重试。media3 默认 minLoadableRetryCount=3，
  // 一次 503 会在 2 s 内变成 4 条请求打在同一个客户端上，转发层把它当并发/洪水
  // 直接回 503，越重试越坏——手机日志里出现过同一个台每秒 2 条、持续 20 s 的风暴。
  // 但不能是 0：0 次重试会让播放列表刷新退化成「失败即刻重来」，实测 1 s 内打 2 条、
  // 令人以为是洪水。2 次 + 1 s/2 s 退避是既能自愈又不放大流量的档位，
  // 真正的跳台由会话层的 busy-retry 决定。
  factory.setLoadErrorHandlingPolicy(object:androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy(2){
   override fun getRetryDelayMsFor(info:androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy.LoadErrorInfo):Long {
    if(!isConfirmedPreloadFailure(info.exception))return super.getRetryDelayMsFor(info)
    onPreloadHttpFailure?.invoke(info.exception)
    return C.TIME_UNSET
   }
  })
  return factory.createMediaSource(MediaItem.Builder().setMediaId("${channel.id}:$index:${System.nanoTime()}").setUri(resolved.url).setMimeType(resolved.mime).build())
 }
}

internal fun isConfirmedPreloadFailure(error:Throwable):Boolean =
  generateSequence(error){it.cause}.take(12).any {
   val status=when(it){
    is androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException->it.responseCode
    is com.nexttv.StreamHttpStatusException->it.status
    else->null
   }
   status==404||status==410
  }
