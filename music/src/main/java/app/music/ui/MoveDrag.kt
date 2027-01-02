package app.music.ui

import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput

/**
 * Put on a row's drag handle. [key] is the row's key in the list (stable across moves, so the
 * drag carries on as the row changes place); [rowHeightPx] the distance that makes one move.
 */
fun Modifier.moveDrag(
    state: MoveDragState,
    key: Any,
    rowHeightPx: Float,
    onMove: (down: Boolean) -> Unit,
    onDone: () -> Unit = {},
): Modifier = pointerInput(key, rowHeightPx) {
    val step = rowHeightPx.coerceAtLeast(1f)
    fun finish() {
        state.dragging = null
        state.offset = 0f
        onDone()
    }
    detectDragGestures(
        onDragStart = {
            state.dragging = key
            state.offset = 0f
        },
        onDragEnd = ::finish,
        onDragCancel = ::finish,
    ) { change, amount ->
        change.consume()
        var offset = state.offset + amount.y
        // A step each time the finger has passed a whole row; the row then sits in its new place,
        // so what's left of the drag is measured from there.
        while (offset >= step) {
            onMove(true)
            offset -= step
        }
        while (offset <= -step) {
            onMove(false)
            offset += step
        }
        state.offset = offset
    }
}
