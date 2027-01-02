package app.tv.ui.ondemand

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorProducer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.hub.ui.LocalTokens
import app.hub.ui.MediaRow
import app.hub.ui.drawFocusRing
import app.hub.ui.rememberArt
import app.hub.ui.requestFocusWhenReady
import app.hub.ui.selectKeys
import app.tv.model.Version
import app.tv.ui.CardBackground
import app.tv.ui.DetailsBackground
import app.tv.ui.Dim
import app.tv.ui.LiveRed
import app.tv.ui.ScreenInsets
import app.tv.ui.focusHighlight
import app.tv.ui.keepsTaps
import app.tv.ui.onFocusedColor
import app.tv.ui.rememberFocused
import app.tv.ui.tapOutsideCloses
import coil3.compose.AsyncImage

// What On Demand's pages are built from.

/** A version's file, quality, sound and size, each on its own line as the hub gives them. */
private const val CHOICE_LINES = 5

internal val PosterWidth = 112.dp
private val PosterHeight = 168.dp
private val PosterCorner = 8.dp

internal val HeadingStyle = TextStyle(fontSize = 18.sp, fontWeight = FontWeight.Medium, color = Color.White)
internal val SmallStyle = TextStyle(fontSize = 14.sp, lineHeight = 19.sp, color = Dim)

/** A poster, and how far in it is along its foot. Its name isn't written under it (Dec 23): the picture says it. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun PosterTile(
    name: String,
    poster: String?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    /** Under it: the episode it's at. */
    line: String? = null,
    watched: Float? = null,
    onLongClick: (() -> Unit)? = null,
) {
    val tokens = LocalTokens.current
    val focused = rememberFocused()
    Column(
        modifier
            .width(PosterWidth)
            .semantics { contentDescription = name }
            .onFocusChanged { focused.value = it.isFocused }
            .then(if (onLongClick != null) Modifier.selectKeys(onClick, onLongClick) else Modifier)
            .combinedClickable(interactionSource = null, indication = null, onLongClick = onLongClick, onClick = onClick),
    ) {
        Box(
            Modifier
                .size(PosterWidth, PosterHeight)
                // The tile takes the highlight; the ring is drawn round its picture.
                .drawFocusRing(focused, tokens, corner = PosterCorner)
                .clip(RoundedCornerShape(PosterCorner)),
        ) {
            // In the picture's place until it's loaded, and when there's none.
            val standIn = rememberArt(name)
            AsyncImage(
                poster,
                null,
                placeholder = standIn,
                error = standIn,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
            if (watched != null) WatchedBar(watched, Modifier.align(Alignment.BottomStart))
        }
        if (line != null) {
            BasicText(
                line,
                Modifier.padding(top = 6.dp),
                style = SmallStyle.copy(fontSize = 12.sp),
                color = { if (focused.value) Color.White else Dim },
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/** How far in: a thin bar. */
@Composable
internal fun WatchedBar(fraction: Float, modifier: Modifier = Modifier, height: Dp = 4.dp) {
    Box(modifier.fillMaxWidth().height(height).background(Color(0x99000000))) {
        Box(Modifier.fillMaxWidth(fraction).fillMaxHeight().background(LiveRed))
    }
}

/**
 * A button of On Demand's: Play, a season, Pause. [on]: the one that's chosen. [main]: the page's one
 * main button, in white; only for a touch screen, as white is how a TV shows the highlight.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun PillButton(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    on: Boolean = false,
    main: Boolean = false,
) {
    val tokens = LocalTokens.current
    val focused = rememberFocused()
    val color = onFocusedColor(
        focused,
        tokens,
        when {
            main -> Color.Black
            on -> Color.White
            else -> Color(0xFFDDE3E8)
        },
    )
    val back = when {
        main -> Color.White
        on -> Color(0xFF52606C)
        else -> DetailsBackground
    }
    Row(
        modifier
            .background(back, RoundedCornerShape(20.dp))
            .focusHighlight(focused, tokens, corner = 20.dp)
            .clip(RoundedCornerShape(20.dp))
            .combinedClickable(interactionSource = null, indication = null, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = if (main) 12.dp else 9.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) {
            TintedIcon(icon, color)
            Spacer(Modifier.width(8.dp))
        }
        BasicText(label, style = TextStyle(fontSize = 15.sp, fontWeight = FontWeight.Medium), color = color, maxLines = 1)
    }
}

/** An icon whose colour is read as it's drawn, like the text beside it. */
@Composable
internal fun TintedIcon(icon: ImageVector, color: ColorProducer) {
    val painter = rememberVectorPainter(icon)
    Spacer(
        Modifier.size(20.dp).drawBehind { with(painter) { draw(size, colorFilter = ColorFilter.tint(color())) } },
    )
}

/** One choice in a [ChoicePanel]. */
internal class Choice(val title: String, val line: String?, val chosen: Boolean, val onChoose: () -> Unit)

/** A list to choose from, down the right side: versions, sound, subtitles. [note] is said when there's nothing yet. */
@Composable
internal fun ChoicePanel(title: String, choices: List<Choice>, note: String?, onClose: () -> Unit, width: Dp = 380.dp) {
    val first = remember { FocusRequester() }
    val chosen = choices.indexOfFirst { it.chosen }.coerceAtLeast(0)
    BackHandler(onBack = onClose)
    Box(Modifier.fillMaxSize().background(Color(0x80000000)).tapOutsideCloses(onClose)) {
        Column(
            Modifier
                .align(Alignment.CenterEnd)
                .fillMaxHeight()
                .widthIn(max = width)
                .fillMaxWidth()
                .background(CardBackground)
                .keepsTaps()
                // Past either end of the list, the highlight stays in it, not on what's behind.
                .focusProperties { onExit = { cancelFocusChange() } }
                .focusGroup()
                .windowInsetsPadding(ScreenInsets)
                .padding(horizontal = 16.dp, vertical = 24.dp),
        ) {
            BasicText(title, Modifier.padding(start = 8.dp, bottom = 12.dp), style = HeadingStyle)
            if (note != null) BasicText(note, Modifier.padding(8.dp), style = SmallStyle)
            LazyColumn(
                state = rememberLazyListState(initialFirstVisibleItemIndex = (chosen - 2).coerceAtLeast(0)),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                itemsIndexed(choices) { i, choice ->
                    MediaRow(
                        choice.title,
                        choice.line,
                        onClick = choice.onChoose,
                        marked = choice.chosen,
                        subtitleLines = CHOICE_LINES,
                        modifier = if (i == chosen) Modifier.focusRequester(first) else Modifier,
                    )
                }
            }
        }
    }
    LaunchedEffect(choices.isNotEmpty()) { if (choices.isNotEmpty()) first.requestFocusWhenReady() }
}

/** The versions there are, as the hub describes them. */
@Composable
internal fun VersionsPanel(list: VersionList, on: String?, onChoose: (Version) -> Unit, onClose: () -> Unit) {
    val versions = list.versions
    ChoicePanel(
        title = list.episode?.let { "Versions of ${it.code}" } ?: "Versions",
        choices = versions.orEmpty().map { version ->
            Choice(
                version.name.lines().joinToString(" · ") { it.trim() },
                version.details.lines().map { it.trim() }.filter { it.isNotEmpty() }.joinToString("\n").ifEmpty { null },
                chosen = version.url == on,
            ) { onChoose(version) }
        },
        note = when {
            versions == null -> "Looking for versions…"
            list.problem != null -> list.problem
            versions.isEmpty() -> "There's no version of this to play."
            else -> null
        },
        onClose = onClose,
        width = 520.dp,
    )
}
