package app.tv.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorProducer
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.Measurable
import androidx.compose.ui.layout.MeasureResult
import androidx.compose.ui.layout.MeasureScope
import androidx.compose.ui.layout.layout
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.hub.ui.requestFocusWhenReady
import java.time.Instant

/**
 * One channel's guide: every box exactly under its programme's times, stretches with no listing as
 * dim "No info" blocks, and the now line over it all. Cable-box rules (Sep 28):
 * - Right: the next programme. The guide scrolls on only when that one isn't well in view, and
 *   then its half hour becomes the guide's left edge.
 * - Left: the programme before. The guide scrolls back if it has to, never earlier than where it
 *   rests (the half hour of now). From the first programme, Left goes to the channel.
 * - Up and Down: whatever is on at the same time in the next row (see [guideCellAt]).
 */
@Composable
internal fun GuideStrip(
    row: ChannelRow,
    window: GuideWindow,
    /** Runs a highlight move that waits on a redraw, dropping any older one still waiting. */
    focusSoon: (suspend () -> Unit) -> Unit,
    /** Up/Down: true if it moved the highlight itself. */
    onVertical: (down: Boolean) -> Boolean,
    /** Hands up how to find this row's box for a time, for Up/Down from the rows beside it. */
    registerBoxAt: ((Long) -> FocusRequester?) -> Unit,
    onShowFrom: (Instant) -> Unit,
    onClick: () -> Unit,
    onFocusCell: (GuideCell) -> Unit,
    /** Left with the guide moved on from now: straight back to the channel. */
    onToChannel: () -> Unit = {},
) {
    val minutes = window.minutes
    // Each box's focus handle, by programme, so Left and Right can land on the one they scrolled to.
    val boxFocus = remember { HashMap<Long, FocusRequester>() }
    // The box with the highlight, kept in the row while the guide scrolls it out of view, until the
    // highlight has moved on. Dropped at once, the highlight had nowhere to be for a frame and
    // Android put it on the first button on screen: Login flashed while Left or Right was held (Sep 30).
    var focusedId by remember { mutableStateOf<Long?>(null) }
    // Where each box sits in the window: worked out here, so scrolling the guide only redoes this row's
    // arithmetic, not every row's boxes.
    val placed = remember(row.guide, window.start, minutes) { placeGuide(row.guide, window) }
    registerBoxAt { second -> guideCellAt(placed, second)?.let { boxFocus.getOrPut(it.id) { FocusRequester() } } }
    // The row's Left and Right, as named steps so the layout below stays layout.
    val keys = GuideRowKeys(
        placed = placed,
        row = row,
        window = window,
        rest = GuideWindow.at(Instant.now()).start,
        boxFocus = boxFocus,
        focusSoon = focusSoon,
        onShowFrom = onShowFrom,
        onToChannel = onToChannel,
    )
    val gaps = remember(placed, minutes) { guideGaps(placed, minutes) }
    val measurer = rememberTextMeasurer(cacheSize = 1)
    val noInfo = remember(measurer) { measurer.measure("No info", GuideTitleStyle) }
    Layout(
        modifier = Modifier
            .fillMaxSize()
            // One accessibility node for the whole row. With accessibility services on (Projectivy and
            // the button remapper use one), every box's own node was recomputed on every scroll step.
            .clearAndSetSemantics { contentDescription = rowDescription(placed) }
            .drawWithContent {
                drawGuideGaps(gaps, minutes, noInfo)
                drawContent()
                // The now line, over the boxes; the rows' gaps are bridged by drawing a little past each edge.
                if (window.showsNow) drawNowLine(window, minutes)
            },
        content = {
            GuideRowBoxes(
                placed,
                focusedId,
                boxFocus,
                onVertical = onVertical,
                onClick = onClick,
                onFocusCell = onFocusCell,
                onLeft = keys::leftFrom,
                onRight = keys::rightFrom,
                onFocused = { id -> focusedId = id },
            )
        },
    ) { measurables, constraints -> measureGuideRow(measurables, constraints, placed, minutes) }
}

/** What the row says to a screen reader: the listings on the guide, in order. */
private fun rowDescription(placed: List<PlacedCell>): String =
    placed.filter { it.visible && it.cell.title.isNotEmpty() }.joinToString(", ") { it.cell.title }

/** Time with no listing: a dim block in its place, so every box still sits under its time. */
private fun DrawScope.drawGuideGaps(gaps: List<Pair<Int, Int>>, minutes: Int, noInfo: TextLayoutResult) {
    for ((from, to) in gaps) {
        val left = size.width * from / minutes
        val right = size.width * to / minutes - 4.dp.toPx()
        if (right - left < 2.dp.toPx()) continue
        drawRoundRect(
            NoInfoBackground,
            Offset(left, 0f),
            Size(right - left, size.height),
            CornerRadius(8.dp.toPx()),
        )
        if (right - left > noInfo.size.width + 20.dp.toPx()) {
            drawText(
                noInfo,
                NoInfoText,
                Offset(left + 10.dp.toPx(), (size.height - noInfo.size.height) / 2f),
            )
        }
    }
}

/** The red line at now, drawn past the row's edges so it bridges the gap to the rows beside it. */
private fun DrawScope.drawNowLine(window: GuideWindow, minutes: Int) {
    val x = size.width * window.nowMinute / minutes
    drawLine(
        LiveRed,
        Offset(x, -2.dp.toPx()),
        Offset(x, size.height + 2.dp.toPx()),
        strokeWidth = 2.dp.toPx(),
    )
}

/**
 * The row's boxes: every listing, keyed by its programme. Boxes outside the window just hold their
 * place (no text, no focus, nothing to draw), so scrolling costs only the boxes actually on screen.
 */
@Composable
private fun GuideRowBoxes(
    placed: List<PlacedCell>,
    focusedId: Long?,
    boxFocus: MutableMap<Long, FocusRequester>,
    onVertical: (down: Boolean) -> Boolean,
    onClick: () -> Unit,
    onFocusCell: (GuideCell) -> Unit,
    /** False to let Left go on (to the channel). */
    onLeft: (GuideCell) -> Boolean,
    onRight: (PlacedCell) -> Unit,
    /** The box with the highlight, or null when it has left the row. */
    onFocused: (Long?) -> Unit,
) {
    placed.forEach { box ->
        val cell = box.cell
        key(cell.id) {
            if (!box.visible && cell.id != focusedId) {
                Spacer(Modifier)
            } else {
                // Kept in boxFocus (remembered for the row), not made afresh each composition: Left,
                // Right and Up/Down look boxes up there, including ones not composed yet.
                @Suppress("RememberInComposition")
                val requester = boxFocus.getOrPut(cell.id) { FocusRequester() }
                GuideBox(
                    box,
                    showTitle = box.to - box.from >= MIN_TITLED_MINUTES,
                    focusRequester = requester,
                    onLeft = { onLeft(cell) },
                    onRight = { onRight(box) },
                    onVertical = onVertical,
                    onClick = onClick,
                    onFocusChange = { has ->
                        if (has) {
                            onFocused(cell.id)
                        } else if (focusedId == cell.id) {
                            onFocused(null)
                        }
                    },
                ) { onFocusCell(cell) }
            }
        }
    }
}

/** Each box's place and width along the row, by its times. */
private fun MeasureScope.measureGuideRow(
    measurables: List<Measurable>,
    constraints: Constraints,
    placed: List<PlacedCell>,
    minutes: Int,
): MeasureResult {
    val width = constraints.maxWidth
    val height = constraints.maxHeight
    fun x(minute: Int) = width * minute / minutes
    val placeables = measurables.mapIndexed { i, m ->
        m.measure(Constraints.fixed((x(placed[i].to) - x(placed[i].from)).coerceAtLeast(0), height))
    }
    return layout(width, height) {
        placeables.forEachIndexed { i, p -> p.place(x(placed[i].from), 0) }
    }
}

/** One programme in the guide, drawn as cheaply as a channel row. Select tunes the channel. */
@Composable
private fun GuideBox(
    box: PlacedCell,
    showTitle: Boolean,
    focusRequester: FocusRequester,
    /** False to let the focus move on (to the channel). */
    onLeft: () -> Boolean,
    onRight: () -> Unit,
    onVertical: (down: Boolean) -> Boolean,
    onClick: () -> Unit,
    onFocusChange: (Boolean) -> Unit,
    onFocus: () -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    val fg = ColorProducer { if (focused) FocusedText else Color.White }
    Column(
        Modifier
            .fillMaxHeight()
            .padding(end = 4.dp)
            .focusRequester(focusRequester)
            // Right only ever moves along this row, by the rules in GuideStrip. The focus system's own
            // move is shut off: it looked for the nearest box to the right, and past the end of a row
            // that was one in the row above (Sep 28: holding Right climbed the guide row by row, with
            // Button Mapper, which filters the remote's keys, on the box).
            .focusProperties { right = FocusRequester.Cancel }
            .onPreviewKeyEvent { event ->
                // Right in any form (a held key can arrive as a repeat, or as KeyEventType.Unknown when
                // re-sent as ACTION_MULTIPLE) is this row's; only presses move, releases just end here.
                if (event.key == Key.DirectionRight) {
                    if (event.type != KeyEventType.KeyUp) onRight()
                    return@onPreviewKeyEvent true
                }
                if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                when (event.key) {
                    Key.DirectionUp, Key.DirectionDown -> onVertical(event.key == Key.DirectionDown)
                    Key.DirectionLeft -> onLeft()
                    else -> false
                }
            }
            // No semantics of its own: the row carries one node for all its boxes.
            .onFocusChanged {
                if (focused != it.isFocused) onFocusChange(it.isFocused)
                focused = it.isFocused
                if (it.isFocused) onFocus()
            }
            // Rounded where the programme starts or ends inside the guide; square where it's cut off
            // by the guide's edge, so one that began earlier doesn't look as if it starts there.
            .background(if (focused) FocusedBackground else CardBackground, guideBoxShape(box))
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.Center,
    ) {
        // The whole title, wrapping word by word; its time shows above the guide when the box is focused.
        // A programme already on when the guide begins is marked as carrying on from earlier.
        if (showTitle) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (box.startedEarlier) {
                    BasicText(
                        "‹ ",
                        style = GuideTitleStyle,
                        color = if (focused) ({ FocusedDim }) else ({ Dim }),
                    )
                }
                BasicText(
                    box.cell.title,
                    style = GuideTitleStyle,
                    color = fg,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

/** Right scrolls the guide on when less than this much of the next programme would show. */
private const val RIGHT_ROOM_MINUTES = 30

/** Where the guide has no listing. */
private val NoInfoBackground = Color(0xFF111418)
private val NoInfoText = Color(0xFF5F6B76)

private fun guideBoxShape(box: PlacedCell): RoundedCornerShape {
    val start = if (box.startedEarlier) 0.dp else 8.dp
    val end = if (box.endsLater) 0.dp else 8.dp
    return RoundedCornerShape(topStart = start, bottomStart = start, topEnd = end, bottomEnd = end)
}

/** A box showing less of its programme than this is too narrow for a word; it stays blank (the title shows above when focused). */
private const val MIN_TITLED_MINUTES = 15
private val GuideTitleStyle = TextStyle(fontSize = 15.sp, lineHeight = 17.sp, fontWeight = FontWeight.Medium)

/**
 * One row's Left and Right: which box to move to, and whether the guide has to scroll there first
 * (and to when). Kept off the composable so the row's layout stays layout.
 */
private class GuideRowKeys(
    private val placed: List<PlacedCell>,
    private val row: ChannelRow,
    private val window: GuideWindow,
    /** The guide's resting start (the half hour of now). */
    private val rest: Instant,
    /** Each box's focus handle, by programme, remembered for the row. */
    private val boxFocus: MutableMap<Long, FocusRequester>,
    /** Runs a highlight move that waits on a redraw, dropping any older one still waiting. */
    private val focusSoon: (suspend () -> Unit) -> Unit,
    private val onShowFrom: (Instant) -> Unit,
    /** Left with the guide moved on from now: straight back to the channel. */
    private val onToChannel: () -> Unit,
) {
    /** Right: the next programme, scrolling the guide on only when it isn't well in view. */
    fun rightFrom(box: PlacedCell) {
        val cell = box.cell
        val next = placed.firstOrNull { it.cell.id > cell.id }
        when {
            next == null -> {
                // The last listing: one press shows the rest of it; after that Right stays put.
                if (box.endsLater) {
                    onShowFrom(
                        GuideWindow.halfHourAtOrBefore(
                            instant(cell.endSecond).minusSeconds(RIGHT_ROOM_MINUTES * 60L),
                        ),
                    )
                }
            }

            // Well in view already: just move to it, this frame.
            next.visible && instant(
                next.cell.id,
            ).isBefore(window.end.minusSeconds(RIGHT_ROOM_MINUTES * 60L)) -> focusNow(next.cell)

            else -> {
                onShowFrom(
                    GuideWindow.halfHourAtOrBefore(instant(next.cell.id)).let { if (it.isAfter(rest)) it else rest },
                )
                focusAfterRedraw(next.cell)
            }
        }
    }

    /** Left: the programme before; false to let Left go on to the channel. */
    fun leftFrom(cell: GuideCell): Boolean {
        // Moved on from now: Left goes straight back to the channel (and the guide back to now)
        // rather than back through every programme on the way (Oct 3).
        if (window.start.isAfter(rest)) {
            onToChannel()
            return true
        }
        val previous = row.guide.lastOrNull { it.id < cell.id && it.endSecond > rest.epochSecond } ?: return false
        if (instant(previous.id).isBefore(window.start) && window.start.isAfter(rest)) {
            onShowFrom(GuideWindow.halfHourAtOrBefore(instant(previous.id)).let { if (it.isAfter(rest)) it else rest })
            focusAfterRedraw(previous)
        } else {
            focusNow(previous)
        }
        return true
    }

    /** On screen already: no need to wait for a redraw (that cost a frame per press). */
    private fun focusNow(cell: GuideCell) {
        if (boxFocus[cell.id]?.requestFocus() == true) focusSoon { } else focusAfterRedraw(cell)
    }

    /** Moves the highlight once the guide has redrawn at its new place. */
    private fun focusAfterRedraw(cell: GuideCell) {
        focusSoon {
            withFrameNanos { }
            boxFocus.getOrPut(cell.id) { FocusRequester() }.requestFocusWhenReady()
        }
    }

    private fun instant(second: Long) = Instant.ofEpochSecond(second)
}

/**
 * The now line carries on through the space above and below the rows, from the times down (not
 * beside event cards, which have no times: Oct 3). Each piece only where the row
 * next to it has a guide: under event cards at the bottom of the Networks section it stood
 * alone (Oct 3).
 */
fun DrawScope.drawRowEdges(edge: Float, listState: LazyListState, rows: List<ChannelRow>, window: GuideWindow) {
    val guideStart = (ChannelColumnWidth + GuideGap).toPx()
    val x = guideStart + (size.width - guideStart) * window.nowMinute / window.minutes
    val shown = listState.layoutInfo.visibleItemsInfo
    fun guideRow(index: Int?) = index != null && rows.getOrNull(index)?.event == null
    if (guideRow(shown.firstOrNull()?.index)) {
        drawLine(
            LiveRed,
            Offset(x, 0f),
            Offset(x, edge),
            strokeWidth = 2.dp.toPx(),
        )
    }
    if (guideRow(shown.lastOrNull()?.index)) {
        drawLine(
            LiveRed,
            Offset(x, size.height - edge),
            Offset(x, size.height),
            strokeWidth = 2.dp.toPx(),
        )
    }
}
