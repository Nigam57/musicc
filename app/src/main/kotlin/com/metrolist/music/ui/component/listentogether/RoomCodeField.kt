/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.ui.component.listentogether

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.metrolist.music.R
import com.metrolist.music.listentogether.RoomCodes

/**
 * One text field drawn as a row of character cells. Pasting an invite link keeps only its code.
 * TalkBack reads it as a single field with the code spelled out.
 */
@Composable
fun RoomCodeField(
    value: String,
    onValueChange: (String) -> Unit,
    onSubmit: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    isError: Boolean = false,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val isFocused by interactionSource.collectIsFocusedAsState()
    // Neuma codes are 6 characters; legacy Metrolist codes need 8 cells once typed past 6.
    val cellCount = if (value.length > RoomCodes.LENGTH) RoomCodes.LEGACY_LENGTH else RoomCodes.LENGTH
    val description =
        stringResource(R.string.lt_room_code_field_description, RoomCodeInput.spoken(value), value.length, cellCount)
    val colors = MaterialTheme.colorScheme

    BasicTextField(
        value = value,
        onValueChange = { onValueChange(RoomCodeInput.sanitize(it)) },
        enabled = enabled,
        singleLine = true,
        interactionSource = interactionSource,
        keyboardOptions =
            KeyboardOptions(
                capitalization = KeyboardCapitalization.Characters,
                autoCorrectEnabled = false,
                keyboardType = KeyboardType.Ascii,
                imeAction = ImeAction.Go,
            ),
        keyboardActions = KeyboardActions(onGo = { onSubmit() }),
        modifier =
            modifier
                .fillMaxWidth()
                .semantics { contentDescription = description },
        decorationBox = { innerTextField ->
            Box {
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.fillMaxWidth()) {
                    repeat(cellCount) { index ->
                        val isCursorCell = isFocused && index == value.length.coerceAtMost(cellCount - 1)
                        val borderColor =
                            when {
                                isError -> colors.error
                                isCursorCell -> colors.primary
                                else -> colors.outline
                            }
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier =
                                Modifier
                                    .weight(1f)
                                    .height(56.dp)
                                    .background(colors.surfaceContainerHighest, MaterialTheme.shapes.small)
                                    .border(if (isCursorCell || isError) 2.dp else 1.dp, borderColor, MaterialTheme.shapes.small)
                                    .alpha(if (enabled) 1f else 0.38f),
                        ) {
                            Text(
                                text = value.getOrNull(index)?.toString().orEmpty(),
                                style = MaterialTheme.typography.titleLarge,
                                color = colors.onSurface,
                            )
                        }
                    }
                }
                // The real field stays laid out for input and the cursor, but is never seen.
                Box(Modifier.alpha(0f)) { innerTextField() }
            }
        },
    )
}
