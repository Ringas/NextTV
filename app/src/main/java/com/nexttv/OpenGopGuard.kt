// SPDX-License-Identifier: GPL-3.0-only
package com.nexttv

import java.nio.ByteBuffer

/**
 * 换台后第一帧能不能干净出画，取决于“第一个送进解码器的样本是不是可独立解码的起点”。
 *
 * 旧实现只认 AVC NAL type 5（IDR）/ HEVC IRAP，扫不到就 `return false`——连提取器
 * 已经给出的 key-frame 标志一起丢掉。遇到 open-GOP 的流（切片全是非 IDR 的 I/P，
 * SEI 里只带 recovery_point），旧实现永远等不到“起点”，只能空等到 5 s 上限再强行
 * 喂 mid-GOP 样本，结果就是「换台卡住几秒 + 花屏」。CGTN 系列（H.264 1080i）就是
 * 这种流：一个 4.7 s 分片里 232 个切片全是 type 1，type 5 个数为 0。
 *
 * 现在的判定顺序（任一命中即可开始解码）：
 *  1. SEI recovery_point（payload type 6）：open-GOP 流标准的“这里可以起解”信号；
 *  2. AVC IDR(5) / HEVC IRAP(16..21)；
 *  3. 提取器给的 key-frame 标志（TS 的 random_access_indicator 等）。
 * 三者都没有才继续丢样本，并由调用方用 1 s 上限兜底（见 MAX_OPEN_GOP_WAIT_MS）。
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
            // SEI：AVC=6，HEVC 前缀=39 / 后缀=40，里面可能带 recovery_point
            val isSei = if (mime == "video/avc") type == 6 else type == 39 || type == 40
            if (isSei && seiHasRecoveryPoint(bytes, headerIndex + 1, limit)) return true
            i = headerIndex
        }
        i++
    }
    // 扫完既没有 IDR/IRAP、也没有 recovery_point。这里不看提取器的 key-frame 标志：
    // TS 的 random_access_indicator 在 open-GOP 流里经常把非 IDR 的 I 帧也标成关键帧，
    // 而参考帧不在解码器里，喂进去就是花屏（r8 的教训）。交给调用方用 1 s 上限兜底。
    return false
}

/**
 * 在 SEI RBSP 里走一遍 payloadType/size，找 payload type 6（recovery_point）。
 * 只读不写，越界一律当“没有”。
 */
private fun seiHasRecoveryPoint(bytes: ByteBuffer, start: Int, limit: Int): Boolean {
    var i = start
    var guard = 0
    while (i < limit && guard++ < 8) {
        var payloadType = 0
        while (i < limit && (bytes.get(i).toInt() and 0xFF) == 0xFF) {
            payloadType += 0xFF
            i++
        }
        if (i >= limit) return false
        payloadType += bytes.get(i).toInt() and 0xFF
        i++
        var size = 0
        while (i < limit && (bytes.get(i).toInt() and 0xFF) == 0xFF) {
            size += 0xFF
            i++
        }
        if (i >= limit) return false
        size += bytes.get(i).toInt() and 0xFF
        i++
        if (payloadType == 6) return true
        if (size <= 0 || i + size > limit) return false
        i += size
    }
    return false
}

/** 守卫的最近一次结果，供诊断串（gop=…）直接看到，不必抓 logcat。 */
internal object OpenGopState {
    @Volatile
    var outcome: String = "none"

    @Volatile
    var lastWaitMs: Long = 0L

    fun markReady(reason: String, waitMs: Long) {
        outcome = if (waitMs <= 0L) "ok:$reason" else "ok:$reason+$waitMs"
        lastWaitMs = waitMs
    }

    fun markTimeout(waitMs: Long) {
        outcome = "timeout:$waitMs"
        lastWaitMs = waitMs
    }
}
