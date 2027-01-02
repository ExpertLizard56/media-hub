package app.tv.ui

import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** The day the guide has been scrolled on to, beside the times. */
private val DayLabelStyle = SubtitleStyle.copy(fontWeight = FontWeight.Bold)
private val DayLabelGap = 12.dp

/** Half-hour marks above the guide, lined up with its boxes. Keeps its height when hidden, so the list doesn't jump. */
@Composable
internal fun GuideTimes(window: GuideWindow, visible: Boolean, guideStart: Dp = ChannelColumnWidth + GuideGap) {
    Row(Modifier.fillMaxWidth().height(26.dp)) {
        if (!visible) return@Row
        Spacer(Modifier.width(guideStart))
        // The first time sticks out left of the guide's edge by half its width (it's centred on it).
        val measurer = rememberTextMeasurer()
        val firstTime = window.marks.firstOrNull { it.first == 0 }?.second
        val firstTimeHalf = remember(
            firstTime,
        ) { firstTime?.let { measurer.measure(it, SubtitleStyle).size.width / 2 } ?: 0 }
        BoxWithConstraints(
            Modifier
                .weight(1f)
                .fillMaxHeight()
                // The top of the now line, below the times so it never covers one; each row carries
                // it on down through the guide.
                .drawBehind {
                    // A tick under each time, down to just above the guide's first row.
                    for ((minute, _) in window.marks) {
                        val x = size.width * minute / window.minutes
                        drawLine(
                            Dim,
                            Offset(x, 19.dp.toPx()),
                            Offset(x, size.height - 1.dp.toPx()),
                            strokeWidth = 1.dp.toPx(),
                        )
                    }
                    if (!window.showsNow) return@drawBehind
                    val x = size.width * window.nowMinute / window.minutes
                    val dot = size.height - 4.dp.toPx()
                    drawLine(LiveRed, Offset(x, dot), Offset(x, size.height), strokeWidth = 2.dp.toPx())
                    drawCircle(LiveRed, radius = 4.dp.toPx(), center = Offset(x, dot))
                },
        ) {
            // Scrolled on into another day: which one, just left of the first time, the usual gap between
            // (Sep 30: squeezed against it, or at the screen's far left, it looked off).
            // Where the guide starts near the screen's edge (a phone held upright), the whole name
            // didn't fit and was cut off (Oct 3): there, the short one ("Tmrw"), kept on screen.
            window.dayLabel?.let { day ->
                val room = with(
                    LocalDensity.current,
                ) { guideStart.roundToPx() - firstTimeHalf - DayLabelGap.roundToPx() }
                val fits = measurer.measure(day, DayLabelStyle).size.width <= room
                BasicText(
                    if (fits) day else window.dayLabelShort ?: day,
                    Modifier.layout { measurable, constraints ->
                        val text = measurable.measure(constraints.copy(minWidth = 0))
                        val gap = (if (fits) DayLabelGap else 4.dp).roundToPx()
                        val x = maxOf(-firstTimeHalf - gap - text.width, -guideStart.roundToPx())
                        layout(text.width, text.height) { text.place(x, 0) }
                    },
                    style = if (fits) DayLabelStyle else DayLabelStyle.copy(fontSize = 12.sp),
                    color = { Color.White },
                    maxLines = 1,
                )
            }
            // Every half hour, always in the same places: the window starts on a half hour.
            for ((minute, label) in window.marks) {
                // Centred over its mark, with the tick below it.
                val markX = maxWidth * minute / window.minutes
                BasicText(
                    label,
                    Modifier.layout { measurable, constraints ->
                        val text = measurable.measure(constraints.copy(minWidth = 0))
                        layout(text.width, text.height) { text.place(markX.roundToPx() - text.width / 2, 0) }
                    },
                    style = SubtitleStyle,
                    color = { Dim },
                    maxLines = 1,
                )
            }
        }
    }
}
