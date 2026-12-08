// SPDX-License-Identifier: GPL-3.0-only
package com.nexttv.core.tv

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive

/**
 * 全局网关闸门（唯一一处决定「这次请求能不能发」的地方）。
 *
 * 实测（Mac 直连 192.168.9.115:1905，绕过电视与代理，逐条记录响应体）：
 *
 *  - 任意 ~9 秒滑窗内只允许 5 个「不同频道」被解析，第 6 个起返回 147 B 中文 JSON
 *    「短时间内连续请求了 N 个不同频道…已暂停解析」；
 *  - 计数按频道身份，不按 URL：同一频道的 /relay、/ysp-cast、/proxy 多条 path
 *    只算 1 条；同一 id 重复请求走网关缓存，不占新额度；
 *  - 触发之后必须让网关完全静默 ≈5 秒才恢复；期间每发一次请求都在给暂停续命
 *    （0.9 s / 1.8 s 重试各 10 次全部被拒，且把暂停拖到 9.1 s / 18.1 s）。
 *
 * 于是这里按「一个窗口 + 三档次 + 静默期」记账，而不是让每条路径各管各的：
 *
 *  - 前台 FOREIGROUND：用户按键落台、自动换线路、自动跳台。最多 5 条，窗口满时
 *    等到最老一条过期；这是唯一允许等待的一档。
 *  - 预热 WARM：换台预加载。落台后 [WARM_QUIET_AFTER_TUNE_MILLIS] 内一律不发，
 *    时间窗内最多 [WARM_LIMIT] 条；领不到就安静放弃，绝不排队。
 *  - 后台 BACKGROUND：线路快检、首页卡片预览。落台后 [BACKGROUND_QUIET_AFTER_TUNE_MILLIS]
 *    内不发，窗口内与预热合计不超过 [BACKGROUND_BUDGET] 条（给前台留 3 条）。
 *
 * 预热与后台合计只占 2 条：这样即使「上下台同时预热」也是 2 条，用户连按 3 台
 * 仍然全部即时放行，不会出现「坐在一个台上看了几秒，再换台反而要等」。
 *
 * 计数单位是「窗口内不同 key 的集合」，同一个 key（回看、重试、同台换线路）重复
 * 请求不会再开一条新额度，和网关的计数方式一致。
 */
internal object GatewayQuota {
    /**
     * 实测窗口：Mac 直连 1905 逐条记录，5 个不同频道填满后第 6 个被拒；
     * 9.5 s 时第 6 个仍被拒、10 s 时放行。原来写 9_000 会在 9–10 s 的临界区
     * 提前放行第 6 个、正好撞上限流，故放到 10_500（留 0.5 s 抖动余量）。
     */
    const val WINDOW_MILLIS = 10_500L
    /** 实测允许的不同频道数：第 6 个就被拒，所以应用侧最多占 5。 */
    const val LIMIT = 5
    /**
     * 以下三个是 mode 1/2（单频道预热）的默认值，保留 public 供测试与回退对照。
     * 实际运行值由 [configure] 按档位改写，见 [warmLimit]/[backgroundBudget]/
     * [warmStartMaxOccupancy]。网关窗口是 5 条：in 播放 1 + 前台预留 3 = 4，
     * 背景（预热+快检）只有 1 条余量；mode 3 双预热占用 2 条，前台留给 2 条，
     * 靠 [AutoRecoveryPolicy.fastLimit] 把快跳压到 1 台来腾挪。
     */
    const val BACKGROUND_BUDGET = 1
    /**
     * 落台之后这么久之内不做任何预热。
     *
     * 原来是 2.5 s，实测代价太大：跳台判死预算只有 2 s（[AutoRecoveryPolicy.FIRST_BYTE_DEADLINE_MILLIS]），
     * 预热永远启动在判死之后，于是「跳到已预热的台」这条免费路径一次都走不到，
     * 每跳都得花一条全新额度。改为 0.4 s 让预热抢在判死之前发出，跳台就能直接
     * 复用同一条 key（[hopWait] 对同 key 返回 0），额度不增、起播还能吃预热。
     *
     * 0.4 s 之后发预热只占窗口 1 条，用户此刻连按仍是「落台 1 + 预热 1」，远不到 5 条。
     */
    const val WARM_QUIET_AFTER_TUNE_MILLIS = 400L
    /** 落台之后这么久之内不发快检 / 预览。 */
    const val BACKGROUND_QUIET_AFTER_TUNE_MILLIS = 6_000L
    /**
     * 窗口内最多预热几个不同频道。
     *
     * 原来是 2。手机实测（r35）这条转发源的 5 条/9 s 上限里，2 条预热 + 1 条落台
     * + 1 条重试就已经把窗口顶满，下一次按键直接吃 503 并被迫跳台（一次连按
     * 跳过 4 个台、22 s）。降到 1：预热只保一台，把 3 条额度留给观众按键。
     */
    const val WARM_LIMIT = 1
    /**
     * 预热只在这个占用水位以下才允许**开新 key**。
     *
     * 预热花的额度就是用户的额度：窗口内已有 2 条时再开一条，占用到 3，
     * 用户仍能立刻连按 2 次；如果放到 4 条，用户第 2 次按键就得排队。
     * 所以门槛定在「已有 ≤2 条」而不是「已有 <5 条」——宁可少预热一台，
     * 也不能把用户的即时换台换成等待。
     */
    const val WARM_START_MAX_OCCUPANCY = 1
    /** 预热因为额度被拒时的重试间隔；比刷新周期短得多，落台后尽快补位。 */
    const val WARM_RETRY_DELAY_MILLIS = 1_500L
    /** 窗口内最多快检/预览几个不同频道（与预热共享 [BACKGROUND_BUDGET]）。 */
    const val BACKGROUND_LIMIT = 2
    /**
     * 自动跳台的窗口上限，与 [AutoRecoveryPolicy.HOP_TOTAL_LIMIT] 对齐：
     * 一个 9 s 窗口里最多跳 5 次，再多也没有额度可发。
     */
    const val HOP_LIMIT = 5
    /** 被网关拒之后的全局静默；网关自己说「约 5 秒后自动恢复」。 */
    const val THROTTLE_SILENCE_MILLIS = 5_500L
    /** 前台等待额度的上限；正常情况下窗口滑动会先释放额度。 */
    const val MAX_WAIT_MILLIS = WINDOW_MILLIS + 200L

    enum class Kind { FOREGROUND, WARM, BACKGROUND }

    // ---- 按预热档位动态的三档额度 ----
    // 默认等于 mode 1/2（单频道）的常量值，未调用 configure 时行为与旧版一致。
    private var warmLimit = WARM_LIMIT
    private var backgroundBudget = BACKGROUND_BUDGET
    private var warmStartMaxOccupancy = WARM_START_MAX_OCCUPANCY
    private var configuredMode = 1

    /**
     * 按「换台预加载」档位重设背景额度。必须在设置变化时调用（见
     * [PlaybackSession.applyPreloadSetting]），否则 mode 3 的双预热会被单频道
     * 的固定额度挡死、名不副实。
     *
     * - mode 0（关闭）：背景额度 0，预热与快检全部不发；
     * - mode 1/2（下一台/上一台）：1 条背景额度，预热 1 台；
     * - mode 3（上下台）：2 条背景额度，预热 2 台。
     */
    internal fun configure(preloadMode: Int) = synchronized(lock) {
        configuredMode = preloadMode.coerceIn(0, 3)
        when (configuredMode) {
            0 -> { warmLimit = 0; backgroundBudget = 0; warmStartMaxOccupancy = 0 }
            3 -> { warmLimit = 2; backgroundBudget = 2; warmStartMaxOccupancy = 2 }
            else -> { warmLimit = WARM_LIMIT; backgroundBudget = BACKGROUND_BUDGET; warmStartMaxOccupancy = WARM_START_MAX_OCCUPANCY }
        }
    }

    internal fun configuredPreloadMode(): Int = synchronized(lock) { configuredMode }

    private class Entry(val key: String, val at: Long, val kind: Kind)

    private val lock = Any()
    private val entries = ArrayList<Entry>()
    private val hopTimes = ArrayList<Long>()
    private var lastForegroundAt = Long.MIN_VALUE / 2
    private var lastWarmAt = Long.MIN_VALUE / 2
    private var lastBackgroundAt = Long.MIN_VALUE / 2
    private var silencedUntil = Long.MIN_VALUE / 2
    /**
     * 自动跳台进行中：预热与快检一律不发。
     *
     * 不是「预算减半」而是硬关。跳台在等窗口滑动时（最长 9 s），如果预热又插一条
     * 新的进来，等于给等待续命——第 2 跳的 4 s 会变成 9 s，越等越久。
     */
    private var failoverActive = false
    /**
     * 有换台正在飞。预热是「借额度」，换台是「观众在用」——借的必须让路。
     * 只靠 [WARM_QUIET_AFTER_TUNE_MILLIS] 不够：那是落台之后 0.4 s，落台前
     * （首帧 1–3 s 的整段）预热仍然可以开新会话，正是 503 的来源。
     */
    private var tuneInFlight = false

    /** Monotonic millis. Kept injectable so JVM unit tests do not need Android clocks. */
    internal var clock: () -> Long = { System.nanoTime() / 1_000_000L }

    private fun prune(now: Long) {
        entries.removeAll { now - it.at >= WINDOW_MILLIS }
        hopTimes.removeAll { now - it >= WINDOW_MILLIS }
    }

    private fun backgroundCount(): Int = entries.count { it.kind != Kind.FOREGROUND }

    /** 跳台开始 / 结束：跳台期间预热与快检全部停手。 */
    internal fun setFailoverActive(active: Boolean) = synchronized(lock) { failoverActive = active }

    /** 换台开始 / 结束（出画或判失败）：换台期间预热一律不申请额度。 */
    internal fun setTuneInFlight(active: Boolean) = synchronized(lock) { tuneInFlight = active }

    /** 窗口里一条都没有：启动快扫只在这种时候才允许开始，免得和用户的第一次落台抢额度。 */
    internal fun windowQuiet(now: Long = clock()): Boolean = synchronized(lock) { prune(now); entries.isEmpty() }


    /** 静默还剩多久；0 表示不在静默期。 */
    internal fun silenceRemaining(now: Long): Long =
        (silencedUntil - now).coerceAtLeast(0L)

    /**
     * 网关刚刚回了限流文案：从此刻起全局静默 [THROTTLE_SILENCE_MILLIS]。
     * 静默期内连前台也压住——这段窗口网关已经暂停解析，发什么都是续命。
     */
    internal fun markThrottled(now: Long = clock()): Long = synchronized(lock) {
        silencedUntil = maxOf(silencedUntil, now + THROTTLE_SILENCE_MILLIS)
        silencedUntil - now
    }

    /**
     * 前台落台：窗口里已经有这个 key 就直接放行（不占新额度）；否则只要有空位
     * 就占一条，没空位返回需要等待的毫秒数（0 表示已放行）。静默期内返回剩余
     * 静默时长。
     */
    internal fun reserveForeground(key: String, now: Long): Long {
        prune(now)
        if (now < silencedUntil) return (silencedUntil - now).coerceAtLeast(50L)
        if (entries.any { it.key == key }) {
            lastForegroundAt = now
            return 0L
        }
        if (entries.size < LIMIT) {
            entries.add(Entry(key, now, Kind.FOREGROUND))
            lastForegroundAt = now
            return 0L
        }
        val oldest = entries.minOf { it.at }
        return (WINDOW_MILLIS - (now - oldest)).coerceAtLeast(50L)
    }

    /** 预热：落台后 2.5 s 内、窗口已满、或预热位用完，都直接放弃。 */
    internal fun reserveWarm(key: String, now: Long): Boolean {
        prune(now)
        if (failoverActive) return false
        if (tuneInFlight) return false
        if (now < silencedUntil) return false
        if (entries.any { it.key == key }) { lastWarmAt = now; return true }
     if (now - lastForegroundAt < WARM_QUIET_AFTER_TUNE_MILLIS) return false
     if (backgroundCount() >= backgroundBudget) return false
     if (entries.count { it.kind == Kind.WARM } >= warmLimit) return false
     if (entries.size > warmStartMaxOccupancy) return false
        if (entries.size >= LIMIT) return false
        entries.add(Entry(key, now, Kind.WARM))
        lastWarmAt = now
        return true
    }

    /** 快检 / 预览：落台后 6 s 内不发；与预热共享 2 条预算。 */
    internal fun reserveBackground(key: String, now: Long): Boolean {
        prune(now)
        if (failoverActive) return false
        if (now < silencedUntil) return false
        if (entries.any { it.key == key }) { lastBackgroundAt = now; return true }
     if (now - lastForegroundAt < BACKGROUND_QUIET_AFTER_TUNE_MILLIS) return false
     if (backgroundCount() >= backgroundBudget) return false
     if (entries.count { it.kind == Kind.BACKGROUND } >= BACKGROUND_LIMIT) return false
        if (entries.size >= LIMIT) return false
        entries.add(Entry(key, now, Kind.BACKGROUND))
        lastBackgroundAt = now
        return true
    }

    /**
     * 自动跳台申请一次额度。
     *
     * 返回 0 = 现在就可以发；> 0 = 要等这么多毫秒（窗口滑动会释放）；-1 = 这一跳
     * 放弃（静默期或窗口内跳台次数已到顶）。
     *
     * [reserveUserSlot] = true 表示这是「用户可能还在按键」阶段的快跳：只能占到
     * 4 条，永远留 1 条给用户下一次按键，否则他按下去要等 3–6 s。
     */
    internal fun hopWait(key: String, now: Long, reserveUserSlot: Boolean): Long {
        prune(now)
        if (now < silencedUntil) return -1L
        if (hopTimes.size >= HOP_LIMIT) return -1L
        // 这个频道本窗口已经开过（换线路/重试），复用同一条额度。
        if (entries.any { it.key == key }) {
            hopTimes.add(now)
            return 0L
        }
        val ceiling = if (reserveUserSlot) (LIMIT - 1).coerceAtLeast(1) else LIMIT
        if (entries.size < ceiling) {
            // 跳台的落点也是一次「不同频道」的拉流，必须真实占住窗口里的一个位置，
            // 否则 gate 显示 1/5、实际已经发了 5 条，用户一按键就直接撞限流。
            entries.add(Entry(key, now, Kind.FOREGROUND))
            lastForegroundAt = now
            hopTimes.add(now)
            return 0L
        }
        val oldest = entries.minOf { it.at }
        return (WINDOW_MILLIS - (now - oldest)).coerceAtLeast(50L)
    }

    /**
     * 前台请求拿额度。取消（用户连按把这次落台作废）会立刻抛 CancellationException，
     * 不会留一个挂起的等待把后面的落台堵住。
     */
    internal suspend fun acquireForeground(key: String) {
        val started = clock()
        while (true) {
            currentCoroutineContext().ensureActive()
            val wait = synchronized(lock) { reserveForeground(key, clock()) }
            if (wait <= 0L) {
                val waited = clock() - started
                if (waited > 20L) trace("quota-foreground waited=${waited}ms key=$key")
                return
            }
            if (clock() - started > MAX_WAIT_MILLIS) {
                // 理论上不会到这里：窗口滑动必然释放额度。真到了就放行并记一笔，
                // 宁可让网关去判，也不要让播放卡在一个永远等不到的位置。
                trace("quota-foreground timeout key=$key")
                return
            }
            trace("quota-foreground wait ${wait}ms key=$key")
            delay(wait.coerceAtMost(MAX_WAIT_MILLIS))
        }
    }

    /** 预热申请；false 表示这一轮直接跳过这个邻居。 */
    internal fun acquireWarm(key: String): Boolean {
        val granted = synchronized(lock) { reserveWarm(key, clock()) }
        if (!granted) trace("quota-warm-skip key=$key")
        return granted
    }

    /** 快检 / 预览申请；false 表示安静放弃。 */
    internal fun acquireBackground(key: String): Boolean {
        val granted = synchronized(lock) { reserveBackground(key, clock()) }
        if (!granted) trace("quota-bg-skip key=$key")
        return granted
    }

    /** 自动跳台许可：0 = 放行；> 0 = 等这么久；-1 = 这一跳放弃。 */
    internal fun acquireHop(key: String, reserveUserSlot: Boolean): Long {
        val wait = synchronized(lock) { hopWait(key, clock(), reserveUserSlot) }
        if (wait != 0L) trace("quota-hop ${if (wait < 0) "deny" else "wait ${wait}ms"} key=$key")
        return wait
    }

    internal fun heldKeys(): List<String> = synchronized(lock) { prune(clock()); entries.map { it.key } }

    /** 诊断串，进 dumpsys 的 playback=… 一行。 */
    internal fun diagnostics(now: Long = clock()): String = synchronized(lock) { prune(now)
        val silenced = silenceRemaining(now)
        "gate=${entries.size}/${LIMIT} fg=${entries.count { it.kind == Kind.FOREGROUND }}" +
            " warm=${entries.count { it.kind == Kind.WARM }} bg=${entries.count { it.kind == Kind.BACKGROUND }}" +
            " hops=${hopTimes.size} silentMs=$silenced mode=$configuredMode wl=$warmLimit bb=$backgroundBudget" +
            (if (failoverActive) " fo=1" else " fo=0")
    }

    internal fun reset() {
        synchronized(lock) {
            entries.clear()
            hopTimes.clear()
            lastForegroundAt = Long.MIN_VALUE / 2
            lastWarmAt = Long.MIN_VALUE / 2
            lastBackgroundAt = Long.MIN_VALUE / 2
            silencedUntil = Long.MIN_VALUE / 2
            failoverActive = false
            // 档位回到默认（单频道），保证单测之间隔离；生产路径由 configure 重设。
            configuredMode = 1
            warmLimit = WARM_LIMIT
            backgroundBudget = BACKGROUND_BUDGET
            warmStartMaxOccupancy = WARM_START_MAX_OCCUPANCY
        }
    }

    private fun trace(message: String) {
        runCatching { android.util.Log.i("NextTVNet", message) }
    }
}
