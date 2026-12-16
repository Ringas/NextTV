// SPDX-License-Identifier: GPL-3.0-only
package com.nexttv.core.data

import android.content.Context
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

/** One persisted failure entry for a single playback route. */
data class RouteFailureRecord(
    val channelName: String,
    val routeLabel: String,
    val code: String,
    val message: String,
    val at: Long,
)

/**
 * Route-keyed failure history for the playback detail panel.
 *
 * 12-16 起只在本次运行内有效：坏线路记录**不再跨重启继承**（起播与预热方案
 * 规则 1「关机重启后不继承死名单」）。旧版本留下的 json 在 [attach] 里删掉。
 * 这里只是「这条线上一次为什么没成」的展示与排查材料，不参与任何判死决策。
 */
object RouteFailureJournal {
    private const val FILE_NAME = "route_failures.json"
    private const val MAX_RECORDS = 64
    private val records = ConcurrentHashMap<String, RouteFailureRecord>()
    private val writer = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "nexttv-route-failures").apply { isDaemon = true }
    }
    @Volatile private var journalFile: File? = null

    @Synchronized
    fun attach(context: Context) {
        if (journalFile != null) return
        val file = File(context.filesDir, FILE_NAME)
        journalFile = file
        // 不读回上一次运行的记录：重启后没有任何线路是「上一次被判坏的」。
        writer.execute { runCatching { file.delete() } }
    }

    private val hashKey = Regex("[0-9a-f]{64}")

    fun record(
        key: String,
        channelName: String,
        routeLabel: String,
        code: String,
        message: String,
        at: Long = System.currentTimeMillis(),
    ) {
        if (!hashKey.matches(key)) return
        records[key] = RouteFailureRecord(
            channelName = channelName.take(160),
            routeLabel = routeLabel.take(40),
            code = code.take(160),
            message = redactSensitive(message.take(300)),
            at = at,
        )
        if (records.size > MAX_RECORDS) {
            records.entries.sortedBy { it.value.at }.take(records.size - MAX_RECORDS)
                .forEach { records.remove(it.key, it.value) }
        }
    }

    fun get(key: String): RouteFailureRecord? = records[key]

    /** A successful play clears stale history for that route only. */
    @Synchronized
    fun clear(key: String) {
        if (hashKey.matches(key)) records.remove(key)
    }

    fun recent(limit: Int = 1): List<RouteFailureRecord> =
        records.values.sortedByDescending { it.at }.take(limit.coerceAtLeast(1))

    @Synchronized
    fun clear(context: Context) {
        records.clear()
        val file = journalFile ?: File(context.filesDir, FILE_NAME).also { journalFile = it }
        writer.execute { runCatching { file.delete() } }
    }
}
