package app.tv.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import java.time.Duration
import java.time.Instant

/**
 * The banner along the bottom while watching: the channel's logo, number and name, and (while
 * [showDetails]) what's on now with how far through it is, and what's next; for an event, when it
 * is and where it's from. [waitingForStart] and [status] show whether or not the details do.
 */
@Composable
internal fun ChannelBanner(
    row: ChannelRow,
    showDetails: Boolean,
    waitingForStart: Boolean,
    status: String?,
    modifier: Modifier,
) {
    val channel = row.channel
    val details = row.details
    Row(
        modifier
            .fillMaxWidth()
            .padding(horizontal = 48.dp, vertical = 40.dp)
            .background(BannerBackground, RoundedCornerShape(12.dp))
            .border(1.dp, DetailsEdge, RoundedCornerShape(12.dp))
            .padding(horizontal = 24.dp, vertical = 18.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ChannelIcon(channel)
        Spacer(Modifier.width(20.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            // Tuning, buffering or trouble goes at the end of the name's line, not on a line of its own:
            // the card kept changing size as tuning finished (Sep 29).
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    listOfNotNull(displayNumber(channel), row.title).joinToString("  "),
                    color = Color.White,
                    style = MaterialTheme.typography.headlineSmall,
                    modifier = Modifier.weight(1f),
                )
                if (status != null) {
                    Spacer(Modifier.width(24.dp))
                    Text(status, color = Dim, style = BannerLineStyle, maxLines = 1)
                }
            }
            if (showDetails && details != null) BannerDetails(row, details, waitingForStart)
            if (waitingForStart) {
                Text(
                    "${eventLabel(channel)} — until then this channel may show other programming, or nothing",
                    color = EventWaitColor,
                )
            }
        }
        // The episode and the plot, in the right half (Sep 29). Everything on the
        // banner is shown whole, wrapping as it needs, never cut off with "…" (Sep 30).
        val programme = details?.takeIf { showDetails && isProgramme(row, it) }
        if (programme != null && (programme.episode != null || programme.description != null)) {
            Spacer(Modifier.width(32.dp))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                programme.episode?.let { Text(it, color = Color.White, style = BannerEpisodeStyle) }
                programme.description?.let { Text(it, color = Dim, style = BannerLineStyle) }
            }
        }
    }
}

/** A network's programme on now, with its times (not an event, nor "Next: …" or "No guide info"). */
private fun isProgramme(row: ChannelRow, details: GuideCell) =
    row.event == null && details.endSecond > details.id && details.id > 0

/** What's on: a programme with its runtime, progress and what's next; or an event's lines; or "No guide info". */
@Composable
private fun BannerDetails(row: ChannelRow, details: GuideCell, waitingForStart: Boolean) {
    if (!isProgramme(row, details)) {
        // An event (when, where from), or a network with nothing on now ("Next: …", "No guide info").
        // An event not started yet says when below ("Starts … — until then …"), so not twice.
        if (!waitingForStart) details.time?.let { Text(it, color = Dim, style = BannerLineStyle) }
        if (row.event != null) details.description?.let { Text(it, color = Dim, style = BannerLineStyle) }
        return
    }
    Row {
        // A title on two lines keeps the runtime level with its first line.
        Text(
            details.title,
            color = Color.White,
            style = BannerTitleStyle,
            modifier = Modifier.weight(1f, fill = false).alignByBaseline(),
        )
        // How long it runs ("1 h 34 min"), not its time slot (Sep 29).
        Spacer(Modifier.width(16.dp))
        Text(
            duration(Duration.ofSeconds(details.endSecond - details.id)),
            color = Dim,
            style = BannerLineStyle,
            maxLines = 1,
            modifier = Modifier.alignByBaseline(),
        )
    }
    // How far through it is: worked out as the banner comes up, which is all it's shown for.
    val now = Instant.now().epochSecond
    val fraction = ((now - details.id).toFloat() / (details.endSecond - details.id)).coerceIn(0f, 1f)
    Box(
        Modifier.padding(
            vertical = 6.dp,
        ).width(360.dp).height(4.dp).background(ProgressTrack, RoundedCornerShape(2.dp)),
    ) {
        Box(Modifier.fillMaxWidth(fraction).fillMaxHeight().background(Color.White, RoundedCornerShape(2.dp)))
    }
    row.upNext?.let { Text(it, color = Dim, style = BannerLineStyle) }
}

internal val BannerBackground = Color(0xE6101418)
private val ProgressTrack = Color(0x55FFFFFF)

/** "Starts 1:00 PM — until then…": warm, so it reads as a caution. */
private val EventWaitColor = Color(0xFFFFD180)
private val BannerTitleStyle = TextStyle(fontSize = 20.sp, fontWeight = FontWeight.Medium)
internal val BannerLineStyle = TextStyle(fontSize = 15.sp)
private val BannerEpisodeStyle = TextStyle(fontSize = 15.sp, fontWeight = FontWeight.Medium)
