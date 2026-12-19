package com.nexttv.core.tv

/**
 * 基线回滚开关（rollback/baseline-1.4.12）。
 *
 * 只做行为回滚，不删文件，方便后续按需恢复单项能力：
 *  - PRELOAD        相邻频道预加载 / 预热（v1 预热链路已单槽化并加配额上限，
 *                   在 1.4.12 基线上重新开启，见 PreloadPolicy / DataPreloadPool）
 *  - AUTO_RECOVERY  播放失败后自动换线路 / 自动跳台
 */
internal object RollbackFlags {
 const val PRELOAD = true
 // 1.4.12 基线把它关掉之后，「这个台所有线路都播放失败」就再也不会跳到下一个
 // 能播的台，只能停在黑屏上讲道理。选路/换线/跳台现在都有预算和连按保护
 // （AutoRecoveryPolicy：硬失败最多 8 跳、软失败 1 跳、手动换台 2 秒内不跳、
 // 明确点台才跳），回滚开关没必要继续压着它。
 const val AUTO_RECOVERY = true
}