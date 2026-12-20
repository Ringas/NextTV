// SPDX-License-Identifier: GPL-3.0-only
package com.nexttv.core.tv

import com.nexttv.core.log.LogTags

import android.content.Context
import android.os.SystemClock
import android.provider.Settings
import android.util.Log

/**
 * 真机热调参数（做法学自 iqtvlite 的 PerfTuning）：把起播/选路里那些"只能靠实测
 * 才能定"的常数从代码里搬到 `settings global`，改一次不用重新构建装包。
 *
 * ```
 * adb shell settings put global nexttv_playback_min_buffer_ms 2500
 * adb shell settings put global nexttv_playback_max_buffer_ms 6000
 * adb shell settings put global nexttv_playback_bytes 33554432
 * adb shell settings put global nexttv_race_window_ms 300
 * adb shell settings put global nexttv_healthy_window_ms 0     # 0 = 关掉 B
 * adb shell settings put global nexttv_reuse_player 0          # 0 = 关掉 A
 * adb shell settings delete global nexttv_race_window_ms       # 恢复默认
 * ```
 *
 * 三条约束，为了不让"调参"变成"调崩"：
 *  - 只在**下次建播放器 / 下次换台**时读，不改已经在跑的会话。
 *  - 读 Settings 有 3 秒缓存；换台频率下不构成热点，也不进主线程循环。
 *  - 值一律钳到安全区间：Media3 要求 minBuffer >= afterRebuffer，越界直接夹紧，
 *    不让一条写错的 adb 命令把播放器调成必崩。
 */
internal object PerfTuning {
    private const val TAG = LogTags.PERF
    private const val PREFIX = "nexttv_"
    private const val TTL_MS = 3_000L

    private data class Entry(val at: Long, val value: String?)

    private val cache = HashMap<String, Entry>()
    private val reported = HashMap<String, String>()

    @Volatile
    private var resolver: android.content.ContentResolver? = null

    fun attach(context: Context) {
        resolver = context.applicationContext.contentResolver
    }

    private fun raw(name: String): String? {
        val now = SystemClock.elapsedRealtime()
        val hit = synchronized(cache) { cache[name] }
        if (hit != null && now - hit.at < TTL_MS) return hit.value
        val cr = resolver
        val value = if (cr == null) null else runCatching {
            Settings.Global.getString(cr, PREFIX + name)
        }.getOrNull()?.takeIf { it.isNotBlank() }
        synchronized(cache) { cache[name] = Entry(now, value) }
        return value
    }

    /** 只在值真的变了时打一行，避免每次换台刷屏。 */
    private fun report(name: String, text: String) {
        val changed = synchronized(reported) { reported.put(name, text) != text }
        if (changed) Log.i(TAG, text)
    }

    fun long(name: String, def: Long, min: Long = Long.MIN_VALUE, max: Long = Long.MAX_VALUE): Long {
        val text = raw(name) ?: return def
        val parsed = text.trim().toLongOrNull()
        if (parsed == null) {
            report(name, "override $name=\"$text\" 不是整数，按默认 $def")
            return def
        }
        val clamped = parsed.coerceIn(min, max)
        report(name, if (clamped == parsed) "override $name=$clamped（默认 $def）"
        else "override $name=$parsed 越界，夹到 $clamped")
        return clamped
    }

    fun int(name: String, def: Int, min: Int = Int.MIN_VALUE, max: Int = Int.MAX_VALUE): Int =
        long(name, def.toLong(), min.toLong(), max.toLong()).toInt()

    fun bool(name: String, def: Boolean): Boolean = when (raw(name)?.trim()?.lowercase()) {
        null -> def
        "1", "true", "on", "yes" -> true.also { report(name, "override $name=1（默认 $def）") }
        "0", "false", "off", "no" -> false.also { report(name, "override $name=0（默认 $def）") }
        else -> {
            report(name, "override $name 无法识别，按默认 $def")
            def
        }
    }

    /** 当前所有非空的覆盖项，给诊断层/日志用。 */
    fun overrides(): List<String> = synchronized(cache) {
        cache.entries.filter { it.value.value != null }
            .map { "${it.key}=${it.value.value}" }
            .sorted()
    }
}