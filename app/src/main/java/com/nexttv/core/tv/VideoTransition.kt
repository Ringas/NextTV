// SPDX-License-Identifier: GPL-3.0-only
package com.nexttv.core.tv

/** A working old video surface must stay exposed while its snapshot is being captured. */
internal fun videoTransitionNeedsCover(keepFrame:Boolean,hasSnapshot:Boolean,surfaceHasFrame:Boolean,rendered:Boolean):Boolean =
 !keepFrame||(!hasSnapshot&&(!surfaceHasFrame||rendered))

/**
 * 过渡卡只在「这一刻真的一张画面都没有」时出现。
 *
 * 实测（r8，手机，4K #19 切出）：双层交接已经把旧画面留在屏上
 * （previousSurface=true），位图也抓到了可用帧（960×540，variation=184），
 * 但旧实现带着 `engine.previousUhd` 的无条件触发，卡照样盖上去 0.45–0.9 s，
 * 观感就是「4K 切出必现闪黑」。而这张卡自身 YAVG≈36，和黑屏几乎无差别。
 *
 * 判据收紧成两条：位图在，或者换台那一刻旧层确有帧且仍在屏 —— 有任意一条就
 * 不画卡；两条都没有、且新层还没出帧，才用卡兜底。
 */
internal fun videoTransitionNeedsCard(keepFrame:Boolean,hasRetainedPicture:Boolean,surfaceHasFrame:Boolean):Boolean =
 keepFrame&&!hasRetainedPicture&&!surfaceHasFrame

/**
 * 保留层选择：只认「这一层屏上的画面属于观众此刻正在看的那一代」（[trustGen]）。
 *
 * 返回 -1 = 没有可信任的保留层，此时必须让台标卡兜底，**绝不**拿别的频道的
 * 画面顶上去。返回 0/1 = 对应层的 frameGen 与 [trustGen] 相等。
 *
 * 为什么不能再用 `painted`：那只是「这层有没有过一帧」的布尔量。换台慢、落台
 * 失败、或被跳台/重试打断时，旧层会带着**两台之前**那个频道的画面继续挂着
 * painted=true，下一跳按 painted 挑保留层，就会把那个频道的画面当成「上一台」
 * 保下来 —— 用户实测到的「切 4K 时保留的其实是前面那个非 4K 台」。
 */
internal fun retainableSlot(trustGen:Int,gen0:Int,gen1:Int):Int = when{
 trustGen<0->-1
 gen0==trustGen->0
 gen1==trustGen->1
 else->-1
}

/**
 * 双槽交接只在「换台会破坏旧帧 buffer」时启用，其余走单槽 + pause。
 *
 * 单槽 + pause 是 IPTV 播放器的行业惯用法：旧解码器 pause 后最后一帧留在
 * SurfaceView buffer 上，新播放器 attach 到同一层，首帧顶上即完成换台，
 * 只占一个解码器、起播最快。它失效只有两种原因：
 *  1. 跨分辨率类（4K↔1080/720）：holder 尺寸剧变，prepareLayer 里的
 *     resetVideoSize 会丢旧帧 buffer，不 reset 则新码流写进 4K buffer 花屏；
 *  2. 跨 HDR 格式（BT.709↔BT.2020/HLG）：面板切 dataspace 时合成器清层。
 * 这两种情况才需要两块 layer 把「保帧」和「解码」隔开。
 *
 * 同分辨率类的 SDR↔SDR（含 720p↔1080p）没有上面两个问题，走双槽只是白付
 * 一层解码器与一次 Z 序交接的开销，且起播更慢 —— 实测由用户在本机给出。
 */
internal fun needsDualHandoff(
    targetUhd: Boolean,
    outgoingUhd: Boolean,
    previousHdrTransfer: Int,
    targetHdrHint: Int,
): Boolean =
    // 只有「涉及 4K」才拆两块 layer：跨分辨率类 holder 会 resize 清掉旧帧，
    // 4K SDR↔4K SDR 也需要让旧帧留在保留层。4K HDR↔4K HDR 由 needsTuneCard
    // 抢先走过渡卡，不进这条。
    (targetUhd || outgoingUhd)
// 跨 HDR 但**双方都不是 4K** 的换台改走单槽。
//
// 原判据是 `(previousHdrTransfer>0) != (targetHdrHint>0)`，但这两个值一个来自上一台
// 播放器上报的 colorTransfer、一个来自本台（常常还是 0=未上报），实测 CCTV17 这种
// 720p 台也会带 7(ST2084)，于是「已知 HDR ↔ 未知」被当成跨 HDR，720↔720 全被判成
// 双槽。而双槽在 TCL MT5879 上恰恰是不可靠的（见 PlaybackVideoSurface 的 Z 序/常热
// 注释）：一块没出帧的层会把另一块挡住，或反过来把画面锁死在上一台。
// 因此非 4K 一律单槽 —— 同一块 layer、同一个 Surface，旧帧留在 buffer 里等新台首帧，
// 没有层序、没有 Surface 重建，这也是全行业 IPTV 播放器的惯用法。
// 参数保留（签名不变）只为回退与单测可读。

/**
 * 「强制盖卡」的判据已全面停用：包括 4K HLG↔4K HLG 在内的所有组合都先试保帧。
 *
 * 历史：这张卡最初是为「MT5879 只有一个 UHD/HLG 硬解块，新旧两路 4K HDR
 * 不能同时存活」准备的。但电视实测（相邻 CCTV4K ↔ CCTV8K，上下键切换）
 * 12/12 全部保帧成功 —— 关键在 PlaybackSession 里先 pause+release 旧解码器、
 * 让旧层只 showRetained() 冻结最后一帧，再让新解码器绑另一层。单解码器 +
 * 双图层这条路根本不需要强制盖卡，卡反而会盖住已经留在屏上的旧画面。
 *
 * 现在卡改成「兜底」而不是「策略」：见 [tuneCardTrustMs] —— 只在旧画面确实
 * 不在了（本来就没帧，或旧解码器已放、帧 0.3 s 内会被丢弃）时才盖，
 * 对 720/1080/4K 所有档位一视同仁。
 *
 * 保留签名只为回退方便：将来若某机型真的做不到，把这里改回
 * `targetUhd && outgoingUhd && previousHdrTransfer > 0 && targetHdrHint > 0`
 * 即可恢复「强制盖卡」，调用点无需改动。
 */
internal fun needsTuneCard(
    targetUhd: Boolean,
    outgoingUhd: Boolean,
    previousHdrTransfer: Int,
    targetHdrHint: Int,
): Boolean = false

/**
 * 换台时是否**必须**在起播前就把旧解码器放掉。
 *
 * 只有「旧台 4K + 新台 4K」这一种：MT5879 只有一个 UHD/HLG 硬解块，两个 4K
 * 解码器不能同时活着（旧的不放，新的等 GRM 抢占约 5 s，还常把两路一起打死）。
 *
 * 其余组合都不能提前放：
 *  - 1080→4K：旧解码器是 1080，根本不占 UHD 块，放掉纯属自残 —— 旧图层
 *    失去生产者，SurfaceFlinger 0.2–0.3 s 内丢掉最后一帧，而新 4K 首帧要
 *    1–2 s，中间就是「黑 1 秒」。用户实测这一档在所有分辨率上都能看见。
 *  - 4K→1080：旧的必须留着，屏上那帧 4K 就靠它。
 *  - 720↔1080 / 同类：单槽 + pause，旧 player 一直活着。
 *
 * 旧实现的条件是「只看 targetUhd」，把 1080→4K 也一并放了，这是「所有层级
 * 换台都黑 1 秒」的两大来源之一（另一处是 attachPlayer 里的 clearVideoSurfaceView）。
 */
internal fun needsEarlyDecoderRelease(targetUhd: Boolean, outgoingUhd: Boolean): Boolean =
    targetUhd && outgoingUhd

/**
 * 台标卡兜底的可信窗口：换台后旧画面还能撑多久（毫秒）。
 *
 * 开启「换台保留画面」后，所有档位的兜底都是台标卡。但卡不能一换台就盖上去——
 * 旧画面还在屏上时，用户要的就是继续看上一台。所以要按「这一帧还能活多久」等：
 *
 *  - 换台那一刻旧层就没有帧（失败的落台、冷启动）：0，立刻盖卡，下面本来就是黑的；
 *  - 旧解码器被提前放掉（4K↔4K，MT5879 只有一个 UHD 解码块）：**同样 0**。
 *    以前给 320 ms 是「让冻结帧先撑一会儿」，但实测那是错的：`old.release()` 之后
 *    冻结帧在 0.2–0.3 s 消失，而**它下面那一层**（上一跳被 releaseLayer 回收、又在本跳
 *    被 prepareLayer 重新 VISIBLE 的槽）会露出它自己上一次的画面 —— 用户实测
 *    CCTV17 → CCTV4K → CCTV8K，切 8K 时 0.3 s 处闪出的是 CCTV17 的帧。
 *    卡本来就在冻结帧**下面**（保留层是 media-overlay），提前盖上不会遮住还活着的
 *    4K 帧，只会在它消失的同一帧接住屏幕，陈旧层就永远没有露脸的机会。
 *  - 旧播放器只是 pause、仍绑在保留层上：2 s。帧会一直留在合成里，正常情况下
 *    新台 1–2 s 就顶上，这个上限只在极端卡顿时才可能触发，属于最后一道保险。
 */
internal fun tuneCardTrustMs(priorPictureAtTune: Boolean, retainedDecoderReleased: Boolean): Long = when {
    !priorPictureAtTune -> 0L
    retainedDecoderReleased -> 0L
    else -> 2_000L
}

