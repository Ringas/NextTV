package com.nexttv

import com.nexttv.core.tv.UhdPinHint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * A227：超高清的 Surface 必须在 attach 之前钉住，靠的是"首帧之前就能知道它是 4K"
 * 这几个确定性信号。这里把判定钉死，避免以后又退回"等解码器报尺寸"。
 */
class UhdPinHintTest {
    @Test
    fun channelNameAloneIsEnough() {
        assertEquals(UhdPinHint.UHD_4K, UhdPinHint.resolve("CCTV4K超高清", "CCTV4K超高清"))
        assertEquals(UhdPinHint.UHD_4K, UhdPinHint.resolve("江苏卫视4K", null))
        assertEquals(UhdPinHint.UHD_4K, UhdPinHint.resolve("CCTV16奥林匹克4K", null))
        assertEquals(UhdPinHint.UHD_8K, UhdPinHint.resolve("CCTV8K超高清", null))
    }

    @Test
    fun declaredResolutionWins() {
        // 台名里没有 4K，但清单声明了分辨率——照钉。
        assertEquals(UhdPinHint.UHD_4K, UhdPinHint.resolve("广东卫视", "广东卫视", "3840x2160"))
        assertEquals(UhdPinHint.UHD_8K, UhdPinHint.resolve("某台", null, "7680×4320"))
        assertNull(UhdPinHint.resolve("广东卫视", "广东卫视", "1920x1080"))
    }

    @Test
    fun ordinaryChannelsStayUnpinned() {
        assertNull(UhdPinHint.resolve("CCTV1综合", "CCTV1"))
        assertNull(UhdPinHint.resolve("湖南卫视", "湖南卫视 高清"))
        assertNull(UhdPinHint.resolve(null, null))
        // 只有"4K"出现在别的词里也不行：必须整体命中 UHD，不能把 1080p 台钉成 4K。
        assertNull(UhdPinHint.resolve("CCTV17农业农村", "CCTV17", "1080p"))
    }
}