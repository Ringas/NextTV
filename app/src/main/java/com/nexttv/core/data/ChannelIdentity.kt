// SPDX-License-Identifier: GPL-3.0-only
// Next TV — Compose for TV implementation.
package com.nexttv.core.data

import java.util.Locale

/**
 * Cross-source channel identity.
 *
 * Every rule here is a pure function of the channel's own metadata so the merge
 * plan stays deterministic across refreshes and process restarts.
 */
enum class ChannelQuality(val rank: Int) { SD(0), HD(1), FHD(2), UHD(3) }

object ChannelIdentity {

    private val whitespace = Regex("\\s+")
    private val punctuation = Regex("[\\s\\-_.·•:：\\[\\]【】\"'`/\\\\]")
    private val parens = Regex("\\([^)]*\\)")
    private val cctv = Regex("(?i)(?:cctv|中央(?:电视台)?)[\\s-]*(\\d{1,2})\\s*(\\+|plus|加)?")
    private val numericQuality = Regex("(?i)(2160|1080|720)[pP]?")
    private val chineseDigits = mapOf(
        '一' to '1', '二' to '2', '三' to '3', '四' to '4', '五' to '5', '六' to '6',
        '七' to '7', '八' to '8', '九' to '9',
    )

    /** Tokens that only describe presentation, never the channel itself. */
    private val decoration = Regex(
        "(?i)(高清|超清|标清|蓝光|原画|4K|8K|UHD|FHD|HD|1080P?|720P?|2160P?|频道|电视台|台|测试|备用|线路\\d*)"
    )

    /** Query parameters that rotate per session and carry no channel identity. */
    private val volatileParams = setOf(
        "token", "sign", "signature", "expires", "expire", "auth", "key", "ts", "time",
        "timestamp", "t", "nonce", "st", "e",
    )

    /** 4K / 8K / UHD / 2160P stay independent cards (user decision, 2026-12-03). */
    fun isUltraHighDefinition(name: String): Boolean {
        val lower = name.lowercase(Locale.ROOT)
        return "4k" in lower || "8k" in lower || "uhd" in lower ||
            "2160" in lower || "4320" in lower
    }

    fun quality(name: String): ChannelQuality {
        val lower = name.lowercase(Locale.ROOT)
        if (isUltraHighDefinition(lower)) return ChannelQuality.UHD
        if ("1080" in lower || "fhd" in lower || "全高清" in lower) return ChannelQuality.FHD
        if ("720" in lower || "高清" in lower || "hd" in lower) return ChannelQuality.HD
        return ChannelQuality.SD
    }

    /** `CCTV1 / cctv-1 / cctv1.cn / CCTV-1` collapse to one key; unknown ids keep their shape. */
    fun canonicalTvgId(raw: String): String {
        var id = raw.trim().lowercase(Locale.ROOT)
        if (id.isEmpty()) return ""
        id = id.replace(whitespace, "")
        id = id.removeSuffix(".cn").removeSuffix(".tv").removeSuffix(".com")
        id = punctuation.replace(id, "")
        cctv.find(id)?.let { match ->
            val plus = if (match.groupValues[2].isNotEmpty()) "plus" else ""
            return "cctv${match.groupValues[1]}$plus"
        }
        return id
    }

    /**
     * Name normalisation used only for matching: presentation words and台标
     * punctuation are dropped, Chinese numerals folded, CCTV forms unified.
     */
    fun canonicalName(raw: String): String {
        var name = raw.trim()
        if (name.isEmpty()) return ""
        name = buildString(name.length) {
            name.forEach { ch ->
                append(
                    when {
                        ch == '\u3000' -> ' '
                        ch.code in 0xFF01..0xFF5E -> (ch.code - 0xFEE0).toChar()
                        else -> ch
                    }
                )
            }
        }
        name = name.map { ch -> chineseDigits[ch] ?: ch }.joinToString("")
        cctv.find(name)?.let { match ->
            val plus = if (match.groupValues[2].isNotEmpty()) "plus" else ""
            return "cctv${match.groupValues[1]}$plus"
        }
        name = name.lowercase(Locale.ROOT)
        name = decoration.replace(name, "")
        name = parens.replace(name, "")
        name = punctuation.replace(name, "")
        return name
    }

    /**
     * Identity of the stream itself: host + path with only rotating query
     * parameters removed. Same stream mirrored under different names/ids matches.
     */
    fun urlFingerprint(url: String): String {
        val raw = url.trim()
        if (raw.isEmpty()) return ""
        val parsed = runCatching { java.net.URI(raw) }.getOrNull() ?: return ""
        val host = parsed.host?.lowercase(Locale.ROOT) ?: return ""
        val port = parsed.port.takeIf { it > 0 && it != 80 && it != 443 }?.let { ":$it" }.orEmpty()
        val path = parsed.path.orEmpty().trimEnd('/').ifEmpty { "/" }
        val query = parsed.rawQuery.orEmpty()
            .split('&')
            .filter { it.isNotBlank() }
            .filterNot { pair ->
                val key = pair.substringBefore('=').lowercase(Locale.ROOT)
                key in volatileParams
            }
            .sorted()
            .joinToString("&")
        return host + port + path + if (query.isEmpty()) "" else "?$query"
    }

    /** Character-set overlap, used only by the loose mode. */
    fun nameSimilarity(a: String, b: String): Double {
        if (a.isEmpty() || b.isEmpty()) return 0.0
        if (a == b) return 1.0
        val sa = a.toSet()
        val sb = b.toSet()
        val shared = sa.count { it in sb }
        return shared.toDouble() / maxOf(sa.size, sb.size)
    }
}
