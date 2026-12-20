// SPDX-License-Identifier: GPL-3.0-only
package com.nexttv.core.tv

import com.nexttv.core.log.LogTags

import android.os.SystemClock
import android.util.Log
import okhttp3.Call
import okhttp3.ConnectionPool
import okhttp3.Dns
import okhttp3.EventListener
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.io.IOException
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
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
    private const val TAG = LogTags.CONN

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

    /** 正在后台解析的 host，避免扫台时同一个域名排进多次解析。 */
    private val warming = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

    private val dnsExecutor = java.util.concurrent.Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "ZapDns").apply { isDaemon = true; priority = Thread.MIN_PRIORITY }
    }

    /**
     * 默认开启。A/B 结论（2026-12-19，OnePlus 3T 与 TCL Q10K）：
     * - 网关明文台（`192.168.9.115:1905`）没有可省的握手，实测 ff 反而慢 0~250 ms，
     *   所以这批 URL 根本不该进 OkHttp，见 [NextHttpDataSourceFactory] 的 scheme 闸门；
     * - 直连 HTTPS 的海外台才是收益点：CGTN 同 host 二次请求省掉 connect+TLS 共 160 ms，
     *   `cdn6.cc.cd`（TVB 系）一次 TLS 就要 1335 ms，复用后直接从关键路径上消失。
     */
    fun enabled(): Boolean = PerfTuning.bool("http_pool", true)

    /**
     * 换台前把目标 host 的解析挪到后台线程。
     *
     * 冷解析一次约 95 ms（实测 98.4 → 3.2 → 2.1 ms，后两次是 netd 缓存命中），
     * 这 95 ms 现在压在起播关键路径上。预热过的台已经建过连、不吃这一刀，
     * 真正受益的是"观众直接点进一个没预热的台"。
     */
    fun warmDns(url: String) {
        if (!enabled()) return
        if (!url.startsWith("https://", ignoreCase = true)) return
        val host = runCatching { url.toHttpUrlOrNull()?.host }.getOrNull() ?: return
        if (!warming.add(host)) return
        runCatching {
            dnsExecutor.execute {
                val started = SystemClock.elapsedRealtime()
                runCatching { InetAddress.getAllByName(host) }
                runCatching { Log.w(TAG, "dns warm host=$host ms=${SystemClock.elapsedRealtime() - started}") }
                warming.remove(host)
            }
        }
    }

    /**
     * [followSslRedirects] 对应 DefaultHttpDataSource 的 allowCrossProtocolRedirects：
     * 关掉时 https→http 的跳转不再被跟随，把 3xx 原样交给播放器判错。
     */
    fun client(
        followSslRedirects: Boolean = true,
        connectTimeoutMs: Int = MAX_CONNECT_TIMEOUT_MS,
        readTimeoutMs: Int = 15_000,
    ): OkHttpClient = base(followSslRedirects).newBuilder()
        // newBuilder 共享同一个 ConnectionPool 和 dispatcher，只有超时不同：
        // 预热用 6/8 秒，播放用 8/15 秒，池子还是那一个，连接才复用得上。
        // 建连封顶见 MAX_CONNECT_TIMEOUT_MS 的注释。
        .connectTimeout(connectTimeoutMs.coerceAtMost(MAX_CONNECT_TIMEOUT_MS).toLong(), TimeUnit.MILLISECONDS)
        .readTimeout(readTimeoutMs.toLong(), TimeUnit.MILLISECONDS)
        .build()

    /** 403 之后把空闲连接全踢掉：池里那条 IPv4 连接不踢，下一次请求还会复用它。 */
    fun evictIdle() {
        runCatching { lax?.connectionPool?.evictAll() }
        runCatching { strict?.connectionPool?.evictAll() }
    }

    /**
     * 强制 IPv6 的连接：只给「同一 URL 的 IPv4 边缘回了 403」那一次重试用。
     *
     * 必须是**独立连接池**：OkHttp 的连接池按地址复用，池里那条坏掉的 IPv4 连接
     * 不会因为换了 DNS 就消失，复用上去还是 403。所以这里 `ConnectionPool(0, …)`
     * 即「不缓存」，保证新连接走 [V6FirstDns] 解析出来的地址。
     */
    fun clientPreferV6(
        connectTimeoutMs: Int = MAX_CONNECT_TIMEOUT_MS,
        readTimeoutMs: Int = 15_000,
    ): OkHttpClient = OkHttpClient.Builder()
        .dns(V6FirstDns)
        .connectionPool(ConnectionPool(0, 1, TimeUnit.SECONDS))
        .followSslRedirects(true)
        .retryOnConnectionFailure(true)
        .connectTimeout(connectTimeoutMs.coerceAtMost(MAX_CONNECT_TIMEOUT_MS).toLong(), TimeUnit.MILLISECONDS)
        .readTimeout(readTimeoutMs.toLong(), TimeUnit.MILLISECONDS)
        .build()

    /**
     * 建连超时封顶 3 秒。
     *
     * `connectTimeout` 只覆盖 TCP 三次握手，不含 TLS 握手（那归 readTimeout）。
     * 实测源里 18 个 https 域名、所有可达地址的建连最长 47 ms，3 秒是 60 倍余量，
     * 误杀正常源的概率极低。
     *
     * 收短的目的是让**死地址快速失败**：`cdn.qd.je` 有 1/5 概率解析出
     * `199.96.63.75` 这个不通的地址，OkHttp 的 RouteSelector 又只按序串行试，
     * 原来的 8 秒会把一次换台拖成 8 秒黑洞，降到 3 秒后同样的坏运气只花 3 秒。
     */
    private const val MAX_CONNECT_TIMEOUT_MS = 3_000

    private fun base(followSslRedirects: Boolean): OkHttpClient =
        if (followSslRedirects) lax ?: synchronized(this) {
            lax ?: build(true).also { lax = it }
        } else strict ?: synchronized(this) {
            strict ?: build(false).also { strict = it }
        }

    private fun build(followSslRedirects: Boolean): OkHttpClient =
        OkHttpClient.Builder()
            .dns(AdaptiveDns)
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

        override fun dnsEnd(call: Call, domainName: String, inetAddressList: List<InetAddress>) {
            runCatching {
                Log.w(TAG, "dns $domainName -> ${inetAddressList.joinToString(",") { it.hostAddress ?: "?" }}")
            }
        }

        override fun connectStart(call: Call, inetSocketAddress: InetSocketAddress, proxy: Proxy) {
            newConnection = true
            runCatching {
                Log.w(TAG, "dial ${inetSocketAddress.address?.hostAddress}:${inetSocketAddress.port}")
            }
        }

        override fun connectFailed(
            call: Call,
            inetSocketAddress: InetSocketAddress,
            proxy: Proxy,
            protocol: Protocol?,
            ioe: IOException,
        ) {
            runCatching {
                Log.w(TAG, "dialFail ${inetSocketAddress.address?.hostAddress} ${ioe.javaClass.simpleName}")
            }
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

/**
 * IPv4 优先的地址排序。
 *
 * OkHttp 的 `RouteSelector` 是**串行**试地址，没有 HttpURLConnection 那套 Happy
 * Eyeballs。`cdn6.cc.cd`（TVB 系）一次解析同时给出 `31.13.82.33` 和
 * `2a03:2880:f111:...`，先撞上 IPv6 黑洞就一路耗到 connectTimeout——电视实测
 * 正好 8 秒，然后报「线路无响应」，比不开池还差。
 *
 * 有 IPv4 就把它排在最前：通了就不再碰 IPv6；只有纯 IPv6 的域名才退回原顺序。
 */
internal object Ipv4FirstDns : Dns {
    override fun lookup(hostname: String): List<InetAddress> =
        orderByFamily(Dns.SYSTEM.lookup(hostname))
}

/**
 * 默认 IPv4 优先，但**某个 host 的 IPv4 边缘回过 403 之后，10 分钟内改走 IPv6**。
 *
 * 现场取证（2026-12-20，TCL Q10K，CCTV5 1080p）：同一个分片 URL
 * `https://live-dtocnc-cdn.ysp.cctv.cn/<token>`
 * - `curl -4` → **403**（2819 字节错误页）
 * - `curl -6` → **200**（1.79 MB，电视 ping6 到该边缘 4.4 ms）
 *
 * 也就是说 CDN 只有部分 IPv4 边缘认这个 token，IPv6 边缘全认。而
 * [Ipv4FirstDns] 是我们自己定的顺序（当初为躲 TVB 的 IPv6 黑洞），于是每次
 * OkHttp 新建连接都可能抽到坏的 IPv4 边缘：播 8~16 秒 → 一个分片 403 →
 * 会话层当成「播出当中掉了一下」重连 → 再抽一次签。观众看到的就是画面闪一下、
 * 信息栏重来、连错三次之后被判死跳台。
 *
 * 只在**真的吃到 403 之后**才翻转，所以「IPv4 黑洞」那种 host（建连超时，不是 403）
 * 不受影响，不会把 8 秒黑洞换回来。
 */
internal object AdaptiveDns : Dns {
    private const val PREFER_V6_TTL_MS = 10 * 60_000L

    private val preferUntil = java.util.concurrent.ConcurrentHashMap<String, Long>()

    /** 记下「这个 host 走 IPv6」，返回是否真有 IPv6 地址可试（没有就不值得重试）。 */
    fun preferV6For(host: String): Boolean {
        val addrs = runCatching { Dns.SYSTEM.lookup(host) }.getOrNull() ?: return false
        if (addrs.none { it is Inet6Address }) return false
        preferUntil[host] = SystemClock.elapsedRealtime() + PREFER_V6_TTL_MS
        runCatching { Log.w(LogTags.CONN, "dns prefer v6 host=$host (v4 answered 403)") }
        return true
    }

    fun isV6Preferred(host: String): Boolean =
        preferUntil[host]?.let { SystemClock.elapsedRealtime() < it } == true

    override fun lookup(hostname: String): List<InetAddress> {
        val all = Dns.SYSTEM.lookup(hostname)
        return if (isV6Preferred(hostname)) orderV6First(all) else orderByFamily(all)
    }
}

/** 强制 IPv6 优先，只给「403 重试」那一次请求用。 */
internal object V6FirstDns : Dns {
    override fun lookup(hostname: String): List<InetAddress> = orderV6First(Dns.SYSTEM.lookup(hostname))
}

/** 有 IPv6 就排最前；纯 IPv4 的域名原样返回。 */
internal fun orderV6First(all: List<InetAddress>): List<InetAddress> {
    if (all.isEmpty()) return all
    val v6 = all.filterIsInstance<Inet6Address>()
    if (v6.isEmpty()) return all
    return v6 + all.filterIsInstance<Inet4Address>()
}

/** 抽成纯函数是为了能在 JVM 单测里验排序，不依赖真实网络。 */
internal fun orderByFamily(all: List<InetAddress>): List<InetAddress> {
    if (all.isEmpty()) return all
    val v4 = all.filterIsInstance<Inet4Address>()
    if (v4.isEmpty()) return all
    return v4 + all.filterIsInstance<Inet6Address>()
}