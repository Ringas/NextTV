// SPDX-License-Identifier: GPL-3.0-only
// Next TV — Compose for TV implementation.
package com.nexttv.core.data

import java.security.MessageDigest
import java.util.Locale

/** Card class follows the decoded resolution, never the channel name alone. */
enum class ResolutionClass(val rank: Int) {
    NORMAL(0), UHD4K(1), UHD8K(2);

    companion object {
        fun of(width: Int, height: Int): ResolutionClass = when {
            height >= 4000 || width >= 7000 -> UHD8K
            height >= 2000 || width >= 3500 -> UHD4K
            else -> NORMAL
        }

        /** Provisional class until the stream is decoded once; the name is only a hint. */
        fun hint(name: String): ResolutionClass {
            val lower = name.lowercase(Locale.ROOT)
            return when {
                "8k" in lower || "4320" in lower -> UHD8K
                "4k" in lower || "uhd" in lower || "2160" in lower -> UHD4K
                else -> NORMAL
            }
        }
    }
}

/** Only the fuzzy layer is user-controlled; exact identity is always merged. */
enum class SimilarMergeMode { OFF, STANDARD, LOOSE }

data class MergeStats(
    val candidates: Int = 0,
    val cards: Int = 0,
    val folded: Int = 0,
    val multiRoute: Int = 0,
    val exactGroups: Int = 0,
    val similarGroups: Int = 0,
    val conflicts: Int = 0,
    /** 一张卡里同时收了 720p / 1080p / 4K 几种画质的数量（画质合卡）。 */
    val qualityMerged: Int = 0,
    val similarCandidates: Int = 0,
) {
    fun summary(): String =
        "跨源 $candidates 条线路 → $cards 张卡（合并 $folded，多线路 $multiRoute，冲突拒绝 $conflicts，画质合卡 $qualityMerged）"
}

data class MergeCard(val label: String, val sources: Int, val routes: Int, val evidence: String, val quality: ResolutionClass)

class MergePlan(
    val channels: List<Channel>,
    /** cardId -> original channel ids whose number/favorites should survive. */
    val inheritance: Map<String, List<String>>,
    val stats: MergeStats,
    val cards: List<MergeCard>,
)

private class RouteUnit(
    val channel: Channel,
    val route: ChannelRoute,
    val order: Int,
    val quality: ResolutionClass,
) {
    val name: String = route.channelName.ifBlank { channel.name }
    /**
     * 名字里的 4K/8K 到底是「台名的一部分」还是「画质后缀」：
     * CCTV4K超高清、苏州4K 的 4K 紧贴在台名后面（没有分隔符），这是独立频道，
     * 不能和 CCTV4中文国际、苏州新闻综合 并成一张卡；
     * 「江苏卫视 4K」「CCTV5 高清」这类带分隔符的只是画质后缀，仍然是同一个台。
     */
    val uhdInName: Boolean = gluedUhdSuffix(name)
    /** 合并键里的分界：台名自带 4K/8K 的独立频道不与普通台同组。 */
    val classKey: String = if (uhdInName) "u" else "n"
    val tvgId: String = route.tvgId.ifBlank { channel.tvgId }
    val canonicalId: String = ChannelIdentity.canonicalTvgId(tvgId)
    val canonicalName: String = ChannelIdentity.canonicalName(name)
    val urlKey: String = ChannelIdentity.urlFingerprint(route.url)
}

fun planChannelMerge(
    channels: List<Channel>,
    mode: SimilarMergeMode,
    sourceRank: Map<String, Int>,
    resolution: (ChannelRoute) -> ResolutionClass? = { null },
): MergePlan {
    var order = 0
    val units = ArrayList<RouteUnit>()
    channels.forEach { channel ->
        channel.playbackRoutes.distinctBy { it.url to it.sourceId }.forEach { route ->
            val name = route.channelName.ifBlank { channel.name }
            units += RouteUnit(channel, route, order++, resolution(route) ?: ResolutionClass.hint(name))
        }
    }
    if (units.isEmpty()) return MergePlan(emptyList(), emptyMap(), MergeStats(), emptyList())

    val parents = IntArray(units.size) { it }
    val evidence = HashMap<Int, String>()
    var exactGroups = 0
    var similarGroups = 0
    var conflicts = 0

    fun root(i: Int): Int {
        var x = i
        while (parents[x] != x) {
            parents[x] = parents[parents[x]]
            x = parents[x]
        }
        return x
    }

    fun unite(indices: List<Int>, key: String, similar: Boolean) {
        val roots = indices.map(::root).distinct()
        if (roots.size < 2) return
        val first = roots.first()
        roots.drop(1).forEach { parents[it] = first }
        evidence.putIfAbsent(first, key)
        if (similar) similarGroups++ else exactGroups++
    }

    // Exact pass 1 — the identical stream (host+path, volatile query removed).
    units.indices
        .filter { units[it].urlKey.isNotEmpty() }
        .groupBy { "${units[it].classKey}|url:${units[it].urlKey}" }
        .forEach { (key, members) -> unite(members, key, similar = false) }

    // Exact pass 2 — the same normalized tvg-id.
    units.indices
        .filter { units[it].canonicalId.isNotEmpty() }
        .groupBy { "${units[it].classKey}|id:${units[it].canonicalId}" }
        .forEach { (key, members) -> unite(members, key, similar = false) }

    // Exact pass 3 — the same normalized name, unless the ids contradict each other.
    units.indices
        .filter { units[it].canonicalName.isNotEmpty() }
        .groupBy { "${units[it].classKey}|name:${units[it].canonicalName}" }
        .forEach { (key, members) ->
            val ids = members.mapNotNull { units[it].canonicalId.ifBlank { null } }.distinct()
            if (ids.size > 1) {
                conflicts++
                return@forEach
            }
            unite(members, key, similar = false)
        }

    // Fuzzy pass — look-alike names, opt-in only.
    val threshold = when (mode) {
        SimilarMergeMode.OFF -> null
        SimilarMergeMode.STANDARD -> 0.75
        SimilarMergeMode.LOOSE -> 0.60
    }
    if (threshold != null) {
        val representatives = units.indices.groupBy(::root).values.map { it.first() }.sorted()
        val clusters = ArrayList<MutableList<Int>>()
        representatives.forEach { index ->
            val name = units[index].canonicalName
            if (name.isEmpty()) return@forEach
            val cluster = clusters.firstOrNull { members ->
                val rep = members.first()
                units[rep].uhdInName == units[index].uhdInName &&
                    ChannelIdentity.nameSimilarity(units[rep].canonicalName, name) >= threshold &&
                    idsCompatible(units, ::root, members, index)
            }
            if (cluster != null) cluster += index else clusters += mutableListOf(index)
        }
        clusters.filter { it.size > 1 }.forEach { cluster ->
            val members = cluster.flatMap { r -> units.indices.filter { root(it) == r } }
            unite(members, "sim:${units[cluster.first()].quality.rank}:${units[cluster.first()].canonicalName}", similar = true)
        }
    }

    val groups = units.indices.groupBy(::root)

    // How many cards the fuzzy layer would still be able to merge while it is off.
    var similarCandidates = 0
    if (mode == SimilarMergeMode.OFF) {
        val heads = groups.values.map { it.first() }
        for (i in heads.indices) for (j in i + 1 until heads.size) {
            val a = units[heads[i]]
            val b = units[heads[j]]
            if (a.route.sourceId == b.route.sourceId) continue
            if (a.uhdInName != b.uhdInName) continue
            if (a.canonicalName.isEmpty() || b.canonicalName.isEmpty()) continue
            if (!idsCompatible(units, ::root, listOf(heads[i]), heads[j])) continue
            if (ChannelIdentity.nameSimilarity(a.canonicalName, b.canonicalName) >= 0.75) similarCandidates++
        }
    }

    // 合卡之后同一个台剩下一张卡，这里统计的是「这一张卡里装了几种画质」。
    val qualityMerged = groups.values.count { members ->
        members.map { units[it].quality.rank }.distinct().size > 1
    }

    val out = ArrayList<Channel>(groups.size)
    val inheritance = HashMap<String, List<String>>(groups.size)
    val cards = ArrayList<MergeCard>()
    groups.entries.sortedBy { entry -> entry.value.minOf { units[it].order } }.forEach { (rootIndex, members) ->
        // One address is one line: keep the highest-priority source's copy of the same stream,
        // never show two routes pointing at the same address.
        val routes = members.map { units[it] }
            .sortedBy { sourceRank[it.route.sourceId] ?: Int.MAX_VALUE }
            .distinctBy { (it.urlKey.ifEmpty { it.route.url }) + "|" + headersKey(it.route) }
            .map { it.route }
        // 合卡后一张卡可能同时含 720p / 1080p / 4K：卡面按其中最高一档算，
        // 播放仍从最清晰的那条线路起（sortedRoutes 已按真实像素排）。
        val quality = units[members.first()].quality.let { first ->
            members.map { units[it].quality }.maxByOrNull { it.rank } ?: first
        }
        val display = members.minWithOrNull(
            compareBy(
                { sourceRank[units[it].route.sourceId] ?: Int.MAX_VALUE },
                { -units[it].quality.rank },
                { units[it].order },
            )
        )?.let { units[it] } ?: units[members.first()]
        val soleRoute = members.size == 1 && routes.size == 1
        val id = if (soleRoute) {
            display.channel.id
        } else {
            "m-" + sha256("${evidence[rootIndex] ?: "x"}|${quality.rank}|${units[members.first()].canonicalName}").take(16)
        }
        // 序号就是面向用户的"第几条线路"，必须先按真实像素排：ResolutionClass 只分
        // 4K/8K/普通三档，1080p 和 720p 同档时会被 URL 字母序左右，徽标里的"1/2"
        // 也就再也对不上"最清晰的那条"。未声明分辨率（0）排在已声明的后面，但顺序
        // 仍然稳定，不会在两次刷新之间乱跳。
        val sortedRoutes = routes.sortedWith(
            compareByDescending<ChannelRoute> { it.routePixels > 0L }
                .thenByDescending { it.routePixels }
                .thenByDescending { resolution(it) ?: ResolutionClass.hint(it.channelName) }
                .thenBy { sourceRank[it.sourceId] ?: Int.MAX_VALUE }
                .thenBy { it.url }
        )
        // 分组口径：只有 4K/8K 线路的台（CCTV4K、CCTV8K 这种）单独留在 4K 专区；
        // 只要这张卡里还有一条普通画质线路（江苏卫视 1080p + 4K），就并回它本来所在的
        // 分组，一条 4K 线路不该把整台搬到 4K 专区，也不该让同一台出现在两个分组里。
        // 只有「台本身就是超高清台」且「手里一条普通画质线路都没有」才进 4K 专区：
        // CCTV4K/CCTV8K 这类靠名字认定；CCTV16、湖南卫视这种普通台就算源里只给了
        // 一条 4K 线路，也仍然并回央视／卫视——4K 线路只是它的最高画质线路而已。
        val uhdChannel = units[members.first()].uhdInName
        val allUltra = members.all {
            val quality = units[it].quality
            quality == ResolutionClass.UHD4K || quality == ResolutionClass.UHD8K
        }
        val group = if (uhdChannel && allUltra) {
            M3uParser.GROUP_4K
        } else {
            members
                .sortedWith(
                    compareBy(
                        { sourceRank[units[it].route.sourceId] ?: Int.MAX_VALUE },
                        { units[it].order },
                    )
                )
                .map { units[it].channel.groupName }
                .firstOrNull { it.isNotBlank() && it != M3uParser.GROUP_4K }
                ?: Channel.DEFAULT_GROUP
        }
        out += display.channel.copy(id = id, routes = sortedRoutes, group = group)
        inheritance[id] = members.map { units[it].channel.id }.distinct()
        if (members.size > 1) {
            cards += MergeCard(
                label = display.channel.name,
                sources = members.map { units[it].route.sourceId }.distinct().size,
                routes = sortedRoutes.size,
                evidence = (evidence[rootIndex] ?: "").substringAfter(':').substringAfter(':'),
                quality = quality,
            )
        }
    }

    return MergePlan(
        channels = out,
        inheritance = inheritance,
        stats = MergeStats(
            candidates = units.size,
            cards = out.size,
            folded = (units.size - out.size).coerceAtLeast(0),
            multiRoute = out.count { it.playbackRoutes.size > 1 },
            exactGroups = exactGroups,
            similarGroups = similarGroups,
            conflicts = conflicts,
            qualityMerged = qualityMerged,
            similarCandidates = similarCandidates,
        ),
        cards = cards,
    )
}

/**
 * `CCTV4K超高清` / `苏州4K` → true：4K/8K 紧贴台名，是台名的一部分。
 * `江苏卫视 4K` / `CCTV5-高清` → false：前面是空格或分隔符，只是画质后缀。
 */
private val gluedUhd = Regex("(?i)(?<=[^\\s\\-_.·:：/])(?:4k|8k|uhd|2160p?|4320p?)")

private fun gluedUhdSuffix(name: String): Boolean = gluedUhd.containsMatchIn(name)

private fun idsCompatible(
    units: List<RouteUnit>,
    root: (Int) -> Int,
    members: List<Int>,
    candidate: Int,
): Boolean {
    val ids = members
        .flatMap { m -> units.indices.filter { root(it) == root(m) } }
        .mapNotNull { units[it].canonicalId.ifBlank { null } }
        .toSet()
    val candidateId = units[candidate].canonicalId
    if (candidateId.isEmpty()) return true
    return ids.isEmpty() || candidateId in ids
}

private fun sha256(value: String): String =
    MessageDigest.getInstance("SHA-256").digest(value.toByteArray()).joinToString("") { "%02x".format(it) }

/** Short label for the settings preview. */
fun ResolutionClass.label(): String = when (this) {
    ResolutionClass.NORMAL -> "1080/720"
    ResolutionClass.UHD4K -> "4K"
    ResolutionClass.UHD8K -> "8K"
}

/** Headers participate in route identity so an authenticated copy is not dropped. */
private fun headersKey(route: ChannelRoute): String =
    route.headers.entries.sortedBy { it.key.lowercase(Locale.ROOT) }
        .joinToString("&") { "${it.key.lowercase(Locale.ROOT)}=${it.value}" }
