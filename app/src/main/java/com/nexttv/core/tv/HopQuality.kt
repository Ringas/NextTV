// SPDX-License-Identifier: GPL-3.0-only
package com.nexttv.core.tv

import com.nexttv.core.data.Channel

/**
 * 同一个方向、同一个候选池里，先跳哪一个台。
 *
 * 「最近」解决的是**顺序**，不解决**质量**：紧挨着的两个台可能一个身上只剩一条
 * 活线路、另一个还有三条。按顺序挑时，挑中前者的结果是——跳过去→那条线也坏→
 * 再跳一次。跳台额度本来就紧张（硬 8 / 软 1），一跳落空等于把这台的好几个兄弟
 * 一起赔进去。
 *
 * 所以顺序只作**次序**，质量作**分档**：
 *
 *  1. 先把候选按质量分档（档内仍是原来的顺序，「最近」照样成立）；
 *  2. 高挡优先。
 *
 * 这样「最近的可播台」仍然是同一个台，只是当最近的台明显更差（线路更少）时，
 * 会先取同一方向上稍远一点但更稳的那一个——这比跳到一半再跳回来便宜。
 *
 * 质量由调用方给（[Channel.routeQuality] 口径来自线路健康），这里只做稳定排序，
 * 不认识任何具体上游，也不额外发探针。
 */
internal object HopQuality {

    /** 质量分档的上限：线路再多也只是一样的「很稳」。 */
    const val MAX_SCORE = 3

    /** 「近期真的出过画」这一档要压过单纯线路多：证据比数量值钱。 */
    const val PROVEN_BONUS = MAX_SCORE + 1

    /** 这个证据的有效期：十分钟前播过，仍然算「这条线上次是通的」。 */
    const val PROVEN_WINDOW_MS = 10 * 60_000L

    /**
     * 一个台还剩几条活线路，折算成分档。
     *
     * 0 条活线路的台不是「差一点」而是「基本等于跳过去再跳一次」，所以排最后；
     * 认不出（没有任何线路）同样给 0，交给调用方的「认不出不等于不可播」兜住。
     *
     * @param playedRecently 本会话里这个台真的出过画（[PROVEN_WINDOW_MS] 以内）：
     *        直接抬高一个档位以上——跳过去之后连竞速都能省掉，这是最便宜的一跳。
     */
    fun score(availableRoutes: Int, playedRecently: Boolean = false): Int =
        availableRoutes.coerceIn(0, MAX_SCORE) + if (playedRecently) PROVEN_BONUS else 0

    /**
     * 按质量分档重排，档内保持原顺序（稳定）。
     *
     * 空池返回空池；一档到底时原样返回（不产生任何多余分配）。
     */
    fun rank(pool: List<Channel>, score: (Channel) -> Int): List<Channel> {
        if (pool.size < 2) return pool
        val buckets = LinkedHashMap<Int, MutableList<Channel>>(4)
        pool.forEach { c -> buckets.getOrPut(score(c)) { mutableListOf() }.add(c) }
        if (buckets.size == 1) return pool
        val ranked = ArrayList<Channel>(pool.size)
        buckets.entries.sortedByDescending { it.key }.forEach { ranked.addAll(it.value) }
        return ranked
    }
}