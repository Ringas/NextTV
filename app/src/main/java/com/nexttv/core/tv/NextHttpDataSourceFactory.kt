// SPDX-License-Identifier: GPL-3.0-only
@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
package com.nexttv.core.tv

import android.net.Uri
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
        return SplittingDataSource(ok, plain)
    }

    private fun plain(): DefaultHttpDataSource.Factory =
        DefaultHttpDataSource.Factory()
            .setUserAgent(userAgent)
            .setAllowCrossProtocolRedirects(allowCrossProtocolRedirects)
            .setDefaultRequestProperties(defaultRequestProperties)
            .setConnectTimeoutMs(connectTimeoutMs)
            .setReadTimeoutMs(readTimeoutMs)
            .setTransferListener(transferListener)

    private fun ok(): OkHttpDataSource.Factory =
        OkHttpDataSource.Factory(
            NextHttpClient.client(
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
    ) : HttpDataSource {

        private var target: HttpDataSource = plain
        private val properties = LinkedHashMap<String, String>()

        override fun open(dataSpec: DataSpec): Long {
            target = if (canUseOkHttp(dataSpec.uri)) ok else plain
            target.clearAllRequestProperties()
            properties.forEach { (name, value) -> target.setRequestProperty(name, value) }
            return target.open(dataSpec)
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
 */
private fun canUseOkHttp(uri: Uri): Boolean {
    val scheme = uri.scheme?.lowercase()
    if (scheme != "http" && scheme != "https") return false
    return uri.toString().toHttpUrlOrNull() != null
}