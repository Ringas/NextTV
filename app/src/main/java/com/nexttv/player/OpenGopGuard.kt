// SPDX-License-Identifier: GPL-3.0-only
package com.nexttv.player

import java.nio.ByteBuffer

/**
 * A live TS join can begin inside an open GOP: the first sample may be flagged
 * as a key frame while still being a non-IDR I frame whose references are not
 * in the decoder. MediaCodec then shows a corrupt picture or reports a decode
 * error. For AVC/HEVC read the Annex-B NAL type and only accept a true random
 * access point; other codecs keep trusting the extractor's key-frame flag.
 */
internal fun isRandomAccessPoint(mime: String?, data: ByteBuffer?, keyFrameFlag: Boolean): Boolean {
    if (mime != "video/avc" && mime != "video/hevc") return keyFrameFlag
    val source = data ?: return keyFrameFlag
    val bytes = source.duplicate()
    val limit = bytes.remaining()
    if (limit <= 0) return keyFrameFlag
    var i = 0
    while (i + 3 < limit) {
        val headerIndex = when {
            bytes.get(i) == 0.toByte() && bytes.get(i + 1) == 0.toByte() &&
                bytes.get(i + 2) == 1.toByte() -> i + 3
            i + 4 < limit && bytes.get(i) == 0.toByte() && bytes.get(i + 1) == 0.toByte() &&
                bytes.get(i + 2) == 0.toByte() && bytes.get(i + 3) == 1.toByte() -> i + 4
            else -> 0
        }
        if (headerIndex > 0 && headerIndex < limit) {
            val header = bytes.get(headerIndex).toInt()
            val type = if (mime == "video/avc") header and 0x1F else (header ushr 1) and 0x3F
            if (mime == "video/avc" && type == 5) return true
            if (mime == "video/hevc" && type in 16..21) return true
            i = headerIndex
        }
        i++
    }
    return false
}
