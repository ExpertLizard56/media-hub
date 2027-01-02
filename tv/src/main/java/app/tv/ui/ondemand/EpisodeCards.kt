package app.tv.ui.ondemand

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.hub.ui.LocalTokens
import app.hub.ui.drawFocusRing
import app.tv.ui.rememberFocused
import app.hub.ui.selectKeys
import app.tv.model.Episode
import app.tv.ui.DetailsBackground
import coil3.compose.AsyncImage
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

// A show's episodes on its page: cards along on a TV, a list on a phone held upright.

private val CardWidth = 216.dp
private val LineStillWidth = 136.dp
private val StillCorner = 8.dp
private val NameStyle = TextStyle(fontSize = 15.sp, lineHeight = 19.sp, fontWeight = FontWeight.Medium, color = Color.White)
private val Day = DateTimeFormatter.ofPattern("MMM d, yyyy")

/** An episode as a card: its picture, then its name, day and what happens. Held: its versions. */
@Composable
internal fun EpisodeCard(
    episode: Episode,
    /** 0 not begun, 1 seen. */
    watched: Float,
    onPlay: () -> Unit,
    onVersions: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val focused = rememberFocused()
    Column(modifier.width(CardWidth).presses(focused, onPlay, onVersions), verticalArrangement = Arrangement.spacedBy(3.dp)) {
        // The card takes the highlight; the ring is drawn round its picture.
        Still(episode, watched, Modifier.fillMaxWidth().drawFocusRing(focused, LocalTokens.current, corner = StillCorner))
        BasicText(name(episode), Modifier.padding(top = 5.dp), style = NameStyle, maxLines = 1, overflow = TextOverflow.Ellipsis)
        state(episode, watched)?.let { BasicText(it, style = SmallStyle.copy(fontSize = 12.sp), maxLines = 1) }
        Overview(episode, lines = 2)
    }
}

/** The line between two episodes in the upright list. */
@Composable
internal fun EpisodeDivider() =
    Box(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 8.dp).fillMaxWidth().height(1.dp).background(Color(0xFF39424B)))

/** An episode in the upright list: its picture with its name and day beside it, and what happens under them. */
@Composable
internal fun EpisodeLine(episode: Episode, watched: Float, onPlay: () -> Unit, onVersions: () -> Unit) {
    Column(
        Modifier.fillMaxWidth().presses(rememberFocused(), onPlay, onVersions).padding(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
            Still(episode, watched, Modifier.width(LineStillWidth))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                BasicText(name(episode), style = NameStyle.copy(fontSize = 16.sp, lineHeight = 21.sp), maxLines = 3, overflow = TextOverflow.Ellipsis)
                state(episode, watched)?.let { BasicText(it, style = SmallStyle.copy(fontSize = 13.sp)) }
            }
        }
        Overview(episode, lines = 3)
    }
}

@OptIn(ExperimentalFoundationApi::class)
private fun Modifier.presses(focused: MutableState<Boolean>, onPlay: () -> Unit, onVersions: () -> Unit) = this
    .onFocusChanged { focused.value = it.isFocused }
    .selectKeys(onPlay, onVersions)
    .combinedClickable(interactionSource = null, indication = null, onLongClick = onVersions, onClick = onPlay)

/** Its picture, or its number while there's none; how far in along its foot, and dimmed until it's out. */
@Composable
private fun Still(episode: Episode, watched: Float, modifier: Modifier) {
    val out = isOut(episode)
    Box(
        modifier.aspectRatio(16f / 9f).clip(RoundedCornerShape(StillCorner)).background(DetailsBackground),
        contentAlignment = Alignment.Center,
    ) {
        BasicText("${episode.number}", style = TextStyle(fontSize = 30.sp, fontWeight = FontWeight.Bold, color = Color(0xFF6B7780)))
        if (episode.still != null) {
            AsyncImage(
                episode.still,
                null,
                contentScale = ContentScale.Crop,
                alpha = if (out) 1f else 0.45f,
                modifier = Modifier.fillMaxSize(),
            )
        }
        if (watched > 0f) WatchedBar(watched, Modifier.align(Alignment.BottomStart))
    }
}

@Composable
private fun Overview(episode: Episode, lines: Int) {
    val text = episode.overview?.takeIf { it.isNotBlank() } ?: return
    BasicText(text, style = SmallStyle.copy(fontSize = 13.sp, lineHeight = 18.sp), maxLines = lines, overflow = TextOverflow.Ellipsis)
}

private fun name(episode: Episode) = "${episode.number}. ${episode.name ?: "Episode ${episode.number}"}"

@Composable
private fun isOut(episode: Episode) = remember(episode) { episode.isOut(System.currentTimeMillis()) }

/** The day it came out, or what's been seen of it. */
@Composable
private fun state(episode: Episode, watched: Float): String? {
    val day = remember(episode) {
        episode.released?.let { Instant.ofEpochMilli(it).atZone(ZoneId.systemDefault()).format(Day) }
    }
    return when {
        !isOut(episode) -> "Out $day"
        watched >= 1f -> "Seen"
        watched > 0f -> "${(watched * 100).toInt()}% watched"
        else -> day
    }
}
