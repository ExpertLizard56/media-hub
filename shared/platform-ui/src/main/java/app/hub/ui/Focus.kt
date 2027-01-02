package app.hub.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.relocation.BringIntoViewModifierNode
import androidx.compose.ui.relocation.bringIntoView

/**
 * Requests focus, retrying each frame: right after a screen swap the window can refuse focus
 * for a few frames, and a single request then fails silently (seen on the Onn box).
 * Returns how many frames it waited, or -1 if focus never took.
 */
suspend fun FocusRequester.requestFocusWhenReady(maxFrames: Int = 120): Int {
    var frames = 0
    while (!requestFocus()) {
        if (frames >= maxFrames) return -1
        withFrameNanos { }
        frames++
    }
    return frames
}

/**
 * A list row with an optional section heading above it. Scrolling only brings the focused thing
 * into view, which left a heading hidden above its first row when scrolling back up; here, the
 * heading and the whole row come into view with it, in the one movement.
 */
@Composable
fun HeadedRow(heading: String?, headingContent: @Composable (String) -> Unit, row: @Composable () -> Unit) {
    // Same structure with or without a heading, so a heading appearing when the list re-sorts
    // doesn't rebuild the row and lose its highlight.
    Column(Modifier.broughtIntoViewWhole()) {
        if (heading != null) headingContent(heading)
        row()
    }
}

/** When something in here is brought into view, all of this is. */
private fun Modifier.broughtIntoViewWhole(): Modifier = this then WholeElement

private data object WholeElement : ModifierNodeElement<WholeNode>() {
    override fun create() = WholeNode()
    override fun update(node: WholeNode) = Unit
}

private class WholeNode : Modifier.Node(), BringIntoViewModifierNode {
    // No bounds given: this node's own, all of it.
    override suspend fun bringIntoView(childCoordinates: LayoutCoordinates, boundsProvider: () -> Rect?) = bringIntoView()
}

/** Select on a remote, or Enter on a keyboard. */
val KeyEvent.isSelect: Boolean
    get() = key == Key.DirectionCenter || key == Key.Enter || key == Key.NumPadEnter

/** [action] when [key] is pressed (or repeats) in here, before anything in here sees it. */
fun Modifier.onKeyDown(key: Key, action: () -> Unit): Modifier = onPreviewKeyEvent { event ->
    val pressed = event.type == KeyEventType.KeyDown && event.key == key
    if (pressed) action()
    pressed
}

/**
 * Select (the remote's centre button) as a press and a hold: [onClick] on release, [onLongClick]
 * once the button has been held long enough for Android to call it a long press — and then the
 * release does nothing. Handled here rather than by clickable, which has no key long-press.
 */
fun Modifier.selectKeys(onClick: () -> Unit, onLongClick: () -> Unit): Modifier = composed {
    // pressed: the press started here (a release left over from another screen does nothing).
    var pressed by remember { mutableStateOf(false) }
    var held by remember { mutableStateOf(false) }
    onPreviewKeyEvent { event ->
        if (!event.isSelect) return@onPreviewKeyEvent false
        when (event.type) {
            KeyEventType.KeyDown -> {
                val native = event.nativeKeyEvent
                if (native.repeatCount == 0) {
                    pressed = true
                    held = false
                } else if (pressed && !held && native.isLongPress) {
                    held = true
                    onLongClick()
                }
                true
            }

            KeyEventType.KeyUp -> {
                if (pressed && !held) onClick()
                pressed = false
                held = false
                true
            }

            else -> false
        }
    }
}

/**
 * For a screen opened by holding Select: ignores that same press — its repeats and its release —
 * so it can't also press whatever the new screen highlights (Sep 27: the channel settings screen
 * opened and its Close button caught the release and shut it again).
 */
fun Modifier.ignoreHeldSelect(): Modifier = composed {
    var armed by remember { mutableStateOf(false) }
    onPreviewKeyEvent { event ->
        if (armed) return@onPreviewKeyEvent false
        if (!event.isSelect) return@onPreviewKeyEvent false
        when {
            event.type == KeyEventType.KeyUp -> {
                armed = true
                true
            }

            event.nativeKeyEvent.repeatCount == 0 -> {
                armed = true
                false
            }

            else -> true
        }
    }
}
