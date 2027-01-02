package app.music.ui

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/**
 * Move mode on a touch screen: drag a row by its handle ([moveDrag] on the handle) and it moves
 * a place each time the finger passes a row's height, through the same onMove(down) as the remote's
 * Up/Down ([app.hub.ui.moveKeys]); letting go is onDone. So a list supports both with one pair of callbacks.
 *
 * The row being dragged follows the finger between steps: draw it with
 * `Modifier.graphicsLayer { translationY = state.offsetFor(key) }`.
 */
@Stable
class MoveDragState {
    /** Which row is being dragged (the list's own key for it), or null. */
    var dragging by mutableStateOf<Any?>(null)
        internal set

    /** How far the dragged row is from its place, in pixels, between steps. */
    var offset by mutableFloatStateOf(0f)
        internal set

    fun offsetFor(key: Any): Float = if (key == dragging) offset else 0f
}
