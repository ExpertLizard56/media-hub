package app.tv.ui.ondemand

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.BookmarkBorder
import androidx.compose.material.icons.filled.Layers
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Replay
import androidx.compose.material.icons.filled.SmartDisplay
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.hub.ui.Input
import app.hub.ui.LocalInput
import app.hub.ui.LocalUpright
import app.hub.ui.requestFocusWhenReady
import app.tv.model.Episode
import app.tv.model.TitleDetails
import app.tv.model.TitleKind
import app.tv.model.WatchPoint
import app.tv.ui.ScreenInsets
import coil3.compose.AsyncImage

/** The page's margin; on a phone sideways, wide enough for the Back button to be in it. */
private val Side: Dp
    @Composable get() = when {
        LocalUpright.current -> 16.dp
        LocalInput.current == Input.TOUCH -> 64.dp
        // Beside the sidebar.
        else -> 16.dp
    }

/**
 * A movie's or show's own page: its picture, about it, Play, and a show's episodes. On a TV and a phone
 * sideways the picture is behind the page and the episodes are a row of cards; upright the picture is
 * across the top, going up with the page, and the episodes are a list.
 */
@Composable
internal fun TitleScreen(page: TitlePage, versionsOpen: Boolean, channelAbove: Boolean, viewModel: OnDemandViewModel) {
    val details = page.details
    val title = details.title
    val points by viewModel.points.collectAsStateWithLifecycle()
    val seen by viewModel.seen.collectAsStateWithLifecycle()
    val point = points.find { it.title.id == title.id }
    val next = remember(details, point, seen) { if (title.kind == TitleKind.SERIES) viewModel.upNext(details) else null }
    var chosenSeason by rememberSaveable(title.id) { mutableIntStateOf(NO_SEASON) }
    val season = chosenSeason.takeIf { it != NO_SEASON } ?: next?.season ?: details.seasons.firstOrNull()
    val episodes = remember(details, season) { details.episodes.filter { it.season == season } }
    val play = remember { FocusRequester() }
    val playable = title.kind == TitleKind.MOVIE || next != null
    val myList by viewModel.myList.collectAsStateWithLifecycle()
    val listed = myList.any { it.id == title.id }
    // Not before Play is known of: a highlight on My List while the page loads would be pressed by mistake.
    val hasButtons = playable || page.loaded
    val context = LocalContext.current
    var noTrailerApp by remember { mutableStateOf(false) }
    val touch = LocalInput.current == Input.TOUCH
    val upright = LocalUpright.current
    val side = PaddingValues(horizontal = Side)
    // What the versions list was opened from, to be back on once it closes.
    var askedFrom by remember { mutableStateOf<String?>(null) }
    val asker = remember { FocusRequester() }
    fun Modifier.asks(from: String) = if (askedFrom == from) focusRequester(asker) else this
    fun watched(episode: Episode) = when {
        point?.episode?.id == episode.id -> point.fraction
        episode.id in seen -> 1f
        else -> 0f
    }
    fun versionsOf(episode: Episode) {
        askedFrom = episode.id
        viewModel.showVersions(title, episode)
    }

    if (!upright) Backdrop(title.background)
    LazyColumn(
        // Upright the picture goes behind the status bar; everything else keeps clear of the bars.
        if (upright) Modifier.fillMaxSize() else Modifier.fillMaxSize().windowInsetsPadding(ScreenInsets),
        state = rememberLazyListState(),
        contentPadding = PaddingValues(top = if (upright) 0.dp else 32.dp, bottom = 32.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (upright) {
            item("picture") { PictureOnTop(page, short = channelAbove) }
        } else {
            item("about") { About(page, Modifier.padding(side)) }
        }
        if (hasButtons) {
            item("buttons") {
                Buttons(
                    playable,
                    point,
                    next,
                    play,
                    side,
                    versions = Modifier.asks(VERSIONS_BUTTON),
                    onPlay = { fromStart -> viewModel.play(title, next, fromStart = fromStart) },
                    onVersions = {
                        askedFrom = VERSIONS_BUTTON
                        viewModel.showVersions(title, next)
                    },
                    listed = listed,
                    onMyList = { viewModel.toggleMyList(title) },
                    onTrailer = details.trailer?.let { { noTrailerApp = !openTrailer(context, it) } },
                )
                if (noTrailerApp) BasicText("Nothing on this device can open YouTube", Modifier.padding(side), style = SmallStyle)
            }
        }
        if (upright) item("story") { Story(details, Modifier.padding(side)) }
        if (details.seasons.size > 1) {
            item("seasons") { Seasons(details.seasons, season, side) { chosenSeason = it } }
        }
        if (upright) {
            itemsIndexed(episodes, key = { _, it -> it.id }) { i, episode ->
                if (i > 0) EpisodeDivider()
                EpisodeLine(episode, watched(episode), { viewModel.play(title, episode) }, { versionsOf(episode) })
            }
        } else if (episodes.isNotEmpty()) {
            item("episodes") {
                // Each season's row starts at the episode that's next, if it's in there.
                key(season) {
                    val start = episodes.indexOfFirst { it.id == next?.id }.coerceAtLeast(0)
                    val first = remember { FocusRequester() }
                    LazyRow(
                        Modifier.focusRestorer(first),
                        state = rememberLazyListState(initialFirstVisibleItemIndex = start),
                        contentPadding = PaddingValues(horizontal = Side, vertical = 6.dp),
                        horizontalArrangement = Arrangement.spacedBy(16.dp),
                    ) {
                        itemsIndexed(episodes, key = { _, it -> it.id }) { i, episode ->
                            EpisodeCard(
                                episode,
                                watched(episode),
                                onPlay = { viewModel.play(title, episode) },
                                onVersions = { versionsOf(episode) },
                                modifier = Modifier
                                    .asks(episode.id)
                                    .then(if (i == start) Modifier.focusRequester(first) else Modifier),
                            )
                        }
                    }
                }
            }
        }
    }
    if (touch) TouchTop(viewModel::back)
    // Play once there's something to play; once the versions list has closed, what opened it.
    LaunchedEffect(hasButtons, playable, versionsOpen) {
        if (touch || !hasButtons || versionsOpen) return@LaunchedEffect
        if (askedFrom == null || asker.requestFocusWhenReady(maxFrames = 30) < 0) play.requestFocusWhenReady()
    }
}

private const val NO_SEASON = -1
private const val VERSIONS_BUTTON = "versions"

private val BackSize = 40.dp

private val NameStyle = TextStyle(fontSize = 30.sp, lineHeight = 34.sp, fontWeight = FontWeight.Bold, color = Color.White)
private val StoryStyle = SmallStyle.copy(fontSize = 15.sp, lineHeight = 21.sp, color = Color(0xFFDDE3E8))

/** The title's own picture behind its page, dark enough to read over. */
@Composable
private fun Backdrop(background: String?) {
    if (background == null) return
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopEnd) {
        Box(Modifier.fillMaxHeight().aspectRatio(16f / 9f, matchHeightConstraintsFirst = true)) {
            AsyncImage(
                background,
                null,
                contentScale = ContentScale.Crop,
                alignment = Alignment.TopCenter,
                modifier = Modifier.fillMaxSize(),
            )
            // Its left edge goes into the page's black, where the screen's wider than it.
            Box(Modifier.fillMaxSize().background(Brush.horizontalGradient(0f to Color.Black, 0.35f to Color.Transparent)))
        }
        Box(Modifier.fillMaxSize().background(Brush.horizontalGradient(0f to Color(0xE6000000), 0.8f to Color(0x33000000))))
        Box(Modifier.fillMaxSize().background(Brush.verticalGradient(0.25f to Color.Transparent, 0.7f to Color(0xE6000000), 1f to Color.Black)))
    }
}

/** Upright: the picture across the top, fading into the page, with the name and facts over its foot. [short] under a channel. */
@Composable
private fun PictureOnTop(page: TitlePage, short: Boolean) {
    val title = page.details.title
    val picture = title.background ?: title.poster
    Box(Modifier.fillMaxWidth()) {
        if (picture != null) {
            Box(Modifier.fillMaxWidth().aspectRatio(if (LocalConfiguration.current.screenWidthDp < 600 && !short) 1.15f else 16f / 9f)) {
                AsyncImage(
                    picture,
                    null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize().drawWithContent {
                        drawContent()
                        // Ends past the picture's foot: on its last row a gradient can come out clear, a bright line.
                        drawRect(
                            Brush.verticalGradient(0.36f to Color.Transparent, 0.86f to Color.Black, 1f to Color.Black, endY = size.height * 1.1f),
                        )
                    },
                )
            }
        } else {
            Spacer(Modifier.windowInsetsPadding(ScreenInsets).height(140.dp))
        }
        Column(
            Modifier.align(Alignment.BottomStart).padding(horizontal = Side),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            BasicText(title.name, style = NameStyle, maxLines = 3, overflow = TextOverflow.Ellipsis)
            Facts(page.details)
            Notice(page)
        }
    }
}

@Composable
private fun About(page: TitlePage, modifier: Modifier) {
    val details = page.details
    Column(modifier.widthIn(max = 620.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        BasicText(details.title.name, style = NameStyle, maxLines = 2, overflow = TextOverflow.Ellipsis)
        Facts(details)
        details.title.description?.let {
            // A show's episodes are to be in sight under it.
            val lines = if (details.title.kind == TitleKind.SERIES) 3 else 6
            BasicText(it, style = StoryStyle, maxLines = lines, overflow = TextOverflow.Ellipsis)
        }
        Cast(details)
        Notice(page)
    }
}

/** Upright: what it's about, a tap showing all of it, and who's in it. */
@Composable
private fun Story(details: TitleDetails, modifier: Modifier) {
    var all by rememberSaveable(details.title.id) { mutableStateOf(false) }
    Column(modifier.padding(top = 4.dp, bottom = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        details.title.description?.let {
            BasicText(
                it,
                Modifier.clickable(interactionSource = null, indication = null) { all = !all },
                style = StoryStyle,
                maxLines = if (all) Int.MAX_VALUE else 4,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Cast(details)
    }
}

@Composable
private fun Facts(details: TitleDetails) {
    val title = details.title
    val facts = listOfNotNull(
        title.year,
        details.runtime,
        title.rating?.let { "★ $it" },
        title.genres.take(3).joinToString(", ").ifEmpty { null },
    )
    if (facts.isNotEmpty()) BasicText(facts.joinToString("  ·  "), style = SmallStyle)
}

@Composable
private fun Cast(details: TitleDetails) {
    if (details.cast.isEmpty()) return
    BasicText("With ${details.cast.take(4).joinToString(", ")}", style = SmallStyle, maxLines = 1, overflow = TextOverflow.Ellipsis)
}

/** What the page is waiting for or couldn't get. */
@Composable
private fun Notice(page: TitlePage) {
    val details = page.details
    val note = page.problem
        ?: "Loading…".takeIf { !page.loaded }
        ?: "No episodes are listed for this show.".takeIf { details.title.kind == TitleKind.SERIES && details.episodes.isEmpty() }
    if (note != null) BasicText(note, style = SmallStyle)
}

/** A button beside Play. */
private class PageButton(val label: String, val icon: ImageVector, val modifier: Modifier = Modifier, val onClick: () -> Unit)

/**
 * Play or Resume, Start over, Versions, My List and Trailer; upright, Play is across the page with the
 * others under it in twos. Not [playable] (nothing's out yet): only the last two.
 */
@Composable
private fun Buttons(
    playable: Boolean,
    point: WatchPoint?,
    next: Episode?,
    play: FocusRequester,
    side: PaddingValues,
    versions: Modifier,
    onPlay: (fromStart: Boolean) -> Unit,
    onVersions: () -> Unit,
    listed: Boolean,
    onMyList: () -> Unit,
    onTrailer: (() -> Unit)?,
) {
    val label = playLabel(point, next)
    val upright = LocalUpright.current
    val begun = point != null && point.positionMs > 0
    val rest = listOfNotNull(
        if (playable && begun) PageButton("Start over", Icons.Filled.Replay) { onPlay(true) } else null,
        if (playable) PageButton("Versions", Icons.Filled.Layers, versions, onVersions) else null,
        PageButton(
            if (listed) "In My List" else "Add to My List",
            if (listed) Icons.Filled.Bookmark else Icons.Filled.BookmarkBorder,
            if (playable) Modifier else Modifier.focusRequester(play),
            onMyList,
        ),
        onTrailer?.let { PageButton("Trailer", Icons.Filled.SmartDisplay, onClick = it) },
    )
    if (upright) {
        Column(Modifier.padding(side).padding(vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (playable) PillButton(label, { onPlay(false) }, Modifier.fillMaxWidth(), Icons.Filled.PlayArrow, main = true)
            rest.chunked(2).forEach { two ->
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    two.forEach { PillButton(it.label, it.onClick, it.modifier.weight(1f), it.icon) }
                }
            }
        }
    } else {
        FlowRow(
            Modifier.padding(side).padding(vertical = 8.dp).focusRestorer(play).focusGroup(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            val main = LocalInput.current == Input.TOUCH
            if (playable) PillButton(label, { onPlay(false) }, Modifier.focusRequester(play), Icons.Filled.PlayArrow, main = main)
            rest.forEach { PillButton(it.label, it.onClick, it.modifier, it.icon) }
        }
    }
}

private fun playLabel(point: WatchPoint?, next: Episode?): String {
    val resuming = point != null && point.positionMs > 0 && point.episode?.id == next?.id
    val left = if (resuming) (point!!.durationMs - point.positionMs) / 60_000 else 0
    return listOfNotNull(
        listOfNotNull(if (resuming) "Resume" else "Play", next?.code).joinToString(" "),
        "$left min left".takeIf { left > 0 },
    ).joinToString(" · ")
}

@Composable
private fun Seasons(seasons: List<Int>, season: Int?, side: PaddingValues, onChoose: (Int) -> Unit) {
    val current = remember { FocusRequester() }
    LazyRow(
        Modifier.focusRestorer(current).padding(bottom = 6.dp),
        state = rememberLazyListState(initialFirstVisibleItemIndex = seasons.indexOf(season).coerceAtLeast(0)),
        contentPadding = side,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        items(seasons, key = { it }) { number ->
            PillButton(
                if (number == 0) "Specials" else "Season $number",
                onClick = { onChoose(number) },
                modifier = if (number == season) Modifier.focusRequester(current) else Modifier,
                on = number == season,
            )
        }
    }
}

/** A touch screen's Back button, and a shade so the status bar can be read over the page. */
@Composable
private fun TouchTop(onBack: () -> Unit) {
    Box(Modifier.fillMaxWidth().background(Brush.verticalGradient(listOf(Color(0xB3000000), Color.Transparent)))) {
        Box(
            Modifier
                .windowInsetsPadding(ScreenInsets)
                .padding(8.dp)
                .size(BackSize)
                .clip(CircleShape)
                .background(Color(0x99000000))
                .clickable(onClickLabel = "Back", onClick = onBack),
            contentAlignment = Alignment.Center,
        ) { TintedIcon(Icons.AutoMirrored.Filled.ArrowBack) { Color.White } }
    }
}
