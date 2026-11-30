// SPDX-License-Identifier: GPL-3.0-only
package com.nexttv

import com.nexttv.core.tv.playbackErrorTitle
import org.junit.Assert.assertEquals
import org.junit.Test

class PlaybackErrorTitleTest {
    @Test fun noChannelKeepsOnlyTitle() {
        assertEquals("暂无可用频道", playbackErrorTitle("暂无可用频道\n等待首帧或缓冲超时（上游 4 秒无数据）"))
    }

    @Test fun pausedRecoveryKeepsItsTitle() {
        assertEquals("自动切换已暂停，可稍后重试",
            playbackErrorTitle("自动切换已暂停，可稍后重试\n等待首帧或缓冲超时（已等待 10 秒）"))
    }

    @Test fun singleLineNetworkErrorIsUnchanged() {
        assertEquals("网络已断开，正在等待网络恢复…", playbackErrorTitle("网络已断开，正在等待网络恢复…"))
    }

    @Test fun blankLinesAreSkipped() {
        assertEquals("暂无可用频道", playbackErrorTitle("\n  暂无可用频道  \n详情"))
    }
}
