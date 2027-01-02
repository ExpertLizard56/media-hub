package app.tv.ui

import androidx.activity.compose.BackHandler
import androidx.compose.runtime.Composable

/**
 * What Back does on a screen, in order: the first step that applies is taken, and with none Back
 * goes on to whatever is under the screen (the screen before, or leaving the app). Apps list them
 * innermost first, the same way everywhere:
 *
 *     BackSteps(
 *         (menu != null) to { menu = null },        // a pop-up
 *         moving to { moving = false },             // move mode
 *         panelOpen to ::closePanel,                // a panel opened over the list
 *         (depth > 0) to ::up,                      // a level down
 *     )
 *
 * One handler for the screen, so the order is what's written here rather than which BackHandler
 * happened to be composed last.
 */
@Composable
fun BackSteps(vararg steps: Pair<Boolean, () -> Unit>) {
    BackHandler(enabled = steps.any { it.first }) {
        steps.firstOrNull { it.first }?.second?.invoke()
    }
}
