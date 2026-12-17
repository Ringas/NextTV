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
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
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
    isError: Boolean = false,
) {
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val floated = value.isNotEmpty() || (focused && !readOnly)
    val labelProgress by animateFloatAsState(if (floated) 1f else 0f, tween(140), label = "labelFloat")
    val fontScale = LocalDensity.current.fontScale.coerceAtLeast(1f)
    val fieldHeight = (56f * fontScale).dp
    val topInset = (8f * fontScale).dp
    val labelSize = InteractionStyle.body.value + (InteractionStyle.caption.value - InteractionStyle.body.value) * labelProgress
    val shape = RoundedCornerShape(InteractionStyle.radius)
    val borderColor = when {
        isError -> NextTvStyle.Error
        focused -> NextTvStyle.Accent
        else -> NextTvStyle.Stroke
    }
    val borderWidth = if (focused || isError) 1.5.dp else 1.dp
    BasicTextField(
        value = value,
        onValueChange = onValueChange,
        modifier = modifier.heightIn(min = fieldHeight),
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
            Box(Modifier.fillMaxWidth().height(fieldHeight)) {
                Box(
                    Modifier
                        .matchParentSize()
                        .padding(top = topInset)
                        .border(borderWidth, borderColor, shape),
                )
                Box(Modifier.matchParentSize().padding(start = 12.dp, top = topInset)) {
                    BasicText(
                        text = label,
                        modifier = Modifier
                            .align(Alignment.CenterStart)
                            .offset(y = (-24f * fontScale * labelProgress).dp)
                            .background(NextTvStyle.Surface)
                            .padding(horizontal = 4.dp),
                        style = TextStyle(
                            color = when {
                                isError -> NextTvStyle.Error
                                focused -> NextTvStyle.Text
                                else -> NextTvStyle.Muted
                            },
                            fontSize = labelSize.sp,
                            fontFamily = FontFamily.SansSerif,
                            lineHeight = labelSize.sp,
                        ),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Box(
                    Modifier
                        .fillMaxSize()
                        .padding(start = 16.dp, end = 16.dp, top = topInset),
                    contentAlignment = Alignment.CenterStart,
                ) {
                    innerTextField()
                }
            }
        },
    )
}
