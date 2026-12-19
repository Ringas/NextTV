// SPDX-License-Identifier: GPL-3.0-only
package com.nexttv.core.tv

import com.nexttv.core.data.Channel

/**
 * 自动换台挑哪个台：按「线族（管线簇）」挑，不是按「下一个是一号」挑。
 *
 * 为什么不能顺着频道表一个一个试：
 *
 *  线族的意义就是「这一簇上游已经有额度上限/正在冷却，再请求它没有意义」。
 *  顺次换台时，紧挨着的几个台往往同属一簇（同一个 relay、同一个 host），于是
 *  每个台都要先去撞一次那家已经拒过我们的上游：观众看到的是连跳 8 个台、每个
 *  都黑 7 秒，最后落在「该频道所有线路均暂不可用」。真正该做的是跳过这一簇，
 *  直接找属于另一簇（B/C）的台。
 *
 * 判据只看「这台还有没有一条线路不属于冷却中的族」——不需要额外探测，线族与
 * 冷却都是本地已有的事实，因此换台本身不多打一个上游请求。
 *
 * 两轮挑选：
 *  1. 首选不属于「刚失败那一簇」的台（更换上游才真正换掉额度）；
 *  2. 退一步，只要有一族没在冷却就行（同一簇里也可能另有出口）。
 * 两轮都落空就返回 null，让上层报「附近频道上游都在冷却」，而不是继续盲试。
 */
internal object HopPlanner {

    data class Plan(
        /** 选中的台；null 表示附近没有可以不去撞冷却族的台。 */
        val channel: Channel?,
        /** 因为「整台的线路都在冷却」被跳过的台名，用于日志。 */
        val skipped: List<String>,
        /** 被跳过的那批里，最短还要等多久（毫秒）；null 表示没有可等的。 */
        val shortestWaitMs: Long?,
        /** 第一轮命中（换了上游）还是第二轮命中（同族另有出口）。 */
        val switchedFamily: Boolean,
    ) {
        companion object {
            val NONE = Plan(null, emptyList(), null, false)
        }
    }

    fun plan(
        candidates: List<Channel>,
        excluded: Set<String>,
        /** 这个台的所有线路所属线族。 */
        familyOf: (Channel) -> List<String>,
        /** 这一族是不是还在冷却（上游已拒 / 额度打满）。 */
        cooling: (String) -> Boolean,
        /** 这一族还要冷却多久。 */
        remaining: (String) -> Long,
        /** 刚失败那个台所属的线族：避开它们才算真的换了额度。 */
        avoid: Set<String>,
    ): Plan {
        val skipped = mutableListOf<String>()
        var wait: Long? = null
        val pool = mutableListOf<Channel>()
        for (c in candidates) {
            if (c.id in excluded) continue
            val families = familyOf(c).filter { it.isNotBlank() }.distinct()
            if (families.isEmpty()) continue
            val open = families.filterNot(cooling)
            if (open.isEmpty()) {
                skipped += c.name
                val w = families.minOf { remaining(it) }
                wait = if (wait == null) w else minOf(wait, w)
                continue
            }
            pool += c
        }
        pool.firstOrNull { c -> familyOf(c).any { it !in avoid } }?.let {
            return Plan(it, skipped, wait, true)
        }
        pool.firstOrNull()?.let { return Plan(it, skipped, wait, false) }
        return Plan(null, skipped, wait, false)
    }
}