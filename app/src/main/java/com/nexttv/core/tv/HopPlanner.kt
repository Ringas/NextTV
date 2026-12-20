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
 *  都黑 7 秒，最后停在「该频道所有线路均暂不可用」。真正该做的是跳过这一簇，
 *  直接找属于另一簇（B/C）的台。
 *
 * 判据只看「这台还有没有一条线路不属于冷却中的族」——不需要额外探测，线族与
 * 冷却都是本地已有的事实，因此换台本身不多打一个上游请求。
 *
 * ## 两档（[Tier]）
 *
 *  - [Tier.FAMILY]：候选里能认出 ≥2 个族，且没有一族把整份源全吃掉（broad）。
 *    这时族过滤是有信息量的：先找不属于「刚失败那一族」的台，再退到同族另有出口。
 *  - [Tier.SEQUENTIAL]：**单簇源**（整份订阅只有一家上游）、或者唯一大族占全源
 *    一半以上。这时族过滤没有信息量——每个候选都是同一族，判冷却只会把整份源
 *    一起判死。显式退化成「按方向顺序挑」，也就是老行为，但不再产生一长串
 *    skipped，也不会把「这一族在冷却」误读成「这个台坏了」。
 *
 * ## 选不出来时给原因（[Reason]）
 *
 * 空结果必须能说清是「都在冷却」「族额度用完了」还是「根本认不出族」，否则上层
 * 只能一刀切成终态文案——这正是上一版把「等 15 秒就能好」说成「该频道所有线路
 * 均暂不可用」的原因。
 */
internal object HopPlanner {

    /** 族过滤在这份源上有没有信息量。 */
    enum class Tier { FAMILY, SEQUENTIAL }

    /** 一个台都没选出来时，为什么。 */
    enum class Reason {
        /** 选到了。 */
        OK,

        /** 候选的族都在冷却；[Plan.shortestWaitMs] 是最短还要等多久。 */
        ALL_COOLING,

        /** 族本身可用，但这一族本次自救已经用过、或候选全试过了。 */
        ALL_EXHAUSTED,

        /** 候选的线路认不出族，也没别的可挑。 */
        NO_FAMILY,
    }

    data class Plan(
        /** 选中的台；null 表示附近没有可去的台。 */
        val channel: Channel?,
        /** 因为「整台的线路都在冷却」被跳过的台名，用于日志。 */
        val skipped: List<String> = emptyList(),
        /** 被跳过的那批里，最短还要等多久（毫秒）；null 表示没有可等的。 */
        val shortestWaitMs: Long? = null,
        /** 第一轮命中（换了上游）还是第二轮命中（同族另有出口）。 */
        val switchedFamily: Boolean = false,
        val tier: Tier = Tier.FAMILY,
        val reason: Reason = Reason.OK,
        /** 因为认不出族而排到末尾的候选数（诊断用）。 */
        val unknownFamily: Int = 0,
        /** 提供 [shortestWaitMs] 的那一族是被什么证据拒的（`status`/`body`/空）。 */
        val shortestWaitSource: String = "",
    )

    /**
     * @param candidates 方向上的候选台（已按走位顺序排好）
     * @param excluded 本次自救已经试过、不要再试的台 id
     * @param familyOf 这个台的所有线路所属线族（可含 [LineFamily.OTHER]）
     * @param cooling 这一族是不是还在冷却（上游已拒 / 额度打满）
     * @param remaining 这一族还要冷却多久
     * @param avoid 本次**不该再碰**的族：刚失败那条线路的族、近几秒新入冷却的族、
     *        以及本次自救链已经避开的族。注意只放「刚失败的那一族」，不要放当前台
     *        的全部族——多线路台（relay+proxy）失败时把另一条好路一起拉黑，会让
     *        第一轮永远选不出来。
     * @param broad 这一族是否占了全源太大比例（那种族一扣冷却就是全源陪跑）
     * @param familyHops 这一族在本次自救链里已经被用过几次
     * @param perFamilyLimit 同一族在一次自救链里最多用几次（单簇档不生效）
     * @param quality 同一个候选池里谁先跳：档内保持方向顺序，见 [HopQuality]
     */
    fun plan(
        candidates: List<Channel>,
        excluded: Set<String>,
        familyOf: (Channel) -> List<String>,
        cooling: (String) -> Boolean,
        remaining: (String) -> Long,
        avoid: Set<String> = emptySet(),
        broad: (String) -> Boolean = { false },
        familyHops: (String) -> Int = { 0 },
        perFamilyLimit: Int = Int.MAX_VALUE,
        quality: (Channel) -> Int = { 0 },
        sourceOf: (String) -> String = { "" },
    ): Plan {
        // 族形状要看「整条方向上的候选」，不能只看还没试过的那些：全试完的那一刻
        // 剩下的候选是空的，如果这时才去数族，永远数出「一个族都没有」，于是单簇源
        // 的终态文案会被误判成「多簇但挑不出来」。
        val all = candidates.map { c -> c to familyOf(c).filter { it.isNotBlank() }.distinct() }
        val known = LinkedHashSet<String>()
        all.forEach { (_, fams) -> fams.filter { it != LineFamily.OTHER }.forEach { known += it } }
        val tier = if (known.size >= 2 && known.none { broad(it) }) Tier.FAMILY else Tier.SEQUENTIAL
        val scanned = all.filter { (c, _) -> c.id !in excluded }
        if (scanned.isEmpty()) {
            return Plan(
                channel = null,
                tier = tier,
                reason = if (candidates.isEmpty()) Reason.NO_FAMILY else Reason.ALL_EXHAUSTED,
            )
        }
        return if (tier == Tier.SEQUENTIAL) sequential(scanned, cooling, remaining, tier, sourceOf) else
            familyAware(scanned, cooling, remaining, avoid, familyOf, familyHops, perFamilyLimit, tier, quality, sourceOf)
    }

    /**
     * 单簇源：族过滤没有信息量，按方向顺序挑。
     *
     * 唯一保留的判断是「整源一家都在冷却」——那不是某个台的问题，等它比挨个试一遍
     * 更省额度，所以统计 skipped 并给出最短等待，交给上层做一次整源倒计时。
     * 族额度在这里不生效：整源就一家，按族封顶等于一出门就不许动。
     */
    private fun sequential(
        scanned: List<Pair<Channel, List<String>>>,
        cooling: (String) -> Boolean,
        remaining: (String) -> Long,
        tier: Tier,
        sourceOf: (String) -> String,
    ): Plan {
        val skipped = mutableListOf<String>()
        var wait: Long? = null
        var waitSource = ""
        for ((c, fams) in scanned) {
            val real = fams.filter { it != LineFamily.OTHER }
            if (real.size == 1 && cooling(real[0])) {
                skipped += c.name
                val w = remaining(real[0])
                if (wait == null || w < wait!!) { wait = w; waitSource = sourceOf(real[0]) }
                continue
            }
            return Plan(
                channel = c,
                skipped = skipped,
                shortestWaitMs = wait,
                tier = tier,
                reason = Reason.OK,
                shortestWaitSource = waitSource,
            )
        }
        return Plan(
            channel = null,
            skipped = skipped,
            shortestWaitMs = wait,
            shortestWaitSource = waitSource,
            tier = tier,
            reason = if (skipped.isNotEmpty()) Reason.ALL_COOLING else Reason.NO_FAMILY,
        )
    }

    /**
     * 多簇源：两轮挑选。
     *
     *  1. 首选「有一族既不属于 avoid、也不在冷却」的台——那才真的换了一份额度；
     *  2. 退一步，只要有一族没在冷却就行（同族另有出口也能救）；
     *  3. 认不出族的台排最后，且永不参与冷却判断（不能凭空把它判死）。
     *
     * 两轮都在 [HopQuality] 排好的次序上走：方向决定先后，质量决定分档。
     * 顺序档（[sequential]）不走这一步——整源一家时所有台质量一样，重排没有意义。
     */
    private fun familyAware(
        scanned: List<Pair<Channel, List<String>>>,
        cooling: (String) -> Boolean,
        remaining: (String) -> Long,
        avoid: Set<String>,
        familyOf: (Channel) -> List<String>,
        familyHops: (String) -> Int,
        perFamilyLimit: Int,
        tier: Tier,
        quality: (Channel) -> Int,
        sourceOf: (String) -> String = { "" },
    ): Plan {
        val skipped = mutableListOf<String>()
        var wait: Long? = null
        var waitSource = ""
        val pool = mutableListOf<Channel>()
        val unknownPool = mutableListOf<Channel>()
        var quotaBlocked = 0
        for ((c, fams) in scanned) {
            val real = fams.filter { it != LineFamily.OTHER }
            if (real.isEmpty()) {
                unknownPool += c
                continue
            }
            val open = real.filterNot(cooling)
            if (open.isEmpty()) {
                skipped += c.name
                val w = real.minOf { remaining(it) }
                if (wait == null || w < wait!!) {
                    wait = w
                    waitSource = real.minByOrNull { remaining(it) }?.let(sourceOf) ?: ""
                }
                continue
            }
            if (open.all { familyHops(it) >= perFamilyLimit }) {
                quotaBlocked++
                continue
            }
            pool += c
        }
        val unknown = unknownPool.size
        // 方向决定先后，质量决定分档：同一方向上「最近但只剩一条线」的台，会让位给
        // 稍远一点但还稳的台。跳台额度比多走两个台名贵得多。
        val ranked = HopQuality.rank(pool, quality)
        // 用传进来的 familyOf，而不是再算一遍：调用方的族口径（含 302 终点、出画
        // 反证）才是权威，这里自己重算会让两处慢慢分叉。
        ranked.firstOrNull { c ->
            familyOf(c).any { it != LineFamily.OTHER && it !in avoid && !cooling(it) }
        }?.let { return Plan(it, skipped, wait, true, tier, Reason.OK, unknown, waitSource) }
        ranked.firstOrNull()?.let { return Plan(it, skipped, wait, false, tier, Reason.OK, unknown, waitSource) }
        unknownPool.firstOrNull()?.let { return Plan(it, skipped, wait, false, tier, Reason.OK, unknown, waitSource) }
        return Plan(
            channel = null,
            skipped = skipped,
            shortestWaitMs = wait,
            tier = tier,
            reason = when {
                skipped.isNotEmpty() -> Reason.ALL_COOLING
                quotaBlocked > 0 -> Reason.ALL_EXHAUSTED
                else -> Reason.NO_FAMILY
            },
            unknownFamily = unknown,
            shortestWaitSource = waitSource,
        )
    }
}