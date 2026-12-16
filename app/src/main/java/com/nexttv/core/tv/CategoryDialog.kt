// SPDX-License-Identifier: GPL-3.0-only
// Next TV — the dedicated category sheet from the Nocturne design.
package com.nexttv.core.tv

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp

internal data class CategoryChoice(val id: String, val label: String, val count: Int)

/**
 * One sheet, one purpose: pick a channel group. Counts stay on the right, the
 * selected row gets a 2dp ivory rule and 6% lift instead of a check mark.
 */
@Composable
internal fun CategoryDialog(
    choices: List<CategoryChoice>,
    selectedId: String,
    onDismiss: () -> Unit,
    onChoose: (String) -> Unit,
) {
    val selected = choices.indexOfFirst { it.id == selectedId }.takeIf { it >= 0 } ?: 0
    // The caller rebuilds `choices` on every recomposition, so the list identity can never
    // be a remember key: it would rebuild the requesters and the list state each pass and
    // leave the pending requestFocus() pointing at a node that is not attached yet.
    val shape = remember(choices) { choices.map { it.id to it.count } }
    val requests = remember(shape) { choices.associate { it.id to FocusRequester() } }
    // Start the list already at the remembered group: no first-frame jump from the
    // top of the sheet to a bottom selection when the dialog is reopened.
    val listState: LazyListState = remember(shape, selectedId) {
        LazyListState((selected - 1).coerceAtLeast(0))
    }
    // While the dialog window is picking its initial focus, only the remembered row is
    // focusable. Otherwise Android focuses the first row, the list snaps to the top and
    // the later requestFocus drags it back down — the visible up/down shake.
    var focusReady by remember(shape, selectedId) { mutableStateOf(false) }
    val view = LocalView.current
    val inWindowModal = LocalInWindowModal.current
    LaunchedEffect(shape, selectedId) {
        awaitModalFocusWindow(view, inWindowModal)
        withFrameNanos {}
        val target = choices.getOrNull(selected)?.id
        if (target != null) {
            // The sheet is height-capped, so the remembered row may still be outside the
            // composed window on this frame. requestFocus() on an unattached requester
            // throws IllegalStateException, so retry a few frames instead of crashing.
            runCatching { listState.scrollToItem(selected.coerceIn(0, choices.lastIndex)) }
            var tries = 0
            while (tries < 12 && runCatching { requests.getValue(target).requestFocus() }.isFailure) {
                withFrameNanos {}
                tries++
            }
        }
        focusReady = true
    }
    TvDialog(
        "频道分类", onDismiss, width = 410.dp,
    ) {
        Row(
            Modifier.fillMaxWidth().padding(top = 6.dp, bottom = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            AppText(
                "${choices.size - 1} 个分类 · ${choices.firstOrNull { it.id == "" }?.count ?: choices.sumOf { it.count }} 个频道",
                fontSize = InteractionStyle.captionSmall,
                color = NextTvStyle.Muted,
            )
        }
        LazyColumn(
            Modifier.fillMaxWidth().heightIn(max = 320.dp),
            state = listState,
        ) {
            itemsIndexed(choices, key = { _, choice -> choice.id }) { index, choice ->
                val request = requests[choice.id] ?: remember(choice.id) { FocusRequester() }
                TvSurface(
                    Modifier.fillMaxWidth()
                        .focusRequester(request)
                        .focusEdges(up = index == 0, down = index == choices.lastIndex)
                        .focusProperties {
                            canFocus = focusReady || choice.id == selectedId
                            left = FocusRequester.Cancel
                            right = FocusRequester.Cancel
                            if (index == 0) up = FocusRequester.Cancel
                            if (index == choices.lastIndex) down = FocusRequester.Cancel
                        },
                    kind = "categoryRow",
                    selected = choice.id == selectedId,
                    onClick = { onChoose(choice.id) },
                ) {
                    Row(
                        Modifier.fillMaxWidth().heightIn(min = 36.dp).padding(horizontal = 12.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        AppText(
                            choice.label,
                            Modifier.weight(1f),
                            fontSize = InteractionStyle.body,
                            maxLines = 1,
                        )
                        AppText(
                            choice.count.toString(),
                            fontSize = InteractionStyle.caption,
                            color = NextTvStyle.Muted,
                            maxLines = 1,
                        )
                    }
                }
            }
        }
        Box(Modifier.fillMaxWidth().padding(top = 12.dp).height(.5.dp).background(NextTvStyle.Divider))
        Row(
            Modifier.fillMaxWidth().padding(top = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            AppText("确认进入分类", fontSize = InteractionStyle.captionSmall, color = NextTvStyle.Muted)
            Spacer(Modifier.weight(1f))
            AppText("长按无操作 · 返回关闭", fontSize = InteractionStyle.captionSmall, color = NextTvStyle.Muted)
        }
    }
}
