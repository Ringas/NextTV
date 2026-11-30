// SPDX-License-Identifier: GPL-3.0-only
package com.nexttv.core.tv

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
import androidx.compose.ui.unit.dp

/**
 * A labelled, bordered single-line field on top of BasicTextField.
 *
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
    val shape = RoundedCornerShape(InteractionStyle.radius)
    BasicTextField(
        value = value,
        onValueChange = onValueChange,
        modifier = modifier.heightIn(min = 78.dp),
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
            Box(Modifier.fillMaxWidth().heightIn(min = 78.dp)) {
                Box(
                    Modifier
                        .matchParentSize()
                        .padding(top = 8.dp)
                        .border(1.dp, if (focused) NextTvStyle.Muted else NextTvStyle.Stroke, shape)
                        .background(NextTvStyle.Surface.copy(alpha = if (focused) .16f else .08f), shape),
                )
                AppText(
                    label,
                    Modifier
                        .padding(start = 18.dp, top = 10.dp)
                        .background(NextTvStyle.Surface)
                        .padding(horizontal = 4.dp),
                    fontSize = InteractionStyle.caption,
                    color = if (focused) NextTvStyle.Text else NextTvStyle.Muted,
                    maxLines = 1,
                )
                Box(
                    Modifier
                        .fillMaxWidth()
                        .padding(start = 16.dp, end = 16.dp, top = 34.dp, bottom = 10.dp),
                    contentAlignment = Alignment.CenterStart,
                ) {
                    innerTextField()
                }
            }
        },
    )
}
