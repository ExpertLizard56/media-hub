package app.tv.ui

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.unit.Dp
import java.time.Instant
import kotlin.math.abs

/**
 * Swiping the guide sideways on a touch screen moves it through time, as far as the TV's guide goes
 * with Right (Oct 3): a half hour for each half hour's width dragged. Up and down
 * drags are left to the list. Back at now, a drag to the right isn't taken, so it can go to
 * whatever's beside the guide (upright: the channel list).
 */
fun Modifier.guideSwipe(window: GuideWindow, guideStart: Dp, onShowFrom: (Instant) -> Unit): Modifier = composed {
    val current by rememberUpdatedState(window)
    val show by rememberUpdatedState(onShowFrom)
    pointerInput(guideStart) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false)
            val swipe = GuideDrag(
                slop = viewConfiguration.touchSlop,
                window = { current },
                halfHourWidth = { (size.width - guideStart.toPx()) * 30f / current.minutes },
                show = { start -> show(start) },
            )
            while (true) {
                val event = awaitPointerEvent()
                val change = event.changes.firstOrNull { it.id == down.id } ?: break
                if (!change.pressed) break
                swipe.move(change)
            }
        }
    }
}

/**
 * One finger's swipe, after the first touch: which way it went once it passed the slop (and so
 * whether it is the guide's at all), and how far it has been carried into the guide since.
 */
private class GuideDrag(
    private val slop: Float,
    private val window: () -> GuideWindow,
    private val halfHourWidth: () -> Float,
    private val show: (Instant) -> Unit,
) {
    private var dx = 0f
    private var dy = 0f
    private var sideways: Boolean? = null
    private var carried = 0f

    /** One move of the finger: the guide's once it is clearly a sideways drag, the list's otherwise. */
    fun move(change: PointerInputChange) {
        if (sideways == null) {
            decide(change.positionChange())
            return
        }
        if (sideways == false) return
        change.consume()
        carry(change.positionChange())
    }

    /** Sideways once it passes the slop, unless that is a drag to the right with the guide at now. */
    private fun decide(move: Offset) {
        dx += move.x
        dy += move.y
        if (abs(dx) <= slop && abs(dy) <= slop) return
        val atNow = window().start == GuideWindow.at(Instant.now()).start
        sideways = abs(dx) > abs(dy) && !(dx > 0 && atNow)
        if (sideways == true) carried = dx
    }

    /** Dragged left: later; right: earlier. Counted from the window as last shown. */
    private fun carry(move: Offset) {
        carried += move.x
        val halfHour = halfHourWidth()
        if (halfHour <= 0f) return
        var start = window().start
        while (abs(carried) >= halfHour) {
            val later = carried < 0
            carried += if (later) halfHour else -halfHour
            start = start.plusSeconds(if (later) 1800 else -1800)
            show(start)
        }
    }
}
