// SPDX-License-Identifier: GPL-3.0-only
package com.nexttv.core.tv

/**
 * Which of the two video layers serves the incoming player, and what happens to
 * the other one.
 *
 * Three rules matter here, all learned from sustained black screens and from a
 * flash of black on every other zap:
 *
 * 1. The single-layer path always returns to layer 0 and detaches **both**
 *    layers. Reusing whatever index the last retain session happened to leave
 *    means the new player can be attached to a layer that is still GONE while an
 *    empty peer sits on top — the classic "video is playing but the screen is
 *    black" state that only a further zap clears.
 * 2. Only a real retained frame justifies the second layer. Without one, keeping
 *    a peer alive forces the composer to handle two surfaces for nothing, which
 *    on emulators and software-decode stacks is exactly where frames disappear.
 * 3. A layer that is *already* showing the outgoing picture counts as a retained
 *    frame even when the last tune never painted. A tune that fails or times out
 *    resets `activeHasFrame`, and judging only by that flag released the layer
 *    still holding the previous channel — the screen went black on the following
 *    zap until the new channel happened to draw. The picture that is on screen
 *    must win over the bookkeeping flag.
 */
internal data class SurfacePlan(
    val activeIndex: Int,
    val previousIndex: Int,
    val hideUntilFrame: Boolean,
    val detachAll: Boolean,
)

/**
 * @param retainedLayerIndex layer currently holding the last visible picture, or
 *   -1 when nothing is retained. It usually equals `currentActiveIndex`, but
 *   after a failed or still-pending tune the previous layer is the one that is
 *   still on screen, so the incoming player must go to the free layer.
 */
internal fun surfacePlan(
    keepFrame: Boolean,
    currentActiveIndex: Int,
    hadFrame: Boolean,
    retainedLayerIndex: Int = -1,
): SurfacePlan {
    val active = if (currentActiveIndex == 1) 1 else 0
    val onScreen = retainedLayerIndex.takeIf { it == 0 || it == 1 }
        ?: active.takeIf { hadFrame }
    if (keepFrame && onScreen != null) {
        return SurfacePlan(
            activeIndex = 1 - onScreen,
            previousIndex = onScreen,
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
