// SPDX-License-Identifier: GPL-3.0-only
package com.nexttv.core.tv

import android.os.SystemClock
import android.util.Log
import okhttp3.Call
import okhttp3.ConnectionPool
import okhttp3.EventListener
import okhttp3.OkHttpClient
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Proxy
import java.util.concurrent.TimeUnit

/**
 * 播放与预热共用的 HTTP 客户端——只为一件事存在：把已经握手好的连接留住。
 *
 * Media3 默认的 [androidx.media3.datasource.DefaultHttpDataSource] 走
 * `HttpURLConnection`，它的空闲连接保活是 JDK 的固定 5 秒。而连按扫台的间隔
 * 是 6–7 秒，每次都刚好跨过这条线：预热替下一台做完的 TLS 握手在换台那一刻
 * 已经过期，播放器只能重做一次。
 *
 * 这个代价在海外源上是致命的。实测（TCL Q10K，2026-12-19）CloudFront / ottera /
 * amagi 那批台的 TLS 握手是 0.6–10.8 秒（三次采样同一台能差 15 倍，本质是链路
 * 对大包丢包、TCP 走 1/2/4/8 秒退避），清单本身才 640–1182 字节。所以"预热命中
 * 但首帧仍要 4.5–6.3 秒"的原因不是预热没用，是握手白做了一次。
 *
 * 国内台走 `192.168.9.115:1905` 的 http 网关，没有 TLS，DNS 1 ms、建连 3 ms，
 * 复用最多省这几毫秒——它不会让国内台变快，只是不会变慢。
 *
 * 开关：`adb shell settings put global nexttv_http_pool 1`（默认关，先做对照）。
 */
internal object NextHttpClient {
    private const val TAG = "ZapConn"

    /**
     * 保活时长。扫台间隔 6–7 秒，慢一点十几秒，CloudFront 侧的空闲踢连接大约
     * 10 秒；我们这边留 3 分钟，能不能复用交给对端决定，至少不是自己先过期。
     */
    private const val KEEP_ALIVE_SECONDS = 180L
    private const val MAX_IDLE_CONNECTIONS = 4

    @Volatile
    private var lax: OkHttpClient? = null

    @Volatile
    private var strict: OkHttpClient? = null

    /** 每个 host 的日志节流：直播分片每 2–4 秒一次请求，不节流会把 logcat 刷满。 */
    private val lastLogAt = HashMap<String, Long>()

    fun enabled(): Boolean = PerfTuning.bool("http_pool", false)

    /**
     * [followSslRedirects] 对应 DefaultHttpDataSource 的 allowCrossProtocolRedirects：
     * 关掉时 https→http 的跳转不再被跟随，把 3xx 原样交给播放器判错。
     */
    fun client(
        followSslRedirects: Boolean = true,
        connectTimeoutMs: Int = 8_000,
        readTimeoutMs: Int = 15_000,
    ): OkHttpClient = base(followSslRedirects).newBuilder()
        // newBuilder 共享同一个 ConnectionPool 和 dispatcher，只有超时不同：
        // 预热用 6/8 秒，播放用 8/15 秒，池子还是那一个，连接才复用得上。
        .connectTimeout(connectTimeoutMs.toLong(), TimeUnit.MILLISECONDS)
        .readTimeout(readTimeoutMs.toLong(), TimeUnit.MILLISECONDS)
        .build()

    private fun base(followSslRedirects: Boolean): OkHttpClient =
        if (followSslRedirects) lax ?: synchronized(this) {
            lax ?: build(true).also { lax = it }
        } else strict ?: synchronized(this) {
            strict ?: build(false).also { strict = it }
        }

    private fun build(followSslRedirects: Boolean): OkHttpClient =
        OkHttpClient.Builder()
            .connectionPool(ConnectionPool(MAX_IDLE_CONNECTIONS, KEEP_ALIVE_SECONDS, TimeUnit.SECONDS))
            .followSslRedirects(followSslRedirects)
            .retryOnConnectionFailure(true)
            .eventListenerFactory { ConnectionLog() }
            .build()

    /**
     * 只回答一个问题：这次请求是复用了已有连接，还是新建了一条。
     * `connectStart` 只在真的发起 TCP 连接时触发，所以它是最直接的判据。
     */
    private class ConnectionLog : EventListener() {
        private var newConnection = false

        override fun connectStart(call: Call, inetSocketAddress: InetSocketAddress, proxy: Proxy) {
            newConnection = true
        }

        override fun responseHeadersStart(call: Call) {
            note(call.request().url.host, newConnection)
        }

        override fun callFailed(call: Call, ioe: IOException) {
            // 失败也记一笔：复用不成立时往往就是这里先出问题。
            note(call.request().url.host, newConnection)
        }
    }

    private fun note(host: String, created: Boolean) {
        val now = SystemClock.elapsedRealtime()
        synchronized(lastLogAt) {
            val last = lastLogAt[host] ?: 0L
            if (now - last < 2_000L) return
            lastLogAt[host] = now
        }
        runCatching { Log.w(TAG, if (created) "new host=$host" else "reuse host=$host") }
    }
}