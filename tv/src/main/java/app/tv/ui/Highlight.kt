package app.tv.ui

import androidx.compose.foundation.focusable
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.ColorProducer
import androidx.compose.ui.unit.Dp
import app.hub.ui.Tokens

/**
 * Whether something has the remote's highlight, for [focusHighlight] and the colours inside it.
 * Read it only at draw time (in a [ColorProducer] or drawBehind), never in composition: then moving
 * the highlight repaints the two things it moves between and recomposes nothing, which is what keeps
 * a long list smooth on the Onn boxes.
 */
@Composable
fun rememberFocused(): MutableState<Boolean> = remember { mutableStateOf(false) }

/**
 * The remote's highlight on anything focusable (a tile, a player button, a setting): the focused
 * colour behind it while [focused]. Put it before the clickable or focusable; [makeFocusable] for
 * something that has neither. Text inside takes its colour from [onFocusedColor].
 */
fun Modifier.focusHighlight(
    focused: MutableState<Boolean>,
    tokens: Tokens,
    corner: Dp = tokens.corner,
    makeFocusable: Boolean = false,
): Modifier = onFocusChanged { focused.value = it.isFocused }
    .drawBehind { if (focused.value) drawRoundRect(tokens.focused, cornerRadius = CornerRadius(corner.toPx())) }
    .then(if (makeFocusable) Modifier.focusable() else Modifier)

/** Text on something with [focusHighlight]: [tokens].onFocused while highlighted, else [rest]. */
fun onFocusedColor(
    focused: MutableState<Boolean>,
    tokens: Tokens,
    rest: androidx.compose.ui.graphics.Color = tokens.text,
) = ColorProducer { if (focused.value) tokens.onFocused else rest }
