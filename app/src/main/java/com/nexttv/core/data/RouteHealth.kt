// SPDX-License-Identifier: GPL-3.0-only
package com.nexttv.core.data
import androidx.core.content.edit

/**
 * Session-wide route health. Unknown routes stay visible; only a route we have
 * positively *proven* broken is removed, and even that expires.
 *
 * 判死规则（2026-12-16，起播与预热方案 规则 1）：
 *  - 只有硬错误才算死：404/410（地址失效）、401/403（拒绝访问）、地址格式无效、
 *    这台设备解不了这个编码。一记就是死，但**只记 10 分钟**，到点自动降回待定。
 *  - 网关忙（429/5xx）、网关回一句中文/JSON 说明、超时、7 秒无数据、连不上：
 *    一律不算死，只记成「这一次没成」（SUSPECT，仍然可见、仍然会被尝试），
 *    连续多少次都不会升级成不可用。
 *  - 死名单**不落盘**：重启后所有线路一律回「待定」，不继承上一轮的坏名单。
 *
 * 为什么不再「两次软失败就藏台」：实测网关忙一晚，后台探测把半个频道表写进
 * 本地存储，第二天开机整台频道就「暂时不可用」——观众看到的是「明明有线路可播，
 * 却换台了」。
 */
internal object RouteHealth {
    /**
     * UNKNOWN stays visible because a route we have not checked is not dead.
     * SUSPECT also stays visible: it failed a soft probe once, but a timeout or
     * a transient 5xx must never remove a channel before playback can try it.
     */
    internal enum class Status { UNKNOWN, AVAILABLE, SUSPECT, UNAVAILABLE }

    private const val STORE = "route_health"
    private const val HIDDEN_KEY = "hidden"
    private const val MAX_MEMORY = 8192

    /** 判死的有效期：10 分钟后自动降回「待定」，下次照问。 */
    internal const val DEAD_TTL_MS = 10 * 60 * 1000L

    private data class Entry(
        val status: Status,
        val failures: Int,
        val checkedAt: Long,
        val version: Long,
        val sourceId: String? = null,
    )

    private val lock = Any()
    private val entries = HashMap<String, Entry>()
    private var attached = false
    private var versionSeq = 0L

    @Volatile
    var revision: Int = 0
        private set

    /** ChannelRepository mirrors this into Compose state; no Compose dependency here. */
    @Volatile
    var onChanged: (() -> Unit)? = null

    private fun key(route: ChannelRoute): String = route.healthKey

    /**
     * 12-16 起坏名单不再落盘。这里把旧版本留下的 hidden 集合一次性清掉：
     * 不清就等于继续继承上一轮的坏名单，正是「重启后整台频道暂时不可用」的来源。
     */
    fun attach(context: android.content.Context) {
        synchronized(lock) {
            if (attached) return
            attached = true
            runCatching {
                val prefs = context.getSharedPreferences(STORE, android.content.Context.MODE_PRIVATE)
                if (prefs.contains(HIDDEN_KEY)) prefs.edit { remove(HIDDEN_KEY) }
            }
        }
    }

    private fun changed() {
        revision++
        onChanged?.invoke()
    }

    /** 判死到期就当场降回「待定」，不给旧结论续命。 */
    private fun statusLocked(routeKey: String, now: Long): Status {
        val entry = entries[routeKey] ?: return Status.UNKNOWN
        if (entry.status == Status.UNAVAILABLE && now - entry.checkedAt >= DEAD_TTL_MS) {
            entries.remove(routeKey)
            return Status.UNKNOWN
        }
        return entry.status
    }

    fun status(route: ChannelRoute, now: Long = now()): Status = synchronized(lock) {
        statusLocked(key(route), now)
    }

    fun lastCheckedAt(route: ChannelRoute): Long = synchronized(lock) {
        entries[key(route)]?.checkedAt ?: 0L
    }

    /**
     * Version of this route's health entry. A background probe captures it before
     * opening the network and passes it to [markProbeSuccess]/[markProbeFailure].
     * If playback changed the entry meanwhile, the old probe result is ignored.
     */
    fun version(route: ChannelRoute): Long = synchronized(lock) {
        entries[key(route)]?.version ?: 0L
    }

    fun isAvailable(route: ChannelRoute): Boolean = status(route) != Status.UNAVAILABLE

    /** Routes that may still be tried. SUSPECT is deliberately included. */
    fun attemptableRoutes(routes: List<ChannelRoute>): List<ChannelRoute> =
        routes.filter { isAvailable(it) }

    fun availableRoutes(routes: List<ChannelRoute>): List<ChannelRoute> =
        attemptableRoutes(routes)

    /** A channel is visible only while at least one of its routes is not marked dead. */
    fun isChannelAvailable(channel: Channel): Boolean {
        val routes = channel.playbackRoutes
        return routes.isNotEmpty() && routes.any { isAvailable(it) }
    }

    fun displayChannels(channels: List<Channel>, hideUnavailable: Boolean): List<Channel> =
        if (!hideUnavailable) channels else channels.filter { isChannelAvailable(it) }

    fun hiddenRoutes(channels: List<Channel>): List<ChannelRoute> = synchronized(lock) {
        val now = now()
        channels.asSequence()
            .flatMap { it.playbackRoutes.asSequence() }
            .distinctBy { key(it) }
            .filter { statusLocked(key(it), now) == Status.UNAVAILABLE }
            .sortedBy { entries[key(it)]?.checkedAt ?: 0L }
            .toList()
    }

    /**
     * Routes to probe now. Hidden routes first (recovery), then the active group,
     * then single-route channels (where one dead route removes the whole channel),
     * then everything else. Only routes not checked since [staleBefore] are included
     * for the non-hidden buckets.
     */
    fun routesNeedingProbe(
        channels: List<Channel>,
        staleBefore: Long,
        priorityGroup: String,
        retryBefore: Long = staleBefore,
    ): List<ChannelRoute> = synchronized(lock) {
        val now = now()
        val all = channels.asSequence()
            .flatMap { it.playbackRoutes.asSequence() }
            .distinctBy { key(it) }
            .toList()
        val channelByRoute = HashMap<String, Channel>(all.size)
        val singleKeys = HashSet<String>()
        channels.forEach { channel ->
            val routes = channel.playbackRoutes
            routes.forEach { route ->
                val routeKey = key(route)
                if (routeKey !in channelByRoute) channelByRoute[routeKey] = channel
            }
            if (routes.size == 1) singleKeys.add(key(routes.first()))
        }
        val dead = all.filter { statusLocked(key(it), now) == Status.UNAVAILABLE }
            .sortedBy { entries[key(it)]?.checkedAt ?: 0L }
        val deadKeys = dead.mapTo(HashSet()) { key(it) }
        // 软失败（超时、5xx、网关回文本）只占 SUSPECT，比 30 分钟的空档早一点复测，
        // 但它永远变不成死名单——复测只是为了早点知道它到底行不行。
        val transient = all.filter {
            val entry = entries[key(it)]
            entry != null && entry.status != Status.UNAVAILABLE && entry.failures > 0 &&
                entry.checkedAt < retryBefore && key(it) !in deadKeys
        }
        val transientKeys = transient.mapTo(HashSet()) { key(it) }
        val stale = all.filter {
            val entry = entries[key(it)]
            key(it) !in deadKeys && key(it) !in transientKeys &&
                (entry == null || entry.checkedAt < staleBefore)
        }
        val priority = if (priorityGroup.isBlank()) emptyList() else stale.filter {
            channelByRoute[key(it)]?.groupName == priorityGroup
        }
        val priorityKeys = priority.mapTo(HashSet()) { key(it) }
        val single = stale.filter { key(it) in singleKeys && key(it) !in priorityKeys }
        val singleKeysSet = single.mapTo(HashSet()) { key(it) }
        val rest = stale.filterNot { key(it) in priorityKeys || key(it) in singleKeysSet }
        dead + transient + priority + single + rest
    }

    fun markProbeSuccess(
        route: ChannelRoute,
        now: Long = now(),
        expectedVersion: Long? = null,
    ) {
        var notify = false
        synchronized(lock) {
            val old = entries[key(route)]
            if (expectedVersion != null && (old?.version ?: 0L) != expectedVersion) return@synchronized
            entries[key(route)] = Entry(Status.AVAILABLE, 0, now, ++versionSeq, route.sourceId)
            trimMemoryLocked()
            // UNKNOWN/SUSPECT -> AVAILABLE does not change visibility; do not wake
            // the UI for every healthy route in a background sweep.
            notify = old?.status == Status.UNAVAILABLE
        }
        if (notify) changed()
    }

    /**
     * 一次探测/一次起播的结果。
     *
     * [definitive] 只该在硬错误时为 true（404/410、401/403、地址格式无效、
     * 这台设备解不了这个编码）。其余一律 false：网关忙、网关回文本、超时、
     * 连不上——这些只说明「这一次没成」，记成 SUSPECT 让它继续可见、继续被尝试，
     * 无论失败多少次都不会变成「不可用」。
     */
    fun markProbeFailure(
        route: ChannelRoute,
        definitive: Boolean,
        now: Long = now(),
        expectedVersion: Long? = null,
    ) {
        var notify = false
        synchronized(lock) {
            val k = key(route)
            val old = entries[k]
            if (expectedVersion != null && (old?.version ?: 0L) != expectedVersion) return@synchronized
            // 4K/8K 台只有一条线路：一次判死就把它从频道表里整台抹掉，观众再去找
            // CCTV4K 时它已经不存在了（本机实测：199 台里 4K/8K 长期缺失，清数据
            // 后立刻回来）。UHD 线路一律只降级到 SUSPECT（可见、会被复测）。
            val dead = definitive && route.routePixels < 3840L * 2160L
            val status = if (dead) Status.UNAVAILABLE else Status.SUSPECT
            val failures = if (definitive) (old?.failures ?: 0) + 1 else 1
            entries[k] = Entry(status, failures, now, ++versionSeq, route.sourceId)
            trimMemoryLocked()
            notify = status != old?.status
        }
        if (notify) changed()
    }

    /**
     * A timeout from the launch fast sweep is weak evidence: cold connections often
     * need more than the fast 2s first-byte budget. Keep the route visible as SUSPECT
     * and let the next normal probe decide. Weakened probes never hide anything now;
     * this entry only drives retry ordering.
     */
    fun markProbeSuspect(
        route: ChannelRoute,
        now: Long = now(),
        expectedVersion: Long? = null,
    ) {
        synchronized(lock) {
            val k = key(route)
            val old = entries[k]
            if (expectedVersion != null && (old?.version ?: 0L) != expectedVersion) return@synchronized
            entries[k] = Entry(Status.SUSPECT, 1, now, ++versionSeq, route.sourceId)
        }
    }

    fun markPlaybackSuccess(route: ChannelRoute) = markProbeSuccess(route)

    fun markPlaybackDefinitiveFailure(route: ChannelRoute) = markProbeFailure(route, definitive = true)

    /** Drop health for one deleted source without clearing unrelated routes. */
    fun clearSource(sourceId: String) {
        val had = synchronized(lock) {
            val keys = entries.filterValues { it.sourceId == sourceId }.keys.toList()
            if (keys.isEmpty()) false else {
                keys.forEach(entries::remove)
                true
            }
        }
        if (had) changed()
    }

    /** Cap in-memory history; dead routes are kept so they can recover. */
    private fun trimMemoryLocked() {
        if (entries.size <= MAX_MEMORY) return
        val excess = entries.size - MAX_MEMORY
        entries.entries.asSequence()
            .filter { it.value.status != Status.UNAVAILABLE }
            .sortedBy { it.value.checkedAt }
            .take(excess)
            .map { it.key }
            .toList()
            .forEach(entries::remove)
    }

    /** Tests and source refresh use this to forget stale URLs/tokens. */
    fun clear() {
        val had = synchronized(lock) {
            val nonEmpty = entries.isNotEmpty()
            entries.clear()
            nonEmpty
        }
        if (had) changed()
    }

    private fun now(): Long = clock?.invoke() ?: android.os.SystemClock.elapsedRealtime()

    /**
     * 单元测试注入的时钟。生产永远走 [android.os.SystemClock.elapsedRealtime]。
     * 判死有 10 分钟有效期，测试必须能把时间推到边界，不能靠 sleep。
     */
    internal var clock: (() -> Long)? = null
}