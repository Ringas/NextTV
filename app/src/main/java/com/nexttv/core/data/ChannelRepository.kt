// SPDX-License-Identifier: GPL-3.0-only
// Next TV — Compose for TV implementation.
package com.nexttv.core.data

import com.nexttv.core.io.*
import kotlinx.coroutines.CancellationException

import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import android.content.Context
import com.nexttv.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale

/**
 * 播放源仓库：负责订阅源的增删改、拉取、解析、本地缓存与合并后的频道列表。
 * 拉取失败时保留上一次的缓存，不会出现列表被清空的情况。
 */
class ChannelRepository(private val context: Context, private val prefs: Prefs) {
    var revision by androidx.compose.runtime.mutableIntStateOf(0);private set

    /**
     * Mirrors RouteHealth.revision into Compose state. Home/grid/browser read this
     * through [displayChannels], so a background probe can hide/restore a channel
     * without rebuilding the whole subscription table.
     */
    private var healthRevision by androidx.compose.runtime.mutableIntStateOf(0)
    val displayRevision: Int get() = healthRevision

    init {
        RouteHealth.onChanged = { healthRevision++ }
    }

    internal var onChannelsChanged:(()->Unit)?=null

    /** Real decoded size per route; drives 4K/8K card independence. */
    private val resolutions = ResolutionLedger({ prefs.routeResolutionsJson }, { prefs.routeResolutionsJson = it })

    var mergeStats by androidx.compose.runtime.mutableStateOf(MergeStats()); private set
    var mergeCards by androidx.compose.runtime.mutableStateOf<List<MergeCard>>(emptyList()); private set
    var mergePreviewChannels by androidx.compose.runtime.mutableStateOf(0); private set

    /** Playback reports the first decoded size; a class change rebuilds the table off the UI thread. */
    fun recordResolution(route: ChannelRoute, width: Int, height: Int) {
        if (!resolutions.record(route.healthKey, width, height)) return
        Thread {
            runCatching { rebuildChannelsAsyncInternal() }
        }.apply { isDaemon = true }.start()
    }

    private fun rebuildChannelsAsyncInternal() = applyChannels(rawChannels, persist = false)
    private val refreshMutex = Mutex()
    private val cache = ChannelCache(context)
    private val refresh = SubscriptionRefresh(context, prefs, cache)
    @Volatile private var configVersion = 0L

    /**
     * Non-null when the encrypted source list could not be read or parsed.
     * Startup refresh must not treat that as an empty subscription list.
     */
    var sourceConfigError by androidx.compose.runtime.mutableStateOf<String?>(null)
        private set

    /** 合并后的频道（已过滤） */
    @Volatile var channels: List<Channel> = emptyList()
        private set

    /**
     * Channel list after hiding unavailable routes. Playback and auto-skip keep
     * using [channels]; only browsing/selection surfaces use this list.
     */
    private var presentationCache: ChannelPresentationPolicy.Presentation? = null
    private var displayCacheRevision = -1
    private var displayCacheHide = false
    private var displayCacheSource: List<Channel>? = null

    private val presentation: ChannelPresentationPolicy.Presentation
        get() {
            // RouteHealth.revision is the authoritative token. The mirrored
            // Compose state can miss a callback when health is cleared from a
            // background refresh; comparing it to the repository token prevents
            // a stale hidden list from outliving the health entries it came from.
            val health = RouteHealth.revision
            if (healthRevision != health) healthRevision = health
            val hide = prefs.hideUnavailableRoutes
            val source = channels
            val cached = presentationCache
            if (cached == null || displayCacheSource !== source || displayCacheRevision != health ||
                displayCacheHide != hide) {
                displayCacheSource = source
                displayCacheRevision = health
                displayCacheHide = hide
                presentationCache = ChannelPresentationPolicy.build(
                    channels = source,
                    hideUnavailable = hide,
                    isAvailable = RouteHealth::isChannelAvailable,
                )
            }
            return checkNotNull(presentationCache)
        }

    /** Normal channels only: hidden channels never leak into 全部频道 or zapping. */
    val displayChannels: List<Channel> get() = presentation.normal

    /** Playable channels from the synthetic 隐藏 group; empty when hiding is off. */
    val hiddenGroupChannels: List<Channel> get() = presentation.hidden

    /**
     * Channel a numeric shortcut typed [number] should land on. Numbers are
     * permanent and gaps are allowed, so a missing number resolves to its nearest
     * live neighbour instead of failing the press.
     */
    fun channelForNumber(number: Int): Channel? = ChannelNumberPolicy.resolve(number, displayChannels)

    /** 分组顺序（按首次出现顺序，4K 专区固定排在最后） */
    var groups: List<String> = emptyList()
        private set

    /** Groups recomputed from visible channels, in the same 4K-last order. */
    val displayGroups: List<String>
        get() {
            val ordered = LinkedHashSet<String>()
            displayChannels.forEach { ordered.add(it.groupName) }
            val head = ordered.filter { it != M3uParser.GROUP_4K }
            val normal = if (ordered.contains(M3uParser.GROUP_4K)) head + M3uParser.GROUP_4K else head
            return if (hiddenGroupChannels.isNotEmpty() && GROUP_HIDDEN !in normal) normal + GROUP_HIDDEN else normal
        }

    @Volatile var sources: List<Source> = emptyList()
        private set

    /** 是否存在被过滤设置隐藏的频道，用于给出准确的空列表提示 */
    val hasLoadedChannels: Boolean get() = rawChannels.isNotEmpty()

    /** 合并与编号之前的原始频道列表 */
    private var rawChannels: List<Channel> = emptyList()

    // ---------------- 源管理 ----------------

    fun loadSources() {
        prefs.sourceConfigFailure()?.let { failure ->
            sourceConfigError = failure
            return
        }
        val json = prefs.sourcesJson
        if (json.isBlank()) {
            sourceConfigError = null
            sources = emptyList()
            prefs.migrateLegacyEpg(emptySet())
            return
        }
        val parsed = runCatching { SubscriptionSettingsCodec.decode(json) }.getOrElse { error ->
            sourceConfigError = "订阅配置解析失败，已保留原频道缓存：${error.message ?: "格式错误"}"
            return
        }
        sourceConfigError = null
        // 老版本自带的内置演示源已经移除，这里顺手清掉遗留项，避免它一直报错
        val cleaned = parsed.filterNot { it.id == LEGACY_BUILTIN_ID || it.url.startsWith("asset://") }
        val enriched=cleaned.map{source->if(source.epgUrl.isNotBlank())source else {
            val value=runCatching{File(context.filesDir,"pl_${source.id}.m3u").takeIf{it.exists()&&it.length()<=ImportPolicy.PLAYLIST_BYTES}?.useLines{lines->M3uParser.parse(lines.take(16).firstOrNull{it.trimStart('\uFEFF',' ').startsWith("#EXTM3U")}.orEmpty(),source.id).epgUrl}.orEmpty()}.getOrDefault("")
            source.copy(epgUrl=if(value.isBlank())""else runCatching{java.net.URI(source.url).resolve(value).toString()}.getOrDefault(value))
        }}
        sources = enriched
        if(prefs.needsEpgMigration)prefs.migrateLegacyEpg(enriched.map{it.epgUrl}.filter{it.isNotBlank()}.toSet())
        if(enriched!=cleaned)saveSources()
        if (cleaned.size != parsed.size) saveSources()
    }

    fun saveSources(): Boolean {
        prefs.sourcesJson = SubscriptionSettingsCodec.encode(sources)
        val failure = prefs.sourceConfigFailure()
        if (failure != null) {
            sourceConfigError = failure
            return false
        }
        sourceConfigError = null
        return true
    }

    @Synchronized fun upsertSource(source: Source) {
        configVersion++
        // A new library starts at 1, including libraries emptied by older app versions.
        if (sources.isEmpty()) prefs.channelNumbersJson = "{}"
        val idx = sources.indexOfFirst { it.id == source.id }
        val activationChanged = idx >= 0 && sources[idx].enabled != source.enabled
        sources = if (idx >= 0) {
            sources.toMutableList().also { it[idx] = source }
        } else {
            sources + source
        }
        saveSources()
        if (activationChanged) applyChannels(rawChannels, persist = false)
    }

    /** UI 调用入口：整表重建可能涉及上万条稳定 ID，放到 Default 线程执行。 */
    suspend fun upsertSourceAsync(source: Source) = withContext(Dispatchers.Default) { upsertSource(source) }

    suspend fun removeSourceAsync(id: String) = withContext(Dispatchers.Default) { removeSource(id) }

    suspend fun rebuildChannelsAsync() = withContext(Dispatchers.Default) { rebuildChannels() }

    /**
     * Source order is the user's priority: the first source wins a card's display fields
     * and its first playback route. Moving a row re-ranks without touching config fields.
     */
    @Synchronized fun moveSource(id: String, delta: Int) {
        val index = sources.indexOfFirst { it.id == id }
        val target = index + delta
        if (index < 0 || target !in sources.indices) return
        configVersion++
        sources = sources.toMutableList().also { it.add(target, it.removeAt(index)) }
        saveSources()
        applyChannels(rawChannels, persist = false)
    }

    suspend fun moveSourceAsync(id: String, delta: Int) = withContext(Dispatchers.Default) { moveSource(id, delta) }

    @Synchronized fun removeSource(id: String) {
        configVersion++
        sources = sources.filterNot { it.id == id }
        if (sources.isEmpty()) prefs.channelNumbersJson = "{}"
        saveSources()
        prefs.removeFavorites(rawChannels.filter{it.sourceId==id}.map{it.id}.toSet())
        applyChannels(rawChannels.filterNot{it.sourceId==id})
        cache.deleteSourceCache(id)
        RouteHealth.clearSource(id)
    }

    // ---------------- 缓存 ----------------

    fun loadCache() {
        loadSources()
        val cached = runCatching { cache.loadChannels() }.getOrNull()
        if (cached != null) {
            val (list, legacy, plaintextAtRest) = cached
            val migrated = if(legacy)sources.flatMap{source->cache.readSourceCache(source.id, source.url).orEmpty()}else emptyList()
            val repaired = if (list.isEmpty() && sources.isNotEmpty()) {
                sources.flatMap { source -> cache.readSourceCache(source.id, source.url).orEmpty() }
            } else emptyList()
            val migrateAtRest = plaintextAtRest && !BuildConfig.DEBUG
            applyChannels(migrated.ifEmpty { repaired.ifEmpty { list } }, persist = legacy || repaired.isNotEmpty() || migrateAtRest)
            return
        }
        // channels.json is corrupt: rebuild from the per-source playlist backups instead of showing an empty home.
        val fromSources = sources.flatMap { source ->
            cache.readSourceCache(source.id, source.url).orEmpty()
        }
        if (fromSources.isNotEmpty()) {
            applyChannels(fromSources, persist = true)
        }
    }

    fun importLegacyCache(raw:String,url:String,favoriteUrls:Set<String>,lastUrl:String) {
        if(sources.isNotEmpty()||raw.isBlank()||url.isBlank())return
        val source=Source("nexttv-upgrade","家庭订阅源",url)
        val parsed=runCatching{M3uParser.parse(raw,source.id)}.getOrElse{return}
        upsertSource(source)
        raw.byteInputStream().use { cache.writeSourceCache(source.id, it) }
        applyChannels(parsed.channels)
        parsed.epgUrl?.let{upsertSource(source.copy(epgUrl=it))}
        parsed.channels.filter{it.url in favoriteUrls}.forEach{if(!prefs.isFavorite(it.id))prefs.toggleFavorite(it.id)}
        parsed.channels.firstOrNull{it.url==lastUrl}?.let{prefs.lastChannelId=it.id}
    }

    @Synchronized
    internal fun rebuildChannels() = applyChannels(rawChannels, persist = false)

    private fun applyChannels(list: List<Channel>, persist: Boolean = true) {
        val canonical=list.map { c ->
            val id=M3uParser.stableChannelId(c.sourceId,c.name,c.tvgId)
            if(c.id!=id&&prefs.isFavorite(c.id)){if(!prefs.isFavorite(id))prefs.toggleFavorite(id);prefs.toggleFavorite(c.id)}
            if(prefs.lastChannelId==c.id)prefs.lastChannelId=id
            c.copy(id=id)
        }.distinctBy{it.id}
        // Upgrade old IDs while old cached URL/name evidence is still available.
        rawChannels.forEach { old ->
            val id=M3uParser.stableChannelId(old.sourceId,old.name,old.tvgId)
            if(old.id!=id&&prefs.isFavorite(old.id)){if(!prefs.isFavorite(id))prefs.toggleFavorite(id);prefs.toggleFavorite(old.id)}
            if(prefs.lastChannelId==old.id)prefs.lastChannelId=id
        }
        rawChannels = canonical
        val knownSources=sources.associateBy{it.id}
        val eligible = canonical.filter { c -> knownSources[c.sourceId]?.enabled == true && M3uParser.isPlayableUrl(c.url) }
        // Source order in the subscription list is the user's priority: first source wins
        // the card's display fields and the first playback route.
        val ranks = sources.mapIndexed { index, source -> source.id to index }.toMap()
        val plan = planChannelMerge(eligible, prefs.mergeSimilarMode, ranks) { resolutions.classOf(it.healthKey) }
        mergeStats = plan.stats
        mergeCards = plan.cards
        mergePreviewChannels = plan.channels.size
        val numbering=runCatching{org.json.JSONObject(prefs.channelNumbersJson.ifBlank{"{}"})}.getOrElse{org.json.JSONObject()}
        // Merged cards inherit the smallest number of any member so numbers do not jump.
        val assigned=mutableMapOf<String,Int>()
        val taken=mutableMapOf<Int,String>()
        plan.channels.forEach{c->
            val explicit=numbering.optInt(c.id).takeIf{n->n>0}
            val inherited=plan.inheritance[c.id].orEmpty().mapNotNull{numbering.optInt(it).takeIf{n->n>0}}.minOrNull()
            val candidate=explicit ?: inherited
            if(candidate!=null&&candidate !in taken){
                numbering.put(c.id,candidate);assigned[c.id]=candidate;taken[candidate]=c.id
            }
        }
        var nextNumber=(numbering.keys().asSequence().map{numbering.optInt(it)}.maxOrNull()?:0)+1
        plan.channels.filter{it.id !in assigned}.forEach{c->
            while(nextNumber in taken)nextNumber++
            numbering.put(c.id,nextNumber);assigned[c.id]=nextNumber;taken[nextNumber]=c.id;nextNumber++
        }
        val numberingJson=numbering.toString();if(numberingJson!=prefs.channelNumbersJson)prefs.channelNumbersJson=numberingJson
        val filtered = plan.channels.map { c -> c.copy(number = assigned.getValue(c.id)) }

        channels = filtered
        val ordered = LinkedHashSet<String>()
        filtered.forEach { ordered.add(it.groupName) }
        val head = ordered.filter { it != M3uParser.GROUP_4K }
        groups = if (ordered.contains(M3uParser.GROUP_4K)) head + M3uParser.GROUP_4K else head
        if (persist) runCatching { cache.saveChannels(rawChannels) }
        revision++
        onChannelsChanged?.invoke()
    }

    // ---------------- 刷新 ----------------

    data class RefreshResult(val ok: Int, val failed: Int, val updated: List<Source>, val epgUrl: String, val storageWarning: String = "")

    suspend fun refreshAll(respectAutoUpdate: Boolean = false, onProgress: (String) -> Unit = {}): RefreshResult = refreshMutex.withLock {
        withContext(Dispatchers.IO) {
            val snapshot = synchronized(this@ChannelRepository) {
                loadSources()
                RefreshSnapshot(configVersion, sources.toList(), rawChannels.groupBy(Channel::sourceId))
            }
            sourceConfigError?.let { error ->
                return@withContext RefreshResult(0, 0, snapshot.sources, prefs.epgUrl, error)
            }
            // A failed decrypt/parse must never be treated as an intentional empty list.
            if (snapshot.sources.isEmpty() && snapshot.previousBySource.isNotEmpty()) {
                return@withContext RefreshResult(0, 0, snapshot.sources, prefs.epgUrl,
                    "订阅配置为空，已保留原频道缓存")
            }
            val staged = linkedMapOf<String, File>()
            try {
                val batch = refresh.prepare(snapshot.sources, snapshot.previousBySource, staged, onProgress, respectAutoUpdate)
                val job = currentCoroutineContext()
                synchronized(this@ChannelRepository) {
                    job.ensureActive()
                    publishRefresh(snapshot, batch, staged)
                }
            } catch (limit: ImportLimitException) {
                synchronized(this@ChannelRepository) {
                    if (snapshot.version != configVersion) return@synchronized supersededRefresh()
                    val message = limit.message ?: "导入超限，已保留原列表"
                    sources = sources.map { if (it.enabled) it.copy(lastError = message) else it }
                    saveSources()
                    RefreshResult(0, snapshot.sources.count(Source::enabled), sources, prefs.epgUrl)
                }
            } finally {
                staged.values.forEach { it.delete() }
                onProgress("")
            }
        }
    }

    private data class RefreshSnapshot(
        val version: Long,
        val sources: List<Source>,
        val previousBySource: Map<String, List<Channel>>
    )

    /** Called under the source lock after IO. A changed source invalidates the entire batch. */
    private fun publishRefresh(
        snapshot: RefreshSnapshot,
        batch: SubscriptionRefresh.PreparedRefresh,
        staged: Map<String, File>
    ): RefreshResult {
        if (configVersion != snapshot.version) return supersededRefresh()
        try {
            cache.saveChannels(batch.channels)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            return RefreshResult(0, snapshot.sources.count(Source::enabled), sources, prefs.epgUrl,
                "订阅更新失败：频道缓存无法写入，已保留原列表")
        }

        val unavailable = staged.count { (id, file) ->
            runCatching { file.inputStream().use { cache.writeSourceCache(id, it) } }.getOrDefault(false).not()
        }
        sources = batch.sources.map { source ->
            // A URL that parses to zero channels (HTML page, 404, unsupported
            // manifest) must not stay enabled and masquerade as a live source.
            if (source.enabled && source.channelCount == 0 && source.lastError.isNotBlank())
                source.copy(enabled = false) else source
        }
        val sourcesSaved = saveSources()
        prefs.removeFavorites(batch.expiredFavorites)
        applyChannels(batch.channels, persist = false)
        val warnings = buildList {
            if (unavailable > 0) add("$unavailable 个订阅备份未能保存")
            batch.storageWarning.takeIf { it.isNotBlank() }?.let(::add)
            if (!sourcesSaved) add("订阅配置无法加密保存")
        }
        val warning = if (warnings.isEmpty()) "" else "已更新频道，" + warnings.joinToString("，")
        return RefreshResult(batch.refreshed.size, batch.failed, sources, batch.guide, warning)
    }

    private fun supersededRefresh() = RefreshResult(0, 0, sources, prefs.epgUrl)

    // ---------------- 查询 ----------------

    fun channelsIn(group: String?, favoritesOnly: Boolean, query: String): List<Channel> {
        val fav = if (favoritesOnly) prefs.favorites else null
        var list = if (group == GROUP_HIDDEN) hiddenGroupChannels else displayChannels
        if (group != null && group.isNotBlank() && group != GROUP_ALL && group != GROUP_HIDDEN) {
            list = list.filter { it.groupName == group }
        }
        if (fav != null) list = list.filter { channel -> channel.id in fav || channel.playbackRoutes.any { it.originalId in fav } }
        if (query.isNotBlank()) {
            val q = query.trim().lowercase(Locale.ROOT)
            list = list.filter {
                it.name.lowercase(Locale.ROOT).contains(q) ||
                    it.groupName.lowercase(Locale.ROOT).contains(q) ||
                    (it.number > 0 && it.number.toString() == q)
            }
        }
        return list
    }

    // ---------------- JSON ----------------

    companion object {
        const val GROUP_ALL = "全部频道"
        const val GROUP_HIDDEN = ChannelPresentationPolicy.GROUP_HIDDEN

        /** 老版本内置演示源的固定 id，仅用于升级时清理 */
        private const val LEGACY_BUILTIN_ID = "builtin"

        /** 解析 "Key: Value" 每行一条的自定义请求头 */
        fun parseHeaders(raw: String): Map<String, String> {
            if (raw.isBlank()) return emptyMap()
            val out = HashMap<String, String>()
            raw.lineSequence().forEach { line ->
                val idx = line.indexOf(':')
                if (idx > 0) {
                    val key = line.substring(0, idx).trim()
                    val value = line.substring(idx + 1).trim()
                    if (key.isNotEmpty() && value.isNotEmpty() && out.size < M3uParser.MAX_HEADERS) out[key] = value
                }
            }
            return out
        }

    }
}
