// SPDX-License-Identifier: GPL-3.0-only
// Next TV — home chrome: header, empty state and their pure message policy.
package com.nexttv.core.tv

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

/** 空列表提示的唯一来源，便于单测覆盖优先级。 */
internal fun homeEmptyMessage(
    tab: Int,
    favoritesEmpty: Boolean,
    noSources: Boolean,
    addingSubscription: Boolean,
    updating: Boolean,
    anyEnabled: Boolean,
    hasLoadedChannels: Boolean,
    networkOffline: Boolean = false,
): String = when {
    tab == 1 && favoritesEmpty -> "暂无收藏频道"
    tab == 1 -> "收藏频道暂不可用，请更新订阅"
    noSources -> "暂无订阅"
    addingSubscription || updating -> "正在更新订阅…"
    !anyEnabled -> "全部订阅已停用"
    hasLoadedChannels -> "此分组暂无频道"
    networkOffline -> "网络已断开，请检查网络后重试"
    else -> "订阅暂无可用频道，请稍后重试"
}

internal fun homeEmptyHint(tab: Int, noSources: Boolean, favoritesEmpty: Boolean): String? = when {
    tab == 1 && favoritesEmpty -> "长按频道可添加收藏"
    else -> null
}

internal fun homeEmptyActionLabel(noSources: Boolean, anyEnabled: Boolean, hasLoadedChannels: Boolean, tab: Int = 0): String? {
    if (tab == 1 && noSources) return null
    val label = if (noSources) "添加订阅" else if (anyEnabled && !hasLoadedChannels) "重试" else "管理订阅"
    return label.takeUnless { tab == 1 && it == "管理订阅" }
}

/** 顶部标题与「分类」入口，和网格焦点顺序解耦。 */
@Composable
internal fun HomeHeader(
    title: String,
    subtitle: String,
    showCategory: Boolean,
    first: FocusRequester,
    navUp: FocusRequester,
    categoryDown: FocusRequester,
    horizontalPadding: Int,
    minHeight: Int,
    onFocus: () -> Unit,
    onCategoryClick: () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth()
            .heightIn(min = minHeight.dp)
            .padding(horizontal = horizontalPadding.dp),
        verticalAlignment = Alignment.Top
    ) {
        Column(Modifier.weight(1f)) {
            AppText(title, fontSize = InteractionStyle.title, fontWeight = FontWeight.Bold, color = NextTvStyle.Text, maxLines = 1, overflow = TextOverflow.Ellipsis, lineHeight = InteractionStyle.title)
            AppText(subtitle, fontSize = InteractionStyle.body, color = NextTvStyle.Muted, modifier = Modifier.padding(top = 4.dp), maxLines = 1)
        }
        if (showCategory) {
            TvSurface(
                Modifier.padding(top = 30.dp)
                    .semantics { contentDescription = "频道分类：$title" }
                    .focusRequester(first)
                    .focusProperties {
                        up = navUp
                        left = FocusRequester.Cancel
                        right = FocusRequester.Cancel
                        down = categoryDown
                    },
                kind = "text",
                onFocus = onFocus,
                focusReturn = first,
                onClick = onCategoryClick
            ) {
                Box(Modifier.heightIn(min = 34.dp).drawBehind{drawLine(NextTvStyle.InteractionInk.copy(alpha=.34f),Offset(0f,size.height-1.dp.toPx()),Offset(size.width,size.height-1.dp.toPx()),1.dp.toPx())}.padding(horizontal = 8.dp), contentAlignment = Alignment.Center) {
                    AppText("分类 ›", color = NextTvStyle.InteractionInk, fontSize = InteractionStyle.body, maxLines = 1)
                }
            }
        }
    }
}

/** 空列表：主提示 + 可选说明 + 一个恢复入口。 */
@Composable
internal fun HomeEmptyState(
    message: String,
    hint: String?,
    actionLabel: String?,
    emptyAction: FocusRequester,
    navUp: FocusRequester,
    horizontalPadding: Int,
    onFocus: () -> Unit,
    onAction: () -> Unit,
) {
    Column(
        Modifier.fillMaxWidth().padding(horizontal = horizontalPadding.dp, vertical = 48.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        AppText(
            message,
            Modifier.fillMaxWidth(),
            textAlign = TextAlign.Center,
            color = NextTvStyle.Text,
            fontSize = InteractionStyle.subheading,
            fontWeight = FontWeight.SemiBold
        )
        if (hint != null) {
            AppText(hint, Modifier.fillMaxWidth(), textAlign = TextAlign.Center, color = NextTvStyle.Muted, fontSize = InteractionStyle.caption)
        }
        if (actionLabel != null) TvButton(
            actionLabel,
            Modifier
                .focusRequester(emptyAction)
                .focusEdges(down = true, left = true, right = true)
                .focusProperties {
                    up = navUp
                    left = FocusRequester.Cancel
                    right = FocusRequester.Cancel
                    down = FocusRequester.Cancel
                },
            onFocus = onFocus,
            onClick = onAction
        )
    }
}
