package app.tv.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.tv.model.Channel

/**
 * The highlighted programme spelled out — the channel's logo, then title, time and description —
 * in a box of its own so it stands apart from the guide. Fixed height, so the list never jumps.
 */
@Composable
internal fun GuideDetails(cell: GuideCell?, channel: Channel?, height: Dp) {
    // Taller beside the small picture: two more lines of the description.
    val lines = if (height > DetailsHeight) 5 else 3
    Row(
        Modifier
            .fillMaxWidth()
            .height(height)
            .background(DetailsBackground, RoundedCornerShape(12.dp))
            .border(1.dp, DetailsEdge, RoundedCornerShape(12.dp))
            .padding(start = 16.dp, end = 16.dp, top = 10.dp, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (cell == null) return@Row
        channel?.let {
            ChannelIcon(it)
            Spacer(Modifier.width(16.dp))
        }
        Column(Modifier.weight(1f)) {
            BasicText(
                listOfNotNull(cell.title.ifEmpty { null }, cell.time).joinToString("  ·  "),
                style = TitleStyle,
                color = { Color.White },
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            // The episode on a line of its own, above the plot, which then has a line less.
            cell.episode?.let {
                BasicText(
                    it,
                    style = EpisodeStyle,
                    color = { Color.White },
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            cell.description?.let {
                BasicText(
                    it,
                    style = SubtitleStyle,
                    color = { Dim },
                    maxLines = if (cell.episode != null) lines - 1 else lines,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}
