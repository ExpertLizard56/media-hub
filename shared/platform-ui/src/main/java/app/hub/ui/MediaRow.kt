package app.hub.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.ColorProducer
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** A list row's height: fixed, so a remote's list can scroll by whole rows. */
fun mediaRowHeight(input: Input): Dp = if (input == Input.REMOTE) 68.dp else 64.dp

/**
 * One thing in a list (a song, a channel, a search result, a setting): its picture, title and
 * second line, and what goes at its end (badges, a duration). The same row for a remote and a finger.
 *
 * - Remote: the highlight is the focused colours; Select is [onClick], Select held [onLongClick].
 * - Touch: a tap is [onClick], a long press [onLongClick]; pressed, it takes the highlight colour
 *   (no ripple: it animates). With [onMore] it ends in a ⋮ button, since people don't find a long
 *   press on a phone; with a remote, apps point [onLongClick] at the same menu.
 *
 * Cheap to scroll on the Onn boxes: one accessibility node (an accessibility service such as
 * Projectivy rebuilds semantics as lists scroll), BasicText only, and focus and pressing change only
 * colours read at draw time, so moving the highlight repaints two rows and recomposes nothing.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun MediaRow(
    title: String,
    subtitle: String?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    leading: (@Composable () -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null,
    /** What's playing, or the current one: the accent colour. */
    marked: Boolean = false,
    /** Being moved (MoveMode): outlined. */
    moving: Boolean = false,
    onLongClick: (() -> Unit)? = null,
    onMore: (() -> Unit)? = null,
    focusRequester: FocusRequester? = null,
    /** More than one: the row grows to fit them. */
    subtitleLines: Int = 1,
) {
    val tokens = LocalTokens.current
    val input = LocalInput.current
    var focused by remember { mutableStateOf(false) }
    val interaction = remember { MutableInteractionSource() }
    val pressed = interaction.collectIsPressedAsState()
    // Colours read these at draw time, never here: moving the highlight repaints and recomposes nothing.
    val highlighted: () -> Boolean = { focused }
    Row(
        modifier
            .clearAndSetSemantics {
                contentDescription = listOfNotNull(title, subtitle).joinToString(", ")
                role = Role.Button
                onClick {
                    onClick()
                    true
                }
                if (onLongClick != null) {
                    onLongClick {
                        onLongClick()
                        true
                    }
                }
            }
            .fillMaxWidth()
            .then(if (subtitleLines == 1) Modifier.height(mediaRowHeight(input)) else Modifier.heightIn(min = mediaRowHeight(input)))
            .then(focusRequester?.let { Modifier.focusRequester(it) } ?: Modifier)
            .onFocusChanged { focused = it.isFocused }
            .rowLook(tokens, input, pressed, highlighted, moving, onClick, onLongClick)
            .combinedClickable(
                interactionSource = interaction,
                indication = null,
                onLongClick = onLongClick,
                onClick = onClick,
            )
            .padding(horizontal = 12.dp, vertical = if (subtitleLines == 1) 0.dp else 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (leading != null) {
            leading()
            Spacer(Modifier.width(12.dp))
        }
        MediaRowTitle(title, subtitle, subtitleLines, marked, highlighted, Modifier.weight(1f))
        if (trailing != null) {
            Spacer(Modifier.width(12.dp))
            trailing()
        }
        if (onMore != null && input == Input.TOUCH) MediaRowMore(onMore, highlighted)
    }
}

/**
 * The row's look and its remote's Select: the highlight behind it, the warning outline while it's
 * being moved, and Select as a press and a hold. Colours are read at draw time ([highlighted]).
 */
private fun Modifier.rowLook(
    tokens: Tokens,
    input: Input,
    pressed: State<Boolean>,
    highlighted: () -> Boolean,
    moving: Boolean,
    onClick: () -> Unit,
    onLongClick: (() -> Unit)?,
): Modifier = this
    .drawBehind {
        val corner = CornerRadius(tokens.corner.toPx())
        when {
            highlighted() -> drawRoundRect(tokens.focused, cornerRadius = corner)
            pressed.value -> drawRoundRect(tokens.highlight, cornerRadius = corner)
        }
    }
    .drawWithContent {
        drawContent()
        if (moving) {
            drawRoundRect(
                tokens.warning,
                cornerRadius = CornerRadius(tokens.corner.toPx()),
                style = Stroke(3.dp.toPx()),
            )
        }
    }
    .then(if (input == Input.REMOTE) Modifier.selectKeys(onClick, onLongClick ?: onClick) else Modifier)

/** The row's name and second line: the highlight's colours while it's focused, the accent's while it's what's playing. */
@Composable
private fun MediaRowTitle(
    title: String,
    subtitle: String?,
    subtitleLines: Int,
    marked: Boolean,
    highlighted: () -> Boolean,
    modifier: Modifier,
) {
    val tokens = LocalTokens.current
    val fg = ColorProducer {
        when {
            highlighted() -> tokens.onFocused
            marked -> tokens.accent
            else -> tokens.text
        }
    }
    val dim = ColorProducer { if (highlighted()) tokens.onFocusedSubtext else tokens.subtext }
    Column(modifier) {
        BasicText(
            title,
            style = tokens.title.copy(fontSize = 16.sp),
            color = fg,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (subtitle != null) {
            BasicText(
                subtitle,
                style = tokens.small,
                color = dim,
                maxLines = subtitleLines,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/** The ⋮ that opens a row's menu on a touch screen: people don't find a long press. */
@Composable
private fun MediaRowMore(onMore: () -> Unit, highlighted: () -> Boolean) {
    val tokens = LocalTokens.current
    BasicText(
        "⋮",
        Modifier.clickable(onClick = onMore).padding(horizontal = 12.dp, vertical = 8.dp),
        style = tokens.title,
        color = { if (highlighted()) tokens.onFocusedSubtext else tokens.subtext },
    )
}
