// SPDX-License-Identifier: GPL-3.0-only
// Next TV — Compose for TV implementation.
package com.nexttv.core.data
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue

import android.content.Context
import androidx.core.content.edit
import android.content.SharedPreferences
import android.app.UiModeManager
import android.os.Build
import kotlin.properties.ReadWriteProperty
import kotlin.reflect.KProperty

/**
 * 应用设置。全部用 SharedPreferences 持久化，不依赖任何账号或会员。
 */
class Prefs(context: Context) {

    private val appContext = context.applicationContext
    private val sp = appContext.getSharedPreferences("nexttv", Context.MODE_PRIVATE)
    /**
     * Captured before any migration writes a marker: an install that already ran
     * this app carries aspect_model_v2, a clean install does not. New defaults
     * belong to the clean install only; an upgrade keeps the behaviour the user
     * already had.
     */
    private val upgradedInstall = sp.contains("aspect_model_v2")
    /** Compose-observable so switching 换台保留画面 applies to the running player. */
    private var keepFrameState by androidx.compose.runtime.mutableStateOf(sp.getBoolean("keep_last_frame", true))
    private val secrets = SecretStore(context)
    private val secretCache = HashMap<String, Pair<String, String>>()

    /** Non-null means the encrypted source list could not be read/written safely. */
    @Volatile private var sourcesReadFailure: String? = null
    @Volatile private var sourcesWriteFailure: String? = null

    fun sourceConfigFailure(): String? = sourcesReadFailure ?: sourcesWriteFailure

    @Volatile private var motionCache:Boolean?=null
    private var motionRevision by androidx.compose.runtime.mutableIntStateOf(0)
    // SharedPreferences stores listeners weakly. R8 must retain this owning strong field.
    @androidx.annotation.Keep
    private val motionListener=android.content.SharedPreferences.OnSharedPreferenceChangeListener { _,key->if(key==null||key=="light_glass"){lightGlassState=sp.getBoolean("light_glass",false);syncSplashNightMode(lightGlassState)};if(key==null||key=="channel_previews")previewsState=sp.getBoolean("channel_previews",false);if(key==null||key=="reduce_motion"){val value=sp.getBoolean("reduce_motion",false);if(motionCache!=value){motionCache=value;motionRevision++}} }
    var reduceMotion:Boolean
        get(){motionRevision;return motionCache?:sp.getBoolean("reduce_motion",false).also{motionCache=it}}
        set(value){if(motionCache!=value){motionCache=value;motionRevision++};sp.edit { putBoolean("reduce_motion",value) }}
    private var lightGlassState by androidx.compose.runtime.mutableStateOf(sp.getBoolean("light_glass", false))
    var lightGlass:Boolean
        get()=lightGlassState
        set(value){lightGlassState=value;sp.edit { putBoolean("light_glass",value) };syncSplashNightMode(value)}
    private var previewsState by androidx.compose.runtime.mutableStateOf(sp.getBoolean("channel_previews", false))
    var channelPreviews:Boolean
        get()=previewsState
        set(value){previewsState=value;sp.edit { putBoolean("channel_previews",value) }}
    init {
        sp.registerOnSharedPreferenceChangeListener(motionListener)
        syncSplashNightMode(lightGlassState)
    }

    /**
     * Old model: 3 was 智能, which resolved to FIT or ZOOM. New model: 3 is 4:3.
     * Migrate once so an existing "smart" route never silently becomes a fixed
     * 4:3 frame. The App runs this on its IO worker before the first cache load,
     * so a large preference set never delays first paint.
     */
    fun migrateAspectModel(){
        if(sp.getBoolean("aspect_model_v2", false))return
        val editor=sp.edit()
        sp.all.forEach{(key,value)->if(key.startsWith("route_aspect_")&&value is Int&&value==3)editor.putInt(key,0)}
        if(sp.getInt("player_aspect",-1)==3)editor.putInt("player_aspect",0)
        editor.putBoolean("aspect_model_v2",true).apply()
    }

    /**
     * First-install defaults differ from what an upgrade should keep. A clean
     * install starts with dead-route hiding and standard fuzzy merge, because the
     * first subscription a user imports is exactly where half-dead lineups hurt.
     * An upgrade writes the previous defaults for the keys it never stored, so a
     * user who never touched the switch keeps the behaviour they are used to.
     */
    fun migrateDefaultSettings() {
        if (sp.getBoolean("defaults_v2", false)) return
        val legacy = legacyDefaultWrites(
            upgraded = upgradedInstall,
            hasHide = sp.contains("hide_unavailable_routes"),
            hasMerge = sp.contains("merge_channels_similar"),
            crossSource = mergeChannelsAcrossSources,
        )
        sp.edit {
            legacy?.hideUnavailableRoutes?.let { putBoolean("hide_unavailable_routes", it) }
            legacy?.mergeSimilarMode?.let { putString("merge_channels_similar", it) }
            if (legacy != null) putBoolean("route_probe_started", true)
            putBoolean("defaults_v2", true)
        }
    }

    /**
     * Android 12 reads the splash-screen palette from the system night resources,
     * while Next TV's light theme is an in-app preference. The v31 splash palette
     * deliberately uses the inverse qualifier (night = light app theme), so the
     * next cold start opens on exactly the canvas the Compose cover will use.
     */
    private fun syncSplashNightMode(light:Boolean){
        if(Build.VERSION.SDK_INT<Build.VERSION_CODES.S)return
        runCatching{
            appContext.getSystemService(UiModeManager::class.java)?.setApplicationNightMode(
                if(light)UiModeManager.MODE_NIGHT_YES else UiModeManager.MODE_NIGHT_NO,
            )
        }
    }
    /** 启动时自动更新播放源 */
    var autoUpdateOnStart by booleanSetting("auto_update", true)

    /** 启动时自动更新节目单 */
    var autoUpdateEpg by booleanSetting("auto_update_epg", true)

    var keepLastFrame:Boolean
        get()=keepFrameState
        set(value){keepFrameState=value;sp.edit{putBoolean("keep_last_frame",value)}}

    /**
     * 默认开启：第三方源里失效线路很常见，装完就看得到「无法打开播放源」。
     * 探测只在首页空闲时快扫，播放中低并发小批量，超时先记疑似再确认。
     */
    var hideUnavailableRoutes by booleanSetting("hide_unavailable_routes", true)

    /** Set once the first launch sweep has run, so a clean install gets a quiet minute. */
    var routeProbeStarted by booleanSetting("route_probe_started", false)

    /** 开启后拒绝 http:// 订阅、节目单与播放地址；默认关闭以兼容局域网 IPTV。 */
    var httpsOnly by booleanSetting("https_only", false)

    /** 硬解优先，失败回落软解 */
    var hardwareFirst by booleanSetting("hw_first", true)

    /** 播放稳定后预热下一个频道，关闭可减少后台流量和解码开销 */
    var preloadNext by booleanSetting("preload_next", true)

    var preloadMode:Int
        get() = sp.getInt("preload_mode",if(preloadNext)1 else 0).coerceIn(0,3)
        set(value) = sp.edit { putInt("preload_mode",value) }
    var startLive by booleanSetting("start_live", false)

    /** 频道列表是否网格模式 */
    var showChannelLogos by booleanSetting("show_channel_logos", true)

    var gridMode by booleanSetting("grid_mode", true)
    /** 0 hidden, 1 always, 2 hourly, 3 half-hourly. Default is hidden per TV viewing preference. */
    var playerClockMode by intSetting("player_clock_mode", 0)

    /**
     * 0 original, 1 crop, 2 fill, 3 4:3, 4 16:9, 5 2.35:1.
     * Values 0..2 keep the old persisted meaning; old "smart" (3) is migrated
     * to original once by [migrateAspectModel].
     */
    var playerAspect:Int
        get() = sp.getInt("player_aspect", 0).coerceIn(0, 5)
        set(value) = sp.edit { putInt("player_aspect", value.coerceIn(0, 5)) }

    /** Per-route aspect, keyed by a salted route hash; changing one line never affects another. */
    fun routeAspect(key:String):Int =
        sp.getInt(routeAspectKey(key), 0).coerceIn(0,5)
    fun setRouteAspect(key:String, value:Int){
        sp.edit { putInt(routeAspectKey(key), value.coerceIn(0,5)) }
    }
    private fun routeAspectKey(key:String)="route_aspect_$key"

    /** 上次选中的分组（空串表示"全部"） */
    var selectedGroup by textSetting("selected_group", "")

    /** 上次播放的频道 */
    var lastChannelId by textSetting("last_channel", "")

    /** 当前生效的 EPG 地址（来自播放源或手动设置），静态加密存储。 */
    var epgUrl: String
        get() = readSecret("manual_epg_url", "")
        @Synchronized set(value) = writeSecret("manual_epg_url", value)

    @Synchronized
    fun migrateLegacyEpg(sourceUrls:Set<String>){
        if(sp.contains("manual_epg_url"))return
        val old=readSecret("epg_url", "")
        writeSecret("legacy_epg_url_backup",old)
        writeSecret("manual_epg_url",if(old in sourceUrls)""else old)
    }

    /** Re-encrypts values written by older builds. Safe to call more than once. */
    @Synchronized
    fun migrateSensitiveSettings(){
        SENSITIVE_KEYS.forEach { key ->
            val current = sp.getString(key, null) ?: return@forEach
            if (current.isEmpty() || secrets.isEncrypted(current)) return@forEach
            val sealed = secrets.seal(current) ?: run {
                if (key == "sources") sourcesWriteFailure = "订阅配置无法加密保存，请检查系统密钥"
                return@forEach
            }
            sp.edit { putString(key, sealed) }
            secretCache[key] = sealed to current
            if (key == "sources") { sourcesWriteFailure = null; sourcesReadFailure = null }
        }
    }
    val needsEpgMigration:Boolean get()=!sp.contains("manual_epg_url")

    /** 默认请求头，用于部分需要 UA/Referer 的源 */
    var defaultUserAgent by textSetting("ua", DEFAULT_UA)

    var defaultReferer by secretTextSetting("referer", "")

    /** 播放源配置（JSON） */
    var sourcesJson by secretTextSetting("sources", "")

    private data class FavoriteRead(val stored: Set<String>, val immutable: Set<String>)
    private var favoriteRead: FavoriteRead? = null

    val favorites: Set<String>
        @Synchronized get() {
            val stored = sp.getStringSet("favorites", emptySet()).orEmpty()
            val cached = favoriteRead
            if (cached?.stored === stored) return cached.immutable
            val immutable = java.util.Collections.unmodifiableSet(HashSet(stored))
            favoriteRead = FavoriteRead(stored, immutable)
            return immutable
        }

    @Synchronized
    fun removeFavorites(ids: Set<String>) {
        if (ids.isNotEmpty()) editFavorites { removeAll(ids) }
    }

    /** Legacy switch, kept only to migrate users into the new three-level mode. */
    var mergeChannelsAcrossSources by booleanSetting("merge_channels_across_sources", false)

    /**
     * Fuzzy merge level: standard (default) / off / loose. Exact identity is always
     * merged. Standard also requires the same measured resolution, so a 4K feed is
     * never folded into its 720p namesake.
     */
    var mergeSimilarModeRaw by textSetting("merge_channels_similar", "standard")

    val mergeSimilarMode: SimilarMergeMode
        get() = when (mergeSimilarModeRaw) {
            "standard" -> SimilarMergeMode.STANDARD
            "loose" -> SimilarMergeMode.LOOSE
            "off" -> SimilarMergeMode.OFF
            else -> if (mergeChannelsAcrossSources) SimilarMergeMode.STANDARD else SimilarMergeMode.OFF
        }

    /** healthKey -> "widthxheight" of the last decoded video track. */
    var routeResolutionsJson by textSetting("route_resolutions", "")

    var channelNumbersJson by textSetting("channel_numbers", "{}")

    fun isFavorite(channelId: String): Boolean = channelId in favorites

    @Synchronized
    fun toggleFavorite(channelId: String): Boolean = editFavorites {
        if (remove(channelId)) false else add(channelId)
    }

    fun isFavorite(channel: Channel): Boolean {
        val ids = favorites
        return channel.id in ids || channel.playbackRoutes.any { it.originalId in ids }
    }

    @Synchronized
    fun toggleFavorite(channel: Channel): Boolean = editFavorites {
        if (channel.id in this || channel.playbackRoutes.any { it.originalId in this }) {
            remove(channel.id)
            channel.playbackRoutes.forEach { remove(it.originalId) }
            false
        } else add(channel.id)
    }

    private fun editFavorites(change: MutableSet<String>.() -> Boolean): Boolean {
        val before = favorites
        val after = HashSet(before)
        val result = after.change()
        if (before != after) sp.edit { putStringSet("favorites", after) }
        return result
    }

    @Synchronized
    private fun readSecret(key: String, fallback: String): String {
        val raw = sp.getString(key, null) ?: return fallback
        secretCache[key]?.takeIf { it.first == raw }?.let { return it.second }
        return when (val result = secrets.read(raw)) {
            is SecretStore.Read.Value -> {
                secretCache[key] = raw to result.text
                if (key == "sources") sourcesReadFailure = null
                result.text
            }
            SecretStore.Read.Empty -> {
                secretCache[key] = raw to ""
                if (key == "sources") sourcesReadFailure = null
                fallback
            }
            is SecretStore.Read.Failed -> {
                secretCache.remove(key)
                if (key == "sources") sourcesReadFailure = "订阅配置无法解密，请检查系统密钥或重新添加订阅"
                fallback
            }
        }
    }

    @Synchronized
    private fun writeSecret(key: String, value: String) {
        val stored = if (value.isEmpty()) "" else secrets.seal(value)
        if (stored == null) {
            if (key == "sources") sourcesWriteFailure = "订阅配置无法加密保存，请检查系统密钥"
            return
        }
        sp.edit { putString(key, stored) }
        secretCache[key] = stored to value
        if (key == "sources") { sourcesWriteFailure = null; sourcesReadFailure = null }
    }

    private fun secretTextSetting(key: String, fallback: String) = setting(
        key, { readSecret(it, fallback) }, { name, value -> writeSecret(name, value) }
    )

    private fun intSetting(key: String, fallback: Int) = setting(
        key, { getInt(it, fallback) }, { name, value -> putInt(name, value) }
    )

    private fun booleanSetting(key: String, fallback: Boolean) = setting(
        key, { getBoolean(it, fallback) }, { name, value -> putBoolean(name, value) }
    )

    private fun textSetting(key: String, fallback: String) = setting(
        key, { getString(it, fallback) ?: fallback }, { name, value -> putString(name, value) }
    )

    private fun <T> setting(
        key: String,
        read: SharedPreferences.(String) -> T,
        write: SharedPreferences.Editor.(String, T) -> Unit
    ): ReadWriteProperty<Prefs, T> = object : ReadWriteProperty<Prefs, T> {
        override fun getValue(thisRef: Prefs, property: KProperty<*>): T = sp.read(key)

        override fun setValue(thisRef: Prefs, property: KProperty<*>, value: T) {
            sp.edit { write(key, value) }
        }
    }

    companion object {
        private val SENSITIVE_KEYS = listOf("sources", "manual_epg_url", "legacy_epg_url_backup", "epg_url", "referer")

        const val DEFAULT_UA =
            "Mozilla/5.0 (Linux; Android 9; TV) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0 Safari/537.36"
    }
}

/** Values a first-install-only default change writes for an install that already ran the app. */
internal data class LegacyDefaultWrites(
    val hideUnavailableRoutes: Boolean?,
    val mergeSimilarMode: String?,
)

/**
 * New defaults belong to a clean install. An upgrade that never stored the two
 * switches must be pinned to the values it resolved to before this build, so
 * enabling them by default never silently changes an existing library. Null
 * means "clean install, keep the new defaults".
 */
internal fun legacyDefaultWrites(
    upgraded: Boolean,
    hasHide: Boolean,
    hasMerge: Boolean,
    crossSource: Boolean,
): LegacyDefaultWrites? = if (!upgraded) null else LegacyDefaultWrites(
    hideUnavailableRoutes = if (hasHide) null else false,
    // "" resolved to STANDARD only when the legacy cross-source switch was on.
    mergeSimilarMode = if (hasMerge) null else if (crossSource) "standard" else "off",
)
