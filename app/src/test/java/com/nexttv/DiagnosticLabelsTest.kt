package com.nexttv

import com.nexttv.core.tv.failureSummary
import com.nexttv.core.tv.millisValue
import com.nexttv.core.tv.ratioLabel
import com.nexttv.core.tv.secondsValue
import org.junit.Assert.assertEquals
import org.junit.Test

/** 播放详情设计稿的三段口径：失败原因归类、毫秒/秒写法、画面比例。 */
class DiagnosticLabelsTest {
    @Test
    fun serverErrorBecomesSourceFaultWithStatus() {
        val summary = failureSummary("InvalidResponseCodeException", "源站异常，稍后重试（HTTP 503）")
        assertEquals("源站故障", summary.category)
        assertEquals("503", summary.status)
    }

    @Test
    fun statusIsAlsoReadFromTheCodeWhenTheMessageHasNone() {
        val summary = failureSummary("InvalidResponseCodeException", "播放地址已失效（HTTP 404）")
        assertEquals("地址失效", summary.category)
        assertEquals("404", summary.status)
    }

    @Test
    fun decodeFailureIsDeviceNotSource() {
        val summary = failureSummary("UNSUPPORTED_VIDEO video/hevc", "当前设备暂无可用视频解码器")
        assertEquals("设备不支持", summary.category)
        assertEquals(null, summary.status)
    }

    @Test
    fun timeoutAndRefusalKeepSeparateWording() {
        assertEquals("连接超时", failureSummary("SocketTimeoutException", "连接或读取播放源超时").category)
        assertEquals("线路受限", failureSummary("InvalidResponseCodeException", "这条线路被拒绝访问（HTTP 403）").category)
    }

    @Test
    fun secondsAndMillisFollowTheDesignWording() {
        assertEquals("1.2 秒", secondsValue(1200))
        assertEquals("180 ms", millisValue(180))
        assertEquals("—", secondsValue(0))
        assertEquals("—", millisValue(0))
    }

    @Test
    fun ratioSimplifiesCommonVideoSizes() {
        assertEquals("16:9", ratioLabel(3840, 2160))
        assertEquals("4:3", ratioLabel(1440, 1080))
        assertEquals("—", ratioLabel(0, 0))
        // 不常见的比例退回近似值，不会印出 1366:768 这种读不出来的式子。
        assertEquals("1.78:1", ratioLabel(1366, 768))
    }
}
