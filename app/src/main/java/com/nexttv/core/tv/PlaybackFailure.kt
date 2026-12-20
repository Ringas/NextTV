// SPDX-License-Identifier: GPL-3.0-only
package com.nexttv.core.tv

import androidx.media3.common.PlaybackException
import androidx.media3.datasource.HttpDataSource
import com.nexttv.net.StreamHttpStatusException
import java.net.ConnectException
import java.net.MalformedURLException
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLException

internal class UnsupportedPlaybackProtocol : IllegalArgumentException()
internal class HttpsRequired : IllegalArgumentException()

/**
 * 源返回 200 但正文不是播放列表（网关的"投屏来源暂不可用""江苏卫视链接请求失败"之类
 * 文本/JSON）。这既不是设备能力问题，也不是线路永久失效，属于源侧瞬时状态，
 * 重试同一线路通常就能恢复。
 */
internal class SourceTextError : IllegalArgumentException()

private val UNSUPPORTED_DEVICE_ERRORS = setOf(
    PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED,
    PlaybackException.ERROR_CODE_PARSING_MANIFEST_UNSUPPORTED,
    PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
    PlaybackException.ERROR_CODE_DECODER_QUERY_FAILED,
    PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES,
    PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED,
)

internal fun isUnsupportedDeviceErrorCode(code: Int): Boolean = code in UNSUPPORTED_DEVICE_ERRORS

/**
 * 连接层直接不通：地址没人应答、域名解不出、网络不可达。
 *
 * 重试同一个地址是白等（实测一次白等 8 秒才报「无法连接到播放源」），所以它该像
 * 硬失败一样放行跳台；但它又不足以证明「这条线路坏了」——网关可能只是刚才拒了一下，
 * 拉进隐藏组反而会把好线路藏掉。所以它单独成一类，两处分开用。
 */
internal fun isUnreachableRoute(error: Throwable): Boolean =
    generateSequence(error) { it.cause }.take(12).any {
        it is ConnectException || it is UnknownHostException || it is NoRouteToHostException
    }

/** Route-level evidence that retrying the same URL will not help right now. */
internal fun isDefinitiveRouteFailure(error: Throwable): Boolean {
    val causes = generateSequence(error) { it.cause }.take(12).toList()
    val status = causes.firstNotNullOfOrNull {
        when (it) {
            is HttpDataSource.InvalidResponseCodeException -> it.responseCode
            is StreamHttpStatusException -> it.status
            else -> null
        }
    }
    if (status == 401 || status == 403 || status == 404 || status == 410) return true
    // A container/manifest that this device cannot parse, or a codec it cannot
    // decode, cannot be fixed by retrying the same URL. Treat it as a definitive
    // route failure so auto-switch may keep looking at the next channels instead
    // of stopping after one "soft" hop and claiming the lineup is empty.
    val unsupported = causes.filterIsInstance<PlaybackException>().any {
        isUnsupportedDeviceErrorCode(it.errorCode)
    }
    if (unsupported) return true
    return causes.any { it is UnsupportedPlaybackProtocol || it is MalformedURLException }
}

internal fun playbackFailureMessage(error: Throwable, playerErrorCode: Int? = null): String {
    val causes = generateSequence(error) { it.cause }.take(8).toList()
    val status = causes.firstNotNullOfOrNull {
        when (it) {
            is HttpDataSource.InvalidResponseCodeException -> it.responseCode
            is StreamHttpStatusException -> it.status
            else -> null
        }
    }
    if (status != null) {
        val reason = when (status) {
            401 -> "线路需要登录验证"
            403 -> "线路拒绝访问"
            404, 410 -> "线路地址已失效"
            429 -> "请求过于频繁，请稍后重试"
            in 500..599 -> "源站异常，请稍后重试"
            else -> "线路返回异常状态"
        }
        return "$reason（HTTP $status）"
    }
    return when {
        causes.any { it is SourceTextError } -> "线路返回的不是直播清单"
        causes.any { it is HttpsRequired } -> "已开启“仅 HTTPS”，请切换加密线路或关闭该限制"
        causes.any { it is UnsupportedPlaybackProtocol } -> "播放引擎仅支持 HTTP/HTTPS，不支持此线路协议"
        causes.any { it is MalformedURLException } -> "播放地址格式无效"
        causes.any { it is UnknownHostException } -> "无法解析播放源域名"
        causes.any { it is SocketTimeoutException } -> "连接或读取播放源超时"
        causes.any { it is SSLException } -> "播放源 HTTPS 连接失败"
        causes.any { it is ConnectException || it is NoRouteToHostException } -> "无法连接到播放源"
        else -> when (playerErrorCode) {
            PlaybackException.ERROR_CODE_TIMEOUT,
            PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT -> "连接或读取播放源超时"
            PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED -> "无法连接到播放源"
            PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS -> "播放源返回异常状态"
            PlaybackException.ERROR_CODE_IO_INVALID_HTTP_CONTENT_TYPE -> "播放源返回的内容无法播放"
            PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND -> "播放资源不存在"
            PlaybackException.ERROR_CODE_IO_NO_PERMISSION -> "无权访问该播放资源"
            PlaybackException.ERROR_CODE_IO_CLEARTEXT_NOT_PERMITTED -> "设备不允许未加密的 HTTP 连接"
            PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED -> "线路数据不完整或已损坏"
            PlaybackException.ERROR_CODE_PARSING_MANIFEST_MALFORMED -> "线路返回的直播清单无效"
            // 这两码原本说成「当前设备不支持该媒体或清单格式」，把上游给了一段
            // 错误文本、或清单里引用了不认识的封装，全推给了观众的设备。设备
            // 无解码器另有 DECODING_FORMAT_UNSUPPORTED 那条码，这里不该抢它的台词。
            PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED -> "线路封装格式无法解析"
            PlaybackException.ERROR_CODE_PARSING_MANIFEST_UNSUPPORTED -> "线路清单无法解析（可能不是直播流）"
            PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
            PlaybackException.ERROR_CODE_DECODER_QUERY_FAILED,
            PlaybackException.ERROR_CODE_DECODING_FAILED -> "音视频解码失败"
            PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES,
            PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED -> "当前设备不支持此音视频编码"
            PlaybackException.ERROR_CODE_AUDIO_TRACK_INIT_FAILED,
            PlaybackException.ERROR_CODE_AUDIO_TRACK_WRITE_FAILED -> "音频输出失败"
            in 6000..6999 -> "受保护内容无法播放"
            else -> if (playerErrorCode != null) "播放时发生未知错误" else "无法打开播放源"
        }
    }
}

/**
 * 换台失败时该说哪句话。
 *
 * 三个状态必须分开，混在一起就会出现「明明别的线路好好地在播，它却告诉我整台都没救」：
 *  - 这个台只剩一条线路：说这条线路本身的问题，不提「整台」；
 *  - 还有别的线路没被判死：只说这一条不行，请观众换一条；
 *  - 每条线路都走完或已被证实不可播：这才是整台暂时不可用。
 */
internal fun routeFailureMessage(
    routeCount: Int,
    healthySibling: Boolean,
    allProvenDead: Boolean,
    allRoutesTried: Boolean,
    browsing: Boolean,
    searchPaused: Boolean,
    reason: String,
): String = when {
    // 单线路台没有备线也没有可跳的台时，别再说「暂无可用频道」——这台自己的源
    // 这会儿忙而已，说清楚就行。
    routeCount <= 1 && !browsing && !searchPaused -> reason
    healthySibling -> PlaybackSession.MSG_ROUTE_UNAVAILABLE
    allProvenDead || allRoutesTried -> PlaybackSession.MSG_ALL_ROUTES_DEAD
    browsing -> "$reason\n刚刚手动换台，未自动跳转"
    searchPaused -> "自动切换已暂停，可稍后重试\n$reason"
    else -> "$reason\n暂无可用频道"
}
