package app.hub.ui

import androidx.compose.runtime.MutableState
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * The remote's highlight as a ring round the thing (a cover tile, a round player button), for
 * where a filled highlight would hide what's highlighted: white icons, pictures. Drawn over
 * the content, outside it by [gap]; read at draw time only, so moving it
 * recomposes nothing. [circle] for round buttons; otherwise [corner] (the token's by default).
 */
fun Modifier.focusRing(
    focused: MutableState<Boolean>,
    tokens: Tokens,
    circle: Boolean = false,
    corner: Dp = tokens.corner,
    width: Dp = 3.dp,
    gap: Dp = 2.dp,
): Modifier = onFocusChanged { focused.value = it.isFocused }
    .drawFocusRing(focused, tokens, circle, corner, width, gap)

/**
 * Only [focusRing]'s ring, for a part of what takes the focus (a tile's picture, not its name): the
 * whole sets [focused].
 */
fun Modifier.drawFocusRing(
    focused: State<Boolean>,
    tokens: Tokens,
    circle: Boolean = false,
    corner: Dp = tokens.corner,
    width: Dp = 3.dp,
    gap: Dp = 2.dp,
): Modifier =
    drawWithContent {
        drawContent()
        if (!focused.value) return@drawWithContent
        val w = width.toPx()
        val out = gap.toPx() + w / 2
        if (circle) {
            drawCircle(tokens.focused, radius = size.minDimension / 2 + out, style = Stroke(w))
        } else {
            drawRoundRect(
                tokens.focused,
                topLeft = Offset(-out, -out),
                size = Size(size.width + 2 * out, size.height + 2 * out),
                cornerRadius = CornerRadius(corner.toPx() + out),
                style = Stroke(w),
            )
        }
    }

/** [focusRing] with its own focus state and the current tokens: for one-off buttons and tiles. */
fun Modifier.remoteRing(circle: Boolean = false, corner: Dp? = null): Modifier = composed {
    val tokens = LocalTokens.current
    val focused = remember { mutableStateOf(false) }
    focusRing(focused, tokens, circle = circle, corner = corner ?: tokens.corner)
}
