// SPDX-License-Identifier: GPL-3.0-only
package com.nexttv.core.tv

import com.nexttv.core.log.LogTags

import android.util.Log

/**
 * 方向键链路的临时诊断日志：只在 Debug 包打印，正式包是空实现。
 * 用来回答"按下方向键之后，到底走到哪个分支、焦点为什么没动"。
 */
internal object InputTrace {
    private val on = com.nexttv.BuildConfig.DEBUG
    fun log(message: String) { if (on) Log.d(LogTags.KEY, message) }
}
