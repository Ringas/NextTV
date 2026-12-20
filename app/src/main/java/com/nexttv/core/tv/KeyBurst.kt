package com.nexttv.core.tv

import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/**
 * 按键连发的「静音期」。
 *
 * 这台电视上「小T助手」常驻无障碍服务并订阅 TYPE_VIEW_FOCUSED：每次换焦，
 * Compose 都要重建语义树、做几何排序、发假节点并同步投递事件。实测同一组方向键：
 * 服务在时主线程 36～48ms/键，把服务关掉只要 4ms/键，也就是说九成的换焦开销
 * 不是我们的界面，而是给无障碍客户端准备数据。
 *
 * 按着方向键时没人需要朗读，所以连发期间把列表语义折叠成一个节点（见 HomeScreen），
 * 停手 700ms 后恢复。这样一次连发只产生首尾两次语义变更，而不是每键一次。
 */
object KeyBurst {
    private val handler = Handler(Looper.getMainLooper())
    private val restore = Runnable { quiet = false }

    /** true 表示正在连发；Compose 侧据此折叠列表语义。 */
    var quiet by mutableStateOf(false)
        private set

    fun note() {
        if (!quiet) quiet = true
        handler.removeCallbacks(restore)
        handler.postDelayed(restore, 700)
    }
}
