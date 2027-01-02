package app.tv.ui

import androidx.compose.animation.core.AnimationSpec
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.gestures.BringIntoViewSpec
import androidx.compose.foundation.lazy.LazyListItemInfo
import androidx.compose.foundation.lazy.LazyListLayoutInfo
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type

/**
 * Every scroll's movement. The default is a slow spring, so every press kept the list animating
 * (and re-laying out) for many frames.
 */
private val QuickMove: AnimationSpec<Float> = tween(durationMillis = 120, easing = FastOutSlowInEasing)

/**
 * [QuickMove] for rows of posters, three times as tall as a channel: in its time each frame would jump
 * a third of a poster. It starts at full speed, so holding the button down keeps moving evenly.
 */
private val LongMove: AnimationSpec<Float> = tween(durationMillis = 260, easing = LinearOutSlowInEasing)

/**
 * How anything scrolls when the highlight moves (menus, a row of posters): early enough that one more
 * like it stays in view beyond the highlighted one.
 *
 * Scrolling only once the highlighted row reached the edge meant the next row didn't exist yet when
 * Down was pressed: the list built it on the spot, inside the key press, about 12 ms of every press
 * on the Onn box (Sep 28). With a row kept in view past the highlight, the next row is already built,
 * and the one after is built ahead of time.
 */
@OptIn(ExperimentalFoundationApi::class)
object QuickScroll : BringIntoViewSpec {
    @Deprecated("Required by BringIntoViewSpec")
    override val scrollAnimationSpec = QuickMove

    override fun calculateScrollDistance(offset: Float, size: Float, containerSize: Float): Float {
        // Room for one either side, when the container has it; otherwise just keep it on screen.
        val margin = if (containerSize >= size * 3) size else 0f
        val leading = offset - margin
        val trailing = offset + size + margin - containerSize
        return when {
            // Bigger than the screen.
            size > containerSize -> 0f

            // Too near the top: scroll up (negative).
            leading < 0 && trailing <= 0 -> leading

            // Too near the bottom: scroll down.
            trailing > 0 && leading >= 0 -> trailing

            // In the middle already, or the container can't hold the margins.
            else -> 0f
        }
    }
}

/**
 * How the big lists scroll: the guide's channels, and On Demand's rows of posters. Every scroll lands
 * with a whole row at the top of [list] (Sep 28: rows cut off at the edges of the
 * screen), and with room for three rows one stays in view past the highlighted one, as
 * [QuickScroll] does. Rows needn't be the same height.
 */
@OptIn(ExperimentalFoundationApi::class)
class WholeRowScroll(private val list: LazyListState, tallRows: Boolean = false) : BringIntoViewSpec {
    @Deprecated("Required by BringIntoViewSpec")
    override val scrollAnimationSpec = if (tallRows) LongMove else QuickMove

    override fun calculateScrollDistance(offset: Float, size: Float, containerSize: Float): Float {
        // Not observed: this runs as the list lays itself out, which must not then wait on its own result.
        val layout = Snapshot.withoutReadObservation { list.layoutInfo }
        // Where the highlighted thing is, measured as the list measures its rows.
        val top = offset + layout.viewportStartOffset
        val middle = top + size / 2
        val row = layout.visibleItemsInfo.firstOrNull { middle >= it.offset && middle < it.offset + it.size }
        // Not on screen yet: its own place will do until it is.
        return if (row == null) layout.distanceTo(top, size, 0f, 0f) else distanceTo(layout, row)
    }

    /** Puts row [index] in view at once, before the highlight goes to it. False if it was already. */
    suspend fun jumpTo(index: Int): Boolean {
        val layout = list.layoutInfo
        val visible = layout.visibleItemsInfo
        val row = visible.firstOrNull { it.index == index }
        val first = visible.firstOrNull { it.offset >= 0 } ?: return false
        val rows = layout.wholeRows(first.size)
        val margin = marginFor(rows)
        val newFirst = when {
            row != null -> {
                val distance = distanceTo(layout, row)
                when {
                    distance == 0f -> return false
                    distance < 0f -> index - margin
                    else -> visible.firstOrNull { it.offset >= distance }?.index ?: index
                }
            }

            index < first.index -> index - margin

            else -> index - (rows - 1 - margin)
        }
        list.scrollToItem(newFirst.coerceAtLeast(0))
        return true
    }

    private fun distanceTo(layout: LazyListLayoutInfo, row: LazyListItemInfo): Float {
        val next = (row.size + layout.mainAxisItemSpacing).toFloat()
        val margin = marginFor(layout.wholeRows(row.size)) * next
        return layout.distanceTo(
            row.offset.toFloat(),
            row.size.toFloat(),
            above = if (row.index > 0) margin else 0f,
            below = if (row.index < layout.totalItemsCount - 1) margin else 0f,
        )
    }

    /** How far to scroll for what's at [top] to show whole, with [above] and [below] it, and a whole row at the top. */
    private fun LazyListLayoutInfo.distanceTo(top: Float, size: Float, above: Float, below: Float): Float {
        val highest = top - above
        if (highest < 0) return highest
        val end = viewportEndOffset - afterContentPadding
        val needed = (top + size + below - end - ROUNDING).coerceAtLeast(0f)
        // On to the next row's top: short of it, the row at the top would be cut off.
        val rowTop = visibleItemsInfo.firstOrNull { it.offset >= needed - 1 }?.offset?.toFloat() ?: needed
        return rowTop.coerceAtMost(highest)
    }

    private fun marginFor(rows: Int) = if (rows >= 3) 1 else 0
}

/** How often a held arrow counts: about ten a second. The remote sends one every 50 ms, so this is every other one. */
private const val HELD_STEP_MS = 80L

/**
 * An arrow held in here goes at one steady speed, the same every way: the remote's 20 a second is more
 * than can be seen, or built. Presses of their own always count. Around the whole app (AppFrame), and
 * each pop-up, which is a window of its own. [sideways] off leaves Left and Right alone, where they skip
 * through what's playing.
 */
@Composable
fun Modifier.steadyWhenHeld(sideways: Boolean = true): Modifier {
    val lastStep = remember { longArrayOf(0) }
    return onPreviewKeyEvent { event ->
        val limited = when (event.key) {
            Key.DirectionUp, Key.DirectionDown -> true
            Key.DirectionLeft, Key.DirectionRight -> sideways
            else -> false
        }
        // Not only KeyDown: through Button Mapper a held key can come as KeyEventType.Unknown (Guide.kt).
        if (!limited || event.type == KeyEventType.KeyUp) return@onPreviewKeyEvent false
        val native = event.nativeKeyEvent
        val tooSoon = native.repeatCount > 0 && native.eventTime - lastStep[0] < HELD_STEP_MS
        if (!tooSoon) lastStep[0] = native.eventTime
        tooSoon
    }
}

/** Pixels a list made to fit whole rows can come out short by, its padding and rows each being rounded. */
private const val ROUNDING = 2

/** How many rows of [size] show whole. */
private fun LazyListLayoutInfo.wholeRows(size: Int): Int =
    (viewportEndOffset - afterContentPadding + mainAxisItemSpacing + ROUNDING) / (size + mainAxisItemSpacing).coerceAtLeast(1)
