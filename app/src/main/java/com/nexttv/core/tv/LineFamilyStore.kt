// SPDX-License-Identifier: GPL-3.0-only
package com.nexttv.core.tv

import com.nexttv.core.log.LogTags

import android.content.Context
import java.io.File
import java.util.concurrent.Executors

/**
 * 把 [LineFamily] 的两级硬证据（302 终点、出画反证）落到磁盘，跨进程重启还在。
 *
 * 为什么只存这两级、又为什么要 TTL：
 * - 结构层每次 reindex 都能重算，存它没有意义。
 * - 终点和出画是**实测**来的，重启就忘，等于每次冷启动的头两台都要重新踩一遍同样的坑。
 * - 但上游会变：网关换机房、CDN 换跳转、订阅换源，昨天正确的结论今天可能就是错的。
 *   所以每条都带时间戳，7 天后自动作废——过期结论比没有结论更糟。
 *
 * 文件是一行一条的 TSV，读坏了大不了当空表；写入走后台单线程并原子替换，
 * 永远不阻塞起播。
 */
internal object LineFamilyStore {
    private const val FILE = "line-family.tsv"
    private const val TTL_MS = 7L * 24 * 60 * 60 * 1000
    private const val MAX_ENTRIES = 1_600

    private val io = Executors.newSingleThreadExecutor { r -> Thread(r, "line-family-store").apply { isDaemon = true } }

    @Volatile private var attached = false

    /** 开机调用一次：先把上次的结论读回来，再把「学了就落盘」接上。 */
    fun attach(ctx: Context) {
        if (attached) return
        attached = true
        val app = ctx.applicationContext
        val file = File(app.filesDir, FILE)
        val (learned, splits) = runCatching { read(file) }.getOrDefault(emptyMap<String, String>() to emptySet<String>())
        LineFamily.restore(learned, splits)
        runCatching {
            android.util.Log.w(LogTags.FAMILY, "restore learned=${learned.size} split=${splits.size}（TTL 7d）")
        }
        LineFamily.persist = { snapshot -> runCatching { io.execute { runCatching { write(file, snapshot) } } } }
    }

    private fun read(file: File): Pair<Map<String, String>, Set<String>> {
        if (!file.exists()) return emptyMap<String, String>() to emptySet()
        val now = System.currentTimeMillis()
        val learned = HashMap<String, String>()
        val splits = HashSet<String>()
        file.forEachLine { line ->
            val parts = line.split('\t')
            if (parts.size < 3) return@forEachLine
            val ts = parts[1].toLongOrNull() ?: return@forEachLine
            if (now - ts > TTL_MS || ts - now > 60_000L) return@forEachLine
            when (parts[0]) {
                "u" -> if (parts.size >= 4 && parts[2].isNotBlank() && parts[3].isNotBlank()) learned[parts[2]] = parts[3]
                "s" -> if (parts[2].isNotBlank()) splits += parts[2]
            }
        }
        return learned to splits
    }

    private fun write(file: File, snapshot: LineFamily.Snapshot) {
        val now = System.currentTimeMillis()
        val lines = ArrayList<String>(snapshot.upstream.size + snapshot.split.size)
        snapshot.upstream.entries.take(MAX_ENTRIES).forEach { (start, end) ->
            if (start.isNotBlank() && end.isNotBlank()) lines += "u\t$now\t$start\t$end"
        }
        snapshot.split.take(MAX_ENTRIES).forEach { prefix ->
            if (prefix.isNotBlank()) lines += "s\t$now\t$prefix"
        }
        val tmp = File(file.parentFile, "$FILE.tmp")
        tmp.writeText(lines.joinToString("\n"))
        if (!tmp.renameTo(file)) {
            file.writeText(lines.joinToString("\n"))
            tmp.delete()
        }
    }
}
