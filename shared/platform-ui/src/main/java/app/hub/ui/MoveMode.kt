package app.hub.ui

import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type

/**
 * Move mode with a remote, on the list (the TV app's Reorder, Music's queue on the Onn boxes): while
 * [moving], Up and Down move the item ([onMove], down or not; the app keeps it in view), and Select,
 * Left or Right put it down ([onDone]). Nothing else in the list reacts meanwhile. Back is the app's
 * own BackHandler, also calling [onDone]. The row shows it with MediaRow's moving outline.
 */
fun Modifier.moveKeys(moving: Boolean, onMove: (down: Boolean) -> Unit, onDone: () -> Unit): Modifier =
    onPreviewKeyEvent { event ->
        if (!moving) return@onPreviewKeyEvent false
        when (event.key) {
            Key.DirectionUp, Key.DirectionDown -> {
                if (event.type == KeyEventType.KeyDown) onMove(event.key == Key.DirectionDown)
                true
            }

            // On release, so the press that ends it doesn't also reach the row under it.
            Key.DirectionCenter, Key.Enter, Key.NumPadEnter, Key.DirectionLeft, Key.DirectionRight -> {
                if (event.type == KeyEventType.KeyUp) onDone()
                true
            }

            else -> false
        }
    }
