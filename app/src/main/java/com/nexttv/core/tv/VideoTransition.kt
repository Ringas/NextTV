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

