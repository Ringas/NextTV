package com.nexttv.net

/**
 * 兜底：一路内容在本机网关上不止一个出口时，主出口判死后换到同一个文件的其它出口。
 *
 * 「出口在哪」不写死在这个对象里，交给 [com.nexttv.core.tv.SiblingMounts] 按地址形状去找；
 * 这里只负责记账——哪条兄弟地址真的出过画（[remember]）、哪条也失败了（[markFailed]）。
 *
 * 顺序仍然是「换线换无可换」才用一次：兄弟地址会多一次请求，宁可先试源里写明的线路。
 * 冷却只在**兄弟地址也失败**之后才生效，否则会出现「兄弟出过画、用户再按同一个台却
 * 拿不到兜底、退回主出口再死一次、最后被判两条线都坏自动跳台」。
 */
object SiblingFallback {
    private const val FAIL_COOLDOWN_MS = 30_000L

    /** channelId → 冷却截止时间。只有兄弟地址也失败才写。 */
    private val cooldown = java.util.concurrent.ConcurrentHashMap<String, Long>()

    /** channelId → 已经验证过能出画的兄弟地址。 */
    private val working = java.util.concurrent.ConcurrentHashMap<String, String>()

    /** 这条地址是不是兜底拼出来的兄弟地址。 */
    fun isSibling(url: String): Boolean = com.nexttv.core.tv.SiblingMounts.isSibling(url)

    /** 兄弟地址出过画：记住它，下次进这个台不必再撞一次主出口。 */
    fun remember(channelId: String, url: String) {
        if (!isSibling(url)) return
        working[channelId] = url
        cooldown.remove(channelId)
    }

    /** 兄弟地址也失败了，这才是进入冷却的理由：两条路都走不通就别再弹。 */
    fun markFailed(channelId: String) {
        working.remove(channelId)
        cooldown[channelId] = System.currentTimeMillis() + FAIL_COOLDOWN_MS
    }

    /**
     * 这个台可以试哪些兄弟地址：验证过的优先，其次是形状推出来的。
     * 冷却期直接给空列表，调用方据此认为「这条台没有兄弟可换」。
     */
    fun alternates(channelId: String, deadUrl: String): List<String> {
        if ((cooldown[channelId] ?: 0L) > System.currentTimeMillis()) return emptyList()
        val remembered = working[channelId]
        val derived = com.nexttv.core.tv.SiblingMounts.siblings(deadUrl)
        if (remembered == null) return derived
        return listOf(remembered) + derived.filter { it != remembered }
    }

    /** 只取第一条，给只需要一个候选的调用方。 */
    fun take(channelId: String, deadUrl: String): String? = alternates(channelId, deadUrl).firstOrNull()

    fun reset() {
        cooldown.clear()
        working.clear()
    }
}