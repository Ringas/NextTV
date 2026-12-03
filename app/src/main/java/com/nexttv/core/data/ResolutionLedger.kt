// SPDX-License-Identifier: GPL-3.0-only
// Next TV — Compose for TV implementation.
package com.nexttv.core.data

import org.json.JSONObject

/**
 * Remembers the last decoded size of every playback route.
 *
 * Cards are split by real resolution, so 4K/8K streams never share a card with
 * 1080/720 ones even when their names are identical. The ledger is filled during
 * playback (zero extra network cost) and persisted so the split survives restarts.
 */
class ResolutionLedger(
    private val read: () -> String,
    private val write: (String) -> Unit,
) {
    private val sizes = LinkedHashMap<String, String>()
    private var loaded = false

    @Synchronized
    fun classOf(healthKey: String): ResolutionClass? {
        if (healthKey.isBlank()) return null
        ensureLoaded()
        val value = sizes[healthKey] ?: return null
        val parts = value.split('x')
        if (parts.size != 2) return null
        val width = parts[0].toIntOrNull() ?: return null
        val height = parts[1].toIntOrNull() ?: return null
        return ResolutionClass.of(width, height)
    }

    /** Returns true when the observation changed the route's class (a rebuild is worthwhile). */
    @Synchronized
    fun record(healthKey: String, width: Int, height: Int): Boolean {
        if (healthKey.isBlank() || width <= 0 || height <= 0) return false
        ensureLoaded()
        val size = "${width}x$height"
        val previous = sizes[healthKey]
        if (previous == size) return false
        val nextClass = ResolutionClass.of(width, height)
        val changed = previous == null || nextClass != previousClass(previous)
        sizes.remove(healthKey)
        sizes[healthKey] = size
        // Only a class change is worth a rebuild and a disk write; adaptive 1080→720 does neither.
        if (!changed) return false
        while (sizes.size > LIMIT) {
            val eldest = sizes.keys.firstOrNull() ?: break
            sizes.remove(eldest)
        }
        persist()
        return changed
    }

    private fun previousClass(size: String): ResolutionClass? {
        val parts = size.split('x')
        if (parts.size != 2) return null
        val width = parts[0].toIntOrNull() ?: return null
        val height = parts[1].toIntOrNull() ?: return null
        return ResolutionClass.of(width, height)
    }

    private fun ensureLoaded() {
        if (loaded) return
        loaded = true
        val raw = read()
        if (raw.isBlank()) return
        runCatching {
            val json = JSONObject(raw)
            json.keys().forEach { key ->
                val value = json.optString(key, "")
                if (value.isNotEmpty() && sizes.size < LIMIT) sizes[key] = value
            }
        }
    }

    private fun persist() {
        runCatching { write(JSONObject(sizes.toMap()).toString()) }
    }

    private companion object {
        const val LIMIT = 1200
    }
}
