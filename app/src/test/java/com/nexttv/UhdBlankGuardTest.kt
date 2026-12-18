package com.nexttv

import com.nexttv.core.tv.UhdBlankGuard
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 「有声无画」哨兵的护栏。
 *
 * 这段逻辑最怕两件事：把正常的 4K 判成黑屏（误杀观众正在看的画面），
 * 或者对着软解/低分辨率也去回读（白付 PixelCopy 的代价）。下面逐条钉住。
 */
class UhdBlankGuardTest {

    @Test
    fun uhdStartsAtFourK() {
        assertTrue(UhdBlankGuard.isUhd(2160, 3840))
        assertTrue(UhdBlankGuard.isUhd(2160, 4096))
        assertTrue(UhdBlankGuard.isUhd(4320, 7680))
        // 1440p 和 1080p 都属于「低于 4K」，不在哨兵范围内。
        assertFalse(UhdBlankGuard.isUhd(1440, 2560))
        assertFalse(UhdBlankGuard.isUhd(1080, 1920))
        assertFalse(UhdBlankGuard.isUhd(0, 0))
    }

    @Test
    fun onlyHardwareUhdIsProbed() {
        assertTrue(UhdBlankGuard.eligible(2160, 3840, softwareDecoder = false))
        // 软解慢，但确定会出画，不该被回读误杀。
        assertFalse(UhdBlankGuard.eligible(2160, 3840, softwareDecoder = true))
        assertFalse(UhdBlankGuard.eligible(1080, 1920, softwareDecoder = false))
    }

    @Test
    fun onlyProbeWhileActuallyPlaying() {
        assertTrue(UhdBlankGuard.playing(playWhenReady = true, ready = true, buffering = false))
        // 暂停、还没就绪、或在缓冲，都不该读像素（那是卡流，不是黑屏）。
        assertFalse(UhdBlankGuard.playing(playWhenReady = false, ready = true, buffering = false))
        assertFalse(UhdBlankGuard.playing(playWhenReady = true, ready = false, buffering = false))
        assertFalse(UhdBlankGuard.playing(playWhenReady = true, ready = true, buffering = true))
    }

    @Test
    fun oneBlankSampleIsNotEnough() {
        assertFalse(UhdBlankGuard.confirmed(0))
        assertFalse(UhdBlankGuard.confirmed(1))
        assertTrue(UhdBlankGuard.confirmed(2))
        assertTrue(UhdBlankGuard.confirmed(UhdBlankGuard.MAX_PROBES))
    }

    @Test
    fun probeBudgetStaysCheap() {
        // 回读会打断厂商 overlay，预算必须保持「少次、迟缓、有超时」。
        assertTrue(UhdBlankGuard.MAX_PROBES <= 2)
        assertTrue(UhdBlankGuard.FIRST_DELAY_MS >= 3_000L)
        assertTrue(UhdBlankGuard.INTERVAL_MS >= 2_000L)
        assertTrue(UhdBlankGuard.PROBE_TIMEOUT_MS <= UhdBlankGuard.INTERVAL_MS)
    }
}