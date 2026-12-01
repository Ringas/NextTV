// SPDX-License-Identifier: GPL-3.0-only
package com.nexttv.core.tv

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * A single-line outlined field with a floating label.
 *
 * The label rests inside the box while idle and rises onto the outline once the
 * field enters editing, matching the pre-Alpha.88 OutlinedTextField behaviour.
 * The modifier chain belongs to the text field itself, so existing focus
 * requesters, key routing and pointer handlers keep working unchanged.
 */
@Composable
internal fun TvInputField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    modifier: Modifier = Modifier,
    readOnly: Boolean = false,
    singleLine: Boolean = true,
    keyboardOptions: KeyboardOptions = KeyboardOptions(showKeyboardOnFocus = false),
) {
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val floated = value.isNotEmpty() || (focused && !readOnly)
    val labelProgress by animateFloatAsState(if (floated) 1f else 0f, tween(140), label = "labelFloat")
    val density = LocalDensity.current
    // AppText uses a 1.3x line box. Centre that box in the 48dp bordered area,
    // and centre it on the 8dp outline once it floats, so both states stay
    // optically centred at every system font scale. Size and position share one
    // progress value so the floating motion never lags behind the type shrink.
    val labelSize = InteractionStyle.body.value + (InteractionStyle.caption.value - InteractionStyle.body.value) * labelProgress
    val labelHeight = with(density) { (labelSize * 1.3f).sp.toDp() }
    val idleTop = 8.dp + (48.dp - labelHeight) / 2
    val floatTop = 8.dp - labelHeight / 2
    val labelTop = idleTop + (floatTop - idleTop) * labelProgress
    val shape = RoundedCornerShape(InteractionStyle.radius)
    BasicTextField(
        value = value,
        onValueChange = onValueChange,
        modifier = modifier.heightIn(min = 56.dp),
        textStyle = TextStyle(
            color = NextTvStyle.Text,
            fontSize = InteractionStyle.body,
            fontFamily = FontFamily.SansSerif,
        ),
        cursorBrush = SolidColor(NextTvStyle.Text),
        singleLine = singleLine,
        readOnly = readOnly,
        keyboardOptions = keyboardOptions,
        interactionSource = interaction,
        decorationBox = { innerTextField ->
            Box(Modifier.fillMaxWidth().height(56.dp)) {
                Box(
                    Modifier
                        .matchParentSize()
                        .padding(top = 8.dp)
                        .border(1.dp, if (focused) NextTvStyle.Muted else NextTvStyle.Stroke, shape),
                )
                AppText(
                    label,
                    Modifier
                        .padding(start = 12.dp)
                        .offset(y = labelTop)
                        .background(NextTvStyle.Surface)
                        .padding(horizontal = 4.dp),
                    fontSize = labelSize.sp,
                    color = if (focused) NextTvStyle.Text else NextTvStyle.Muted,
                    maxLines = 1,
                )
                Box(
                    Modifier
                        .fillMaxSize()
                        .padding(start = 16.dp, end = 16.dp, top = 8.dp),
                    contentAlignment = Alignment.CenterStart,
                ) {
                    innerTextField()
                }
            }
        },
    )
}
