// SPDX-License-Identifier: GPL-3.0-only
package com.nexttv.core.tv

/**
 * 403 该不该当场判死。
 *
 * 现场日志（TCL Q10K，1905 网关）里出现的是这种序列：事前竞速探到 200，
 * 起播六秒后抛 403 → 当场 `definitive=true` → 换线/判死 → 自动跳台 →
 * 观众看到台名自己往上跳、过一会儿又跳回来。而网关的正文写得很清楚：
 * 「主、备用 CDN 均不可用……30 秒内暂停向官方请求」——那是**额度被我们打满**，
 * 不是这条地址被拉黑。
 *
 * 所以 403 前两次先当成「等一下再试」，同一地址在一轮里等满 [HOLDS_MS]
 * 仍 403 才交回给判死流程。判据是次数，不看任何源的名字。
 */
internal object ForbiddenGuard {
    /** 第一、二次的等待时长：先短后长，覆盖上游一个负缓存周期，又不让人干等半分钟。 */
    private val HOLDS_MS = longArrayOf(5_000L, 15_000L)
    /** 超过这个窗口还没好，说明不是「刚才那一次」了，重新给两轮等待。 */
    private const val WINDOW_MS = 5 * 60_000L

    private val seen = HashMap<String, LongArray>() // url -> [最近一次时间, 已等次数]
    private val lock = Any()

    /**
     * 记一次 403。返回还要等多久；null 表示这一轮已经等够，该按「真坏了」处理。
     */
    fun noteForbidden(url: String, now: Long): Long? = synchronized(lock) {
        val key = url.trim()
        if (key.isEmpty()) return null
        val slot = seen[key]
        val count = if (slot == null || now - slot[0] > WINDOW_MS) 0 else slot[1].toInt()
        if (slot == null) seen[key] = longArrayOf(now, 1L) else {
            slot[0] = now
            slot[1] = (count + 1).toLong()
        }
        HOLDS_MS.getOrNull(count)
    }

    /** 出画了就把这条地址的账清掉：能播出画面说明额度已经回来。 */
    fun forget(url: String) = synchronized(lock) { seen.remove(url.trim()) }

    fun reset() = synchronized(lock) { seen.clear() }
}