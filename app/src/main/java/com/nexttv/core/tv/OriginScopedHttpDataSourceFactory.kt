// SPDX-License-Identifier: GPL-3.0-only
@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
package com.nexttv.core.tv

import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.TransferListener
import com.nexttv.sameHttpOrigin

/**
 * Credentials are scoped to the origin they were configured for. Every open
 * request (playlist, playlist segment, retry) gets headers only when its URI
 * still points at that origin; a cross-host segment or redirect never sees them.
 */
internal class OriginScopedHttpDataSourceFactory(
    private val inner: HttpDataSource.Factory,
    private val allowedOriginUrl: String,
    private val headers: Map<String, String>,
) : HttpDataSource.Factory {
    override fun createDataSource(): HttpDataSource {
        val delegate = inner.createDataSource()
        android.util.Log.w("NextTVHttp","create th=${Thread.currentThread().name} origin=${allowedOriginUrl.substringAfterLast('/').take(24)}")
        return object : HttpDataSource {
            override fun open(dataSpec: DataSpec): Long {
                val url = dataSpec.uri.toString()
                val kind = if (url.contains(".m3u8")) "pl" else "seg"
                val name = url.substringAfterLast('/').take(28)
                return try {
                    val size = if (sameHttpOrigin(url, allowedOriginUrl)) {
                        headers.forEach { (key, value) -> delegate.setRequestProperty(key, value) }
                        delegate.open(dataSpec)
                    } else {
                        delegate.clearAllRequestProperties()
                        delegate.open(dataSpec.withRequestHeaders(emptyMap()))
                    }
                    // 诊断用：把每一次真实 HTTP 请求连同响应码打进日志，用于定位 503 到底是
                    // 哪一条请求（清单 / 分片 / 预热 / 重试）触发，以及同一时刻有几路并发。
                    android.util.Log.w("NextTVHttp","open $kind $name code=${runCatching { getResponseCode() }.getOrDefault(-1)} len=$size")
                    size
                } catch (e: Exception) {
                    android.util.Log.w("NextTVHttp","FAIL[$kind] th=${Thread.currentThread().name} $name ${e.message}")
                    throw e
                }
            }

            override fun read(buffer: ByteArray, offset: Int, length: Int): Int = delegate.read(buffer, offset, length)
            override fun close() = delegate.close()
            override fun getUri() = delegate.uri
            override fun getResponseCode(): Int = delegate.responseCode
            override fun getResponseHeaders(): Map<String, List<String>> = delegate.responseHeaders
            override fun setRequestProperty(name: String, value: String) = delegate.setRequestProperty(name, value)
            override fun clearRequestProperty(name: String) = delegate.clearRequestProperty(name)
            override fun clearAllRequestProperties() = delegate.clearAllRequestProperties()
            override fun addTransferListener(transferListener: TransferListener) = delegate.addTransferListener(transferListener)
        }
    }

    override fun setDefaultRequestProperties(defaultRequestProperties: Map<String, String>): HttpDataSource.Factory = this
}
