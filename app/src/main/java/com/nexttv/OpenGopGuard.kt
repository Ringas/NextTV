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
 *  2. AVC IDR(5) / HEVC IRAP(16..21)。
 * 两者都没有就继续丢样本，直到出现真正的起点为止。非 MPEG-TS 容器（fMP4 的
 * AVCC/HVCC 长度前缀样本等）扫不了 NAL，直接信提取器的关键帧标志；TS 的
 * random_access_indicator 常把非 IDR 的 I 帧也标成关键帧，不能作为起解依据。
 * 会话层 8 s / 30 s 的首帧看门狗负责判死走不通的线路
 * （见 NextTvVideoRenderer.shouldDiscardDecoderInputBuffer）。
 */
internal fun isRandomAccessPoint(
    mime: String?,
    data: ByteBuffer?,
    keyFrameFlag: Boolean,
    containerMime: String? = null,
): Boolean {
    if (mime != "video/avc" && mime != "video/hevc") return keyFrameFlag
    // 只有 MPEG-TS 的样本是 Annex-B（能按 start code 扫 NAL）。fMP4/Matroska 的
    // AVCC/HVCC 是长度前缀，扫不出真实 NAL，只能信提取器的关键帧标志。
    if (containerMime != null && containerMime != "video/mp2t") return keyFrameFlag
    val source = data ?: return keyFrameFlag
    val bytes = source.duplicate()
    val limit = bytes.remaining()
    if (limit <= 0) return keyFrameFlag
    var i = 0
    var sawStartCode = false
    while (i + 3 < limit) {
        val headerIndex = when {
            bytes.get(i) == 0.toByte() && bytes.get(i + 1) == 0.toByte() &&
                bytes.get(i + 2) == 1.toByte() -> i + 3
            i + 4 < limit && bytes.get(i) == 0.toByte() && bytes.get(i + 1) == 0.toByte() &&
                bytes.get(i + 2) == 0.toByte() && bytes.get(i + 3) == 1.toByte() -> i + 4
            else -> 0
        }
        if (headerIndex > 0 && headerIndex < limit) {
            sawStartCode = true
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
    // 而参考帧不在解码器里，喂进去就是花屏（r8 的教训）。继续丢，等真正的起点。
    // 例外：一个 start code 都没扫到（fMP4 的 AVCC/HVCC 长度前缀样本）就解析不了
    // NAL，必须回到提取器的关键帧标志，否则 HLS-FMP4 会永远等不到「起点」。
    return if (sawStartCode) false else keyFrameFlag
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
