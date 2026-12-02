// SPDX-License-Identifier: GPL-3.0-only
package com.nexttv.core.tv

/**
 * Which of the two video layers serves the incoming player, and what happens to
 * the other one.
 *
 * Two rules matter here, both learned from sustained black screens:
 *
 * 1. The single-layer path always returns to layer 0 and detaches **both**
 *    layers. Reusing whatever index the last retain session happened to leave
 *    means the new player can be attached to a layer that is still GONE while an
 *    empty peer sits on top — the classic "video is playing but the screen is
 *    black" state that only a further zap clears.
 * 2. Only a real retained frame justifies the second layer. Without one, keeping
 *    a peer alive forces the composer to handle two surfaces for nothing, which
 *    on emulators and software-decode stacks is exactly where frames disappear.
 */
internal data class SurfacePlan(
    val activeIndex: Int,
    val previousIndex: Int,
    val hideUntilFrame: Boolean,
    val detachAll: Boolean,
)

internal fun surfacePlan(
    keepFrame: Boolean,
    currentActiveIndex: Int,
    hadFrame: Boolean,
): SurfacePlan {
    val active = if (currentActiveIndex == 1) 1 else 0
    if (keepFrame && hadFrame) {
        return SurfacePlan(
            activeIndex = 1 - active,
            previousIndex = active,
            hideUntilFrame = true,
            detachAll = false,
        )
    }
    return SurfacePlan(
        activeIndex = 0,
        previousIndex = -1,
        hideUntilFrame = false,
        detachAll = true,
    )
}
