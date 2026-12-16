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

    private val punctuation = Regex("[\\s\\-_.·•:：\\[\\]【】\"'`/\\\\]")
    private val parens = Regex("\\([^)]*\\)")

    /**
     * 台号 + 落款。`CCTV4K` / `CCTV8K` 的 K **紧贴台号**，属于台号本身：CCTV-4K、CCTV-8K 是
     * 独立的超高清频道，不是 CCTV4、CCTV8 的画质版，所以台号不同、天然分成两张卡。
     * 台号之后的文字是「落款」，CCTV4中文国际 / CCTV4欧洲 / CCTV4美洲 靠落款区分。
     */
    private val cctv = Regex("(?i)(?:cctv|中央(?:电视台)?)[\\s-]*(\\d{1,2})\\s*(k)?\\s*(\\+|plus|加)?")

    private val chineseDigits = mapOf(
        '一' to '1', '二' to '2', '三' to '3', '四' to '4', '五' to '5', '六' to '6',
        '七' to '7', '八' to '8', '九' to '9',
    )

    /**
     * Tokens that only describe presentation, never the channel itself.
     *
     * 4K/8K/UHD 在这里是"画质词"：写在落款之后（江苏卫视4K、CCTV16奥林匹克4K、广东4K超高清）
     * 只说明这是同一台的高清/超高清线路，合卡时才不会把一台拆成两张。
     * 唯一例外是紧贴 CCTV 台号的那种写法，见 [cctv]。
     */
    private val decoration = Regex(
        "(?i)(超高清|超清|高清|标清|蓝光|原画|4K|8K|UHD|FHD|HD|2160P?|1080P?|720P?|频道|电视台|套|台|测试|备用|线路\\d*)"
    )

    /**
     * 央视各台号的官方频道名。落款等于官方名（或干脆没写落款）时视为"不带变体"，
     * 这样有的源写 `CCTV4`、有的写 `CCTV4中文国际` 不会被拆成两张卡；
     * 官方名之外的落款（欧洲 / 美洲 / 海外版 …）算独立频道，各自成卡。
     */
    private val cctvOfficial = mapOf(
        1 to "综合", 2 to "财经", 3 to "综艺", 4 to "中文国际", 5 to "体育", 6 to "电影",
        7 to "国防军事", 8 to "电视剧", 9 to "纪录", 10 to "科教", 11 to "戏曲",
        12 to "社会与法", 13 to "新闻", 14 to "少儿", 15 to "音乐", 16 to "奥林匹克", 17 to "农业农村",
    )

    /** Query parameters that rotate per session and carry no channel identity. */
    private val volatileParams = setOf(
        "token", "sign", "signature", "expires", "expire", "auth", "key", "ts", "time",
        "timestamp", "t", "nonce", "st", "e",
    )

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

    /**
     * 一个台的身份键，`tvg-id` 和台名走**同一套**规则，两个信号看到的是同一个台。
     *
     * 规则只有三段：
     * 1. 台号：CCTV/中央N台；`CCTV4K` 的 K 算台号（→ `cctv4k`），与 `cctv4` 天生不同。
     * 2. 落款：台号之后、去掉画质词后剩下的文字；官方名或空 → 不带变体，其余原样保留。
     * 3. 非央视的台：名字去掉画质词就是身份键，括号内容保留（`（海外版）` 是另一个台）。
     *
     * 同一台的 4K / 1080p / 720p 线路因此得到同一个键（画质词被丢掉），
     * 而编号里带 4K/8K 的独立频道得到不同的键。
     */
    fun identityKey(raw: String): String {
        var text = normalizeWidth(raw).trim()
        if (text.isEmpty()) return ""
        text = text.map { ch -> chineseDigits[ch] ?: ch }.joinToString("")
        text = text.lowercase(Locale.ROOT)
        text = text.removeSuffix(".cn").removeSuffix(".tv").removeSuffix(".com")

        // 括号里的内容可能是重要落款（（海外版）、（欧洲版）），先摘出来再一起归一。
        val inner = parens.findAll(text)
            .map { it.value.substring(1, it.value.length - 1) }
            .joinToString(" ")
        text = parens.replace(text, " ")

        val match = cctv.find(text)
        if (match != null) {
            val number = match.groupValues[1]
            val gluedK = match.groupValues[2].isNotEmpty()
            val plus = match.groupValues[3].isNotEmpty()
            if (gluedK) return "cctv${number}k"
            val rest = clean(text.substring(match.range.last + 1) + " " + inner)
            val official = if (plus) "体育赛事" else cctvOfficial[number.toIntOrNull() ?: -1].orEmpty()
            val suffix = when {
                rest.isEmpty() -> ""
                rest == official -> ""
                official == "中文国际" && rest == "国际" -> ""
                else -> "#$rest"
            }
            return "cctv$number${if (plus) "plus" else ""}$suffix"
        }
        return clean(text + " " + inner)
    }

    /** Presentation-only words and punctuation are dropped; what is left is the channel itself. */
    private fun clean(value: String): String {
        val stripped = decoration.replace(value, "")
        return punctuation.replace(stripped, "").lowercase(Locale.ROOT)
    }

    private fun normalizeWidth(value: String): String = buildString(value.length) {
        value.forEach { ch ->
            append(
                when {
                    ch == '\u3000' -> ' '
                    ch.code in 0xFF01..0xFF5E -> (ch.code - 0xFEE0).toChar()
                    else -> ch
                }
            )
        }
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