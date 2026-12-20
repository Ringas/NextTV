package com.nexttv.core.log

/**
 * 全仓日志 tag 的唯一出处。
 *
 * 真机取证靠 `adb logcat | grep Zap`，所以**字符串值一个字都不能改**——这里只是
 * 把原来散在 100 多处调用点的字面量收成常量，logcat 里的输出完全不变。
 *
 * 好处很具体：拼错一个前缀（`ZapHopp`）会让那次抓日志白跑；改 tag 分组时也不用
 * 全仓搜字符串。新增 tag 时先在这里登记，再在调用点引用。
 */
object LogTags {
    // 线路解析与竞速
    const val ROUTE = "ZapRoute"
    const val RESOLVE = "ZapResolve"
    const val RACE = "ZapRace"
    const val TRY = "ZapTry"
    const val FALLBACK = "ZapFallback"
    const val CONN = "ZapConn"
    const val RECONNECT = "ZapReconnect"
    const val RETRY = "ZapRetry"
    const val PROBE = "ZapProbe"

    // 跳台与线族
    const val HOP = "ZapHop"
    const val FAMILY = "ZapFamily"
    const val COOL = "ZapCool"
    const val BUDGET = "ZapBudget"
    const val YIELD = "ZapYield"
    const val SHAPE = "ZapShape"
    const val THROTTLE = "ZapThrottle"

    // 起播与播放
    const val LOADING = "ZapLoading"
    const val PREVIEW = "ZapPreview"
    const val PREHEAT = "ZapPreheat"
    const val STAT = "ZapStat"
    const val STOP = "ZapStop"
    const val FAIL = "ZapFail"
    const val BLANK = "ZapBlank"
    const val NOTICE = "ZapNotice"
    const val DIAG = "ZapDiag"
    const val ROUND = "ZapRound"
    const val KEY = "ZapKey"
    const val FPS = "ZapFps"
    const val DEEP = "ZapDeep"

    // 显示、解码、音频
    const val DISPLAY = "ZapDisplay"
    const val BITRATE = "ZapBitrate"
    const val EIGHT_K = "Zap8K"
    const val UHD = "ZapUhd"
    const val AUDIO = "ZapAudio"
    const val AUDIO_GAP = "ZapAudioGap"

    // 平台侧埋点
    const val PLANE = "NextTvPlane"
    const val GOP = "NextTVGop"
    const val PERF = "PerfTune"
}