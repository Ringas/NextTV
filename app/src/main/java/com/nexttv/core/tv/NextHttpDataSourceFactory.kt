// SPDX-License-Identifier: GPL-3.0-only
@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
package com.nexttv.core.tv

import android.net.Uri
import com.nexttv.core.log.LogTags
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.TransferListener
import androidx.media3.datasource.okhttp.OkHttpDataSource
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * 与 [DefaultHttpDataSource.Factory] 签名一致的数据源工厂，内部按
 * `nexttv_http_pool` 开关在两条实现之间切换。
 *
 * 开关关闭时行为与改造前完全相同（{@link DefaultHttpDataSource}），这是回滚基线。
 *
 * 开关打开时，能交给 OkHttp 的 URL 走 OkHttp（共享 [NextHttpClient] 的连接池），
 * 交不出去的（URL 里带 `[LMT]`/`[DEVICE_ID]` 这类模板占位符、解析器不认的）退回
 * [DefaultHttpDataSource]。这批海外源的地址里就带着方括号，不能让它们因为换个
 * HTTP 栈而直接播不了。
 */
internal class NextHttpDataSourceFactory : HttpDataSource.Factory {

    private var userAgent: String? = null
    private var allowCrossProtocolRedirects = true
    private var defaultRequestProperties: Map<String, String> = emptyMap()
    private var connectTimeoutMs = 8_000
    private var readTimeoutMs = 15_000
    private var transferListener: TransferListener? = null

    fun setUserAgent(value: String?): NextHttpDataSourceFactory = apply { userAgent = value }

    fun setAllowCrossProtocolRedirects(value: Boolean): NextHttpDataSourceFactory =
        apply { allowCrossProtocolRedirects = value }

    override fun setDefaultRequestProperties(value: Map<String, String>): NextHttpDataSourceFactory =
        apply { defaultRequestProperties = value }

    fun setConnectTimeoutMs(value: Int): NextHttpDataSourceFactory = apply { connectTimeoutMs = value }

    fun setReadTimeoutMs(value: Int): NextHttpDataSourceFactory = apply { readTimeoutMs = value }

    fun setTransferListener(value: TransferListener?): NextHttpDataSourceFactory =
        apply { transferListener = value }

    override fun createDataSource(): HttpDataSource {
        val plain = plain().createDataSource()
        if (!NextHttpClient.enabled()) return plain
        val ok = ok().createDataSource()
        val okV6 = ok(preferV6 = true).createDataSource()
        return SplittingDataSource(ok, plain, okV6)
    }

    private fun plain(): DefaultHttpDataSource.Factory =
        DefaultHttpDataSource.Factory()
            .setUserAgent(userAgent)
            .setAllowCrossProtocolRedirects(allowCrossProtocolRedirects)
            .setDefaultRequestProperties(defaultRequestProperties)
            .setConnectTimeoutMs(connectTimeoutMs)
            .setReadTimeoutMs(readTimeoutMs)
            .setTransferListener(transferListener)

    private fun ok(preferV6: Boolean = false): OkHttpDataSource.Factory =
        OkHttpDataSource.Factory(
            if (preferV6) NextHttpClient.clientPreferV6(connectTimeoutMs, readTimeoutMs)
            else NextHttpClient.client(
                followSslRedirects = allowCrossProtocolRedirects,
                connectTimeoutMs = connectTimeoutMs,
                readTimeoutMs = readTimeoutMs,
            )
        )
            .setUserAgent(userAgent)
            .setDefaultRequestProperties(defaultRequestProperties)
            .setTransferListener(transferListener)

    /**
     * 请求属性在 open 之前就被上层设置好了（见 OriginScopedHttpDataSourceFactory），
     * 而"用哪个实现"要等到看清 URL 才知道，所以先把属性记下来，选定之后再重放
     * 到目标实现上。
     */
    private class SplittingDataSource(
        private val ok: HttpDataSource,
        private val plain: HttpDataSource,
        private val okV6: HttpDataSource,
    ) : HttpDataSource {

        private var target: HttpDataSource = plain
        private val properties = LinkedHashMap<String, String>()

        override fun open(dataSpec: DataSpec): Long {
            target = if (canUseOkHttp(dataSpec.uri)) ok else plain
            replay()
            return try {
                target.open(dataSpec)
            } catch (e: HttpDataSource.InvalidResponseCodeException) {
                // 403 只在「同一个 URL 走 IPv4 边缘被拒」时才值得再试一次 IPv6：
                // 实测 CCTV 系 CDN 同一 token，v4 返回 403、v6 返回 200（见 AdaptiveDns）。
                // 重试成功后这个 host 会记住走 IPv6，后续分片不再抽签。
                if (e.responseCode != 403 || target !== ok) throw e
                val host = dataSpec.uri.host ?: throw e
                if (!AdaptiveDns.preferV6For(host)) throw e
                runCatching { android.util.Log.w(LogTags.CONN, "403-v6-retry host=$host") }
                NextHttpClient.evictIdle()
                runCatching { target.close() }
                target = okV6
                replay()
                target.open(dataSpec)
            }
        }

        private fun replay() {
            target.clearAllRequestProperties()
            properties.forEach { (name, value) -> target.setRequestProperty(name, value) }
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int =
            target.read(buffer, offset, length)

        override fun close() = target.close()

        override fun getUri(): Uri? = target.uri

        override fun getResponseCode(): Int = target.responseCode

        override fun getResponseHeaders(): Map<String, List<String>> = target.responseHeaders

        override fun setRequestProperty(name: String, value: String) {
            properties[name] = value
            target.setRequestProperty(name, value)
        }

        override fun clearRequestProperty(name: String) {
            properties.remove(name)
            ok.clearRequestProperty(name)
            plain.clearRequestProperty(name)
        }

        override fun clearAllRequestProperties() {
            properties.clear()
            ok.clearAllRequestProperties()
            plain.clearAllRequestProperties()
        }

        override fun addTransferListener(transferListener: TransferListener) {
            ok.addTransferListener(transferListener)
            plain.addTransferListener(transferListener)
        }
    }
}

/**
 * OkHttp 的 URL 解析比 Android 的 Uri 严格：带 `[]` 的查询串能过 Uri，过不了
 * HttpUrl。解析不了的一律留在原实现上，宁可放弃复用，也不能让一个台播不出来。
 *
 * 只放 `https` 进 OkHttp。国内台走 `192.168.9.115:1905` 的明文网关，TCP 三次握手
 * 不足 1 ms，没有可复用的握手成本；真换栈只会多付拦截器链与请求构建的开销
 * （2026-12-19 手机 A/B：ff 中位 949 → 1509 ms，方向为负）。闸在这里，明文台走
 * 原始 [DefaultHttpDataSource]，行为与改造前逐字节一致。
 */
internal fun canUseOkHttp(uri: Uri): Boolean = poolEligible(uri.toString())

/** 与 [canUseOkHttp] 同一判据，抽出来是为了能在 JVM 单测里跑（Uri 会 not mocked）。 */
internal fun poolEligible(url: String): Boolean {
    if (!url.startsWith("https://", ignoreCase = true)) return false
    return url.toHttpUrlOrNull() != null
}