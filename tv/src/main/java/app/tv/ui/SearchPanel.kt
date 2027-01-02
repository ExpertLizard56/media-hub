package app.tv.ui

import android.os.SystemClock
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.key
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.tv.material3.Text
import app.hub.diagnostics.EventLog
import app.hub.ui.Input
import app.hub.ui.LocalInput
import app.hub.ui.requestFocusWhenReady
import app.hub.ui.selectKeys
import app.tv.model.OnDemandAccess
import app.tv.model.Title
import app.tv.model.TitleKind
import app.tv.ui.ondemand.HeadingStyle
import app.tv.ui.ondemand.OnDemandViewModel
import app.tv.ui.ondemand.PillButton
import app.tv.ui.ondemand.PosterTile
import app.tv.ui.ondemand.PosterWidth
import app.tv.ui.ondemand.Search
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** The half of the app on top lists this many channels until its Show all is pressed. */
private const val FEW_CHANNELS = 4
private val PosterGap = 14.dp

/** A row of posters with the line under each; held while the hub is asked, so what's below stays put. */
private val PosterRowHeight = 206.dp

/** What the lineup has for [query]. */
private data class OnTv(val query: String, val results: List<SearchResult>)

/**
 * Search, the same one in the guide (in the box opened down over it) and in On Demand
 * (Dec 23): channels and what's on them, then movies and shows, the half it was opened from on top
 * and kept short. A channel number puts On TV on top in both. Without On Demand it's channels alone.
 *
 * It opens on the microphone; Left then Select types instead, and the keyboard's search key (or
 * Down, once it's closed) moves into the results. A touch screen opens on the keyboard.
 */
@Composable
internal fun ColumnScope.SearchPanel(
    rows: List<ChannelRow>,
    /** Has the words, for both halves, and what On Demand found. */
    onDemand: OnDemandViewModel,
    /** Opened in On Demand rather than the guide. */
    onDemandFirst: Boolean,
    /** Open listening rather than waiting for a press (the remote's search key). */
    listenFirst: Boolean = false,
    onOpenTitle: (Title) -> Unit,
    onPick: (ChannelRow) -> Unit,
    /** Select held on a channel. */
    onHold: (ChannelRow) -> Unit,
) {
    val movies = onDemand.state.collectAsStateWithLifecycle().value.search
    val hasMovies = onDemand.access.collectAsStateWithLifecycle().value == OnDemandAccess.ALLOWED
    // The box's own copy, so typing never waits on the view model.
    var query by remember { mutableStateOf(movies.words) }
    val ask = { words: String ->
        query = words
        onDemand.search(words)
    }
    val onTv = channelsFor(query, rows)
    val channels = onTv?.results.orEmpty()
    val showTv = rows.isNotEmpty() || !hasMovies
    val tvOnTop = showTv && (!hasMovies || !onDemandFirst || (channels.isNotEmpty() && SearchIndex.isNumber(query)))
    // The first result is the top half's, once it has answered.
    val moviesSettled = !hasMovies || (!movies.searching && movies.words == query)
    val firstIsMovie = movies.titles.isNotEmpty() && (!tvOnTop || channels.isEmpty())
    val firstIsChannel = channels.isNotEmpty() && (tvOnTop || (moviesSettled && !firstIsMovie))
    val settled by rememberUpdatedState(if (tvOnTop && channels.isNotEmpty()) onTv?.query == query else moviesSettled)

    val field = remember { FocusRequester() }
    val mic = remember { FocusRequester() }
    val firstResult = remember { FocusRequester() }
    // The title opened from here, found again on coming back from its page.
    val again = remember { FocusRequester() }
    // Typing: the box is a text field with the keyboard up; otherwise it just shows the query.
    var typing by remember { mutableStateOf(false) }
    var hadFocus by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val touch = LocalInput.current == Input.TOUCH
    val list = remember(query) { LazyListState() }
    // Heard: straight into the results once they're in (the hub takes a moment to answer).
    val voice = rememberVoiceSearch(
        query = { query },
        onQuery = ask,
        onHeard = {
            scope.launch {
                withFrameNanos { }
                withTimeoutOrNull(ANSWER_WAIT_MS) { snapshotFlow { settled }.first { it } }
                firstResult.requestFocusWhenReady()
            }
        },
    )
    Text(if (hasMovies) "Search TV and On Demand" else "Search channels and shows", color = Color.White, fontSize = 20.sp)
    // Back up in the box: the headings above the first results are in view again.
    Box(Modifier.onFocusChanged { if (it.hasFocus && !touch) scope.launch { list.scrollToItem(0) } }) {
        SearchBox(
            query = query,
            onQueryChange = ask,
            typing = typing,
            onStartTyping = {
                hadFocus = false
                typing = true
            },
            onStopTyping = { typing = false },
            hadFocus = hadFocus,
            onHadFocus = { hadFocus = it },
            listening = voice.listening,
            field = field,
            mic = mic,
            firstResult = firstResult,
            hasResults = firstIsChannel || firstIsMovie,
            onMicPressed = {
                typing = false
                voice.press()
            },
        )
    }
    if (query.isBlank()) {
        Hint(voice.listening, voice.note, hasMovies)
    } else {
        val tvGroup: LazyListScope.(Boolean) -> Unit = { few ->
            channelResults(
                query,
                onTv,
                heading = hasMovies,
                few = few,
                all = movies.all,
                first = firstResult.takeIf { firstIsChannel },
                onAll = onDemand::showAllFound,
                onHold = onHold,
                onPick = onPick,
            )
        }
        // As much of the screen as is left below; scrolled within that.
        BoxWithConstraints(Modifier.weight(1f, fill = false)) {
            val across = ((maxWidth + PosterGap) / (PosterWidth + PosterGap)).toInt().coerceAtLeast(1)
            LazyColumn(Modifier.fillMaxWidth(), list, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                if (tvOnTop) tvGroup(hasMovies)
                if (hasMovies) {
                    titleResults(
                        movies,
                        across,
                        few = !tvOnTop && showTv,
                        first = firstResult.takeIf { firstIsMovie },
                        again = again,
                        onAll = onDemand::showAllFound,
                        onOpen = onOpenTitle,
                    )
                }
                if (showTv && !tvOnTop) tvGroup(false)
            }
            // Back from a title: its row of posters, below the headings and the line On TV starts with.
            LaunchedEffect(Unit) {
                val at = movies.titles.indexOfFirst { it.id == movies.opened }
                val grid = tvOnTop || !showTv || movies.all
                if (at >= 0 && grid) list.scrollToItem(at / across + if (tvOnTop) 2 else 0)
            }
        }
    }
    LaunchedEffect(Unit) {
        val back = movies.opened != null && again.requestFocusWhenReady(maxFrames = 30) >= 0
        if (back) return@LaunchedEffect
        mic.requestFocusWhenReady()
        if (listenFirst) voice.press() else if (touch && query.isEmpty()) typing = true
    }
}

/** How long something said waits for its answer before the highlight gives up on it. */
private const val ANSWER_WAIT_MS = 10_000L

/**
 * The lineup's matches for [query], made off the main thread so typing never waits on them; they
 * trail it by a moment. Null until the first search is done.
 */
@Composable
private fun channelsFor(query: String, rows: List<ChannelRow>): OnTv? {
    val index by produceState<SearchIndex?>(null, rows) {
        val started = SystemClock.elapsedRealtime()
        value = withContext(Dispatchers.Default) { SearchIndex.of(rows) }
        EventLog.event("search_index_built", "ms" to SystemClock.elapsedRealtime() - started)
    }
    return produceState<OnTv?>(null, query, index) {
        val i = index ?: return@produceState
        value = OnTv(query, withContext(Dispatchers.Default) { i.search(query) })
    }.value
}

/** Nothing asked yet: what can be. */
@Composable
private fun Hint(listening: Boolean, voiceNote: String?, hasMovies: Boolean) = Note(
    when {
        listening -> if (hasMovies) "Say a channel, a movie or a show" else "Say a channel or show"
        voiceNote != null -> voiceNote
        hasMovies -> "Type a channel, a movie or a show, or press the microphone"
        else -> "Type a name, a show, or a channel number, or press the microphone"
    },
)

@Composable
private fun Note(text: String) = Text(text, color = Dim, fontSize = 15.sp)

/** On TV: the channels, with what matched on them. [few]: the other half is below, so only the best until Show all. */
private fun LazyListScope.channelResults(
    query: String,
    onTv: OnTv?,
    heading: Boolean,
    few: Boolean,
    all: Boolean,
    first: FocusRequester?,
    onAll: () -> Unit,
    onHold: (ChannelRow) -> Unit,
    onPick: (ChannelRow) -> Unit,
) {
    val results = onTv?.results.orEmpty()
    if (heading) item("on tv") { GroupHeading("On TV", all, onAll.takeIf { few && results.size > FEW_CHANNELS }) }
    if (results.isEmpty()) {
        // Still looking (the first search waits for the index): say nothing yet.
        item("no channels") { Note(if (onTv?.query == query) "Nothing in your lineup matches “${query.trim()}”" else "") }
    }
    itemsIndexed(if (few && !all) results.take(FEW_CHANNELS) else results, key = { _, it -> it.row.key }) { i, result ->
        SearchResultRow(
            result,
            if (i == 0 && first != null) Modifier.focusRequester(first) else Modifier,
            onHold = { onHold(result.row) },
        ) { onPick(result.row) }
    }
}

/** On Demand: posters, [across] to a row. [few]: the other half is below, so one row that slides until Show all. */
private fun LazyListScope.titleResults(
    search: Search,
    across: Int,
    few: Boolean,
    first: FocusRequester?,
    again: FocusRequester,
    onAll: () -> Unit,
    onOpen: (Title) -> Unit,
) {
    val titles = search.titles
    val button = FocusRequester()
    val canShowAll = few && titles.size > across
    item("on demand") { GroupHeading("On Demand", search.all, onAll.takeIf { canShowAll }, button) }
    val tile: @Composable (Int, Title) -> Unit = { i, title ->
        PosterTile(
            title.name,
            title.poster,
            onClick = { onOpen(title) },
            modifier = Modifier
                .then(if (i == 0 && first != null) Modifier.focusRequester(first) else Modifier)
                .then(if (title.id == search.opened) Modifier.focusRequester(again) else Modifier)
                // Up from any poster of the first row, not only the ones under the button.
                .then(if (canShowAll && (!search.all || i < across)) Modifier.focusProperties { up = button } else Modifier),
            line = listOfNotNull(if (title.kind == TitleKind.MOVIE) "Movie" else "Show", title.year).joinToString(" · "),
        )
    }
    when {
        titles.isEmpty() -> item("no titles") {
            Box(Modifier.heightIn(min = if (few) PosterRowHeight else 0.dp)) {
                Note(
                    when {
                        search.searching -> "Looking…"
                        search.problem != null -> search.problem
                        else -> "No movie or show matches “${search.words.trim()}”"
                    },
                )
            }
        }

        few && !search.all -> item("title row") {
            val opened = titles.indexOfFirst { it.id == search.opened }.coerceAtLeast(0)
            LazyRow(
                Modifier.heightIn(min = PosterRowHeight),
                rememberLazyListState(opened),
                contentPadding = PaddingValues(vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(PosterGap),
            ) { itemsIndexed(titles, key = { _, it -> it.id }) { i, title -> tile(i, title) } }
        }

        else -> itemsIndexed(titles.chunked(across), key = { _, it -> "titles ${it.first().id}" }) { r, line ->
            Row(Modifier.padding(vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(PosterGap)) {
                line.forEachIndexed { i, title -> tile(r * across + i, title) }
            }
        }
    }
}

/** On TV or On Demand; [onAll], when there's more of it than shows, turns Show all on and off. */
@Composable
private fun GroupHeading(name: String, all: Boolean, onAll: (() -> Unit)?, button: FocusRequester? = null) {
    Row(
        // As tall with the button as without, so it coming and going moves nothing.
        Modifier.fillMaxWidth().heightIn(min = 44.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        BasicText(name, style = HeadingStyle)
        if (onAll != null) {
            PillButton(
                if (all) "Show fewer" else "Show all",
                onAll,
                if (button != null) Modifier.focusRequester(button) else Modifier,
            )
        }
    }
}

@Composable
private fun SearchResultRow(result: SearchResult, modifier: Modifier, onHold: () -> Unit, onClick: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    val fg = if (focused) FocusedText else Color.White
    val dim = if (focused) FocusedDim else Dim
    Row(
        modifier
            .fillMaxWidth()
            .onFocusChanged { focused = it.isFocused }
            .background(if (focused) FocusedBackground else Color.Transparent, RoundedCornerShape(10.dp))
            .selectKeys(onClick, onHold)
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ChannelIcon(result.row.channel)
        Spacer(Modifier.width(14.dp))
        Column {
            // Number and name; an upcoming event's start time is left to the line under it.
            val number = result.row.leftTop.takeIf { result.row.leftBottom == null && it.isNotEmpty() }
            Text(
                listOfNotNull(number, result.row.title).joinToString("  "),
                color = fg,
                fontSize = 18.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            result.why?.let { Text(it, color = dim, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis) }
        }
    }
}
