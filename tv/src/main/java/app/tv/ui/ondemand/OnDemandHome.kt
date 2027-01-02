package app.tv.ui.ondemand

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListPrefetchStrategy
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.layout.LazyLayoutCacheWindow
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.hub.ui.HeadedRow
import app.hub.ui.Input
import app.hub.ui.LocalInput
import app.hub.ui.LocalUpright
import app.hub.ui.requestFocusWhenReady
import app.tv.model.CatalogRow
import app.tv.model.Title
import app.tv.model.TitleKind
import app.tv.model.WatchPoint
import app.tv.ui.QuickScroll
import app.tv.ui.WholeRowScroll

/** The pages' margin; on a touch screen, in line with the touch bar. */
internal val PageSide: Dp
    @Composable get() = when {
        LocalUpright.current -> 8.dp
        LocalInput.current == Input.TOUCH -> 16.dp
        // Beside the sidebar.
        else -> 12.dp
    }

/** The highlight this near a row's end: the next page is asked for. */
private const val NEAR_THE_END = 10

/** How many posters show across a TV: built with their row, ahead of it coming into view. */
private const val POSTERS_ACROSS = 8

/** How many rows past the lowest one built have their titles fetched. */
private const val ROWS_AHEAD = 4

/**
 * One of On Demand's places: My List, with what's part way through, or the rows of movies or shows. Which
 * place is chosen beside it (the sidebar) or above it (a phone's touch bar). A phone's search box
 * ([search]) is over the rows; a TV's is the guide's own.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun OnDemandHome(
    state: OnDemandState,
    viewModel: OnDemandViewModel,
    /** Back from a title, on a TV: the highlight goes on its poster. */
    returning: Boolean = false,
    /** What the highlight was on has gone. */
    onHighlightLost: () -> Unit = {},
    search: (@Composable BoxScope.() -> Unit)? = null,
) {
    val points by viewModel.points.collectAsStateWithLifecycle()
    // Where the highlight was, so it's there again on coming back from a title: its row and title.
    var last by rememberSaveable { mutableStateOf<String?>(null) }
    val again = remember { FocusRequester() }
    // Not observed: the first press would then redraw the whole page, every row and poster, just as it scrolls.
    val lastWas = remember { Snapshot.withoutReadObservation { last } }
    // The poster Select is held on, and which one that is, to be back on once its pop-up closes.
    var asking by remember { mutableStateOf<HeldTitle?>(null) }
    var heldAt by remember { mutableStateOf<String?>(null) }
    val heldTile = remember { FocusRequester() }
    val myList by viewModel.myList.collectAsStateWithLifecycle()
    val rows = remember(state.rows, state.place, state.order) { state.rowsOf(state.place.kind) }
    fun tile(id: String) = Modifier.remembered(id, lastWas, again) { last = it }
        .then(if (id == heldAt) Modifier.focusRequester(heldTile) else Modifier)
    fun hold(id: String, title: Title, point: WatchPoint? = null) {
        heldAt = id
        asking = HeldTitle(title, point)
    }
    fun againIn(row: String) = again.takeIf { lastWas?.startsWith("$row/") == true }
    val touch = LocalInput.current == Input.TOUCH

    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize()) {
            Box(Modifier.weight(1f)) {
                // Each place keeps its own spot down the page.
                key(state.place) {
                    // The rows just off the screen stay built, both ways, so none is built while sliding in.
                    val list = rememberLazyListState(LazyLayoutCacheWindow(aheadFraction = 0.6f, behindFraction = 0.6f))
                    PosterRows(
                        list,
                        // No spacing here: a row with nothing in it isn't drawn, and would still get its share.
                        contentPadding = if (touch) PaddingValues(bottom = 10.dp) else PaddingValues(vertical = 24.dp),
                    ) {
                        if (state.place == OnDemandPlace.MY_LIST) {
                            for (listed in state.myListRows) {
                                val row = listed.key
                                if (listed == MyListRow.WATCHING) {
                                    if (points.isEmpty()) continue
                                    item(row) {
                                        ContinueWatching(
                                            points,
                                            again.takeIf { points.any { "$row/${it.title.id}" == lastWas } },
                                            tile = { id -> tile("$row/$id") },
                                            onOpen = viewModel::resume,
                                            onHold = { hold("$row/${it.title.id}", it.title, it) },
                                        )
                                    }
                                    continue
                                }
                                val titles = myList.filter { it.kind == listed.kind }
                                if (titles.isEmpty()) continue
                                item(row) {
                                    TitlesRow(listed.title, titles, againIn(row), { tile("$row/$it") }, { viewModel.openTitle(it) }) {
                                        hold("$row/${it.id}", it)
                                    }
                                }
                            }
                            if (myList.isEmpty()) {
                                val how = if (touch) "press and hold its poster" else "hold Select on its poster"
                                item("none") { Note("${if (points.isEmpty()) "Nothing here yet. " else ""}To add a movie or show, open it and choose Add to My List, or $how.") }
                            }
                            return@PosterRows
                        }
                        if (rows == null) item("loading") { Note("Loading…") }
                        state.rowProblem?.let { item("problem") { Note(it) } }
                        if (rows?.isEmpty() == true && state.rowProblem == null) {
                            item("none") { Note(if (state.place == OnDemandPlace.MOVIES) "The Media Hub lists no movies." else "The Media Hub lists no shows.") }
                        }
                        itemsIndexed(rows.orEmpty(), key = { _, row -> row.key }) { i, row ->
                            // The next rows' titles are fetched now, so a row is built with its posters
                            // before it's reached, not filled in while it slides into view.
                            LaunchedEffect(row.key) { rows.orEmpty().drop(i + 1).take(ROWS_AHEAD).forEach(viewModel::content) }
                            TitleRow(row, viewModel, againIn(row.key), { tile("${row.key}/$it") }) {
                                hold("${row.key}/${it.id}", it)
                            }
                        }
                    }
                }
                search?.invoke(this)
            }
        }
        asking?.let { held ->
            HeldPanel(held, listed = myList.any { it.id == held.title.id }, viewModel) { asking = null }
        }
    }
    LaunchedEffect(Unit) {
        if (!returning) return@LaunchedEffect
        if (lastWas == null || again.requestFocusWhenReady(maxFrames = 30) < 0) onHighlightLost()
    }
    // The pop-up has gone: back to the poster it was about, if that's still there.
    LaunchedEffect(asking == null) {
        if (touch || heldAt == null || asking != null) return@LaunchedEffect
        if (heldTile.requestFocusWhenReady(maxFrames = 30) < 0) onHighlightLost()
    }
}

/** Notes [id] as it takes the highlight, and is the one [again] finds if it had it before. */
private fun Modifier.remembered(id: String, lastWas: String?, again: FocusRequester, note: (String) -> Unit): Modifier =
    (if (id == lastWas) focusRequester(again) else this).onFocusChanged { if (it.isFocused) note(id) }

@Composable
private fun ContinueWatching(
    points: List<WatchPoint>,
    again: FocusRequester?,
    tile: (String) -> Modifier,
    onOpen: (WatchPoint) -> Unit,
    onHold: (WatchPoint) -> Unit,
) = PosterRow(MyListRow.WATCHING.title, again) { first ->
    posters(points, { it.title }, first, tile, onOpen, onHold, line = { it.episode?.code }, watched = { it.fraction })
}

@Composable
private fun TitleRow(
    row: CatalogRow,
    viewModel: OnDemandViewModel,
    again: FocusRequester?,
    tile: (String) -> Modifier,
    onHold: (Title) -> Unit,
) {
    val content by viewModel.content(row).collectAsStateWithLifecycle()
    // A row with nothing in it just isn't there.
    if (content.titles.isEmpty() && !content.loading && content.problem == null) return
    PosterRow(row.name, again) { first ->
        posters(content.titles, { it }, first, tile, { viewModel.openTitle(it) }, onHold, onNearEnd = { viewModel.more(row) })
        if (content.titles.isEmpty()) item("note") { Box(Modifier.height(168.dp)) { Note(content.problem ?: "Loading…", side = false) } }
    }
}

/** One of My List's rows: all of it is there at once. */
@Composable
private fun TitlesRow(
    name: String,
    titles: List<Title>,
    again: FocusRequester?,
    tile: (String) -> Modifier,
    onOpen: (Title) -> Unit,
    onHold: (Title) -> Unit,
) = PosterRow(name, again) { first -> posters(titles, { it }, first, tile, onOpen, onHold) }

/** The posters of a row, one for each of [all]; [onNearEnd] when the last few are reached. */
private fun <T> LazyListScope.posters(
    all: List<T>,
    title: (T) -> Title,
    first: FocusRequester,
    tile: (String) -> Modifier,
    onOpen: (T) -> Unit,
    onHold: (T) -> Unit,
    line: (T) -> String? = { null },
    watched: (T) -> Float? = { null },
    onNearEnd: (() -> Unit)? = null,
) = itemsIndexed(all, key = { _, it -> title(it).id }) { i, it ->
    if (onNearEnd != null && i >= all.size - NEAR_THE_END) LaunchedEffect(all.size) { onNearEnd() }
    val shown = title(it)
    PosterTile(
        shown.name,
        shown.poster,
        onClick = { onOpen(it) },
        modifier = tile(shown.id).then(if (i == 0) Modifier.focusRequester(first) else Modifier),
        line = line(it),
        watched = watched(it),
        onLongClick = { onHold(it) },
    )
}

/** The page's rows, scrolled as the guide's channels are: whole ones ([WholeRowScroll]). */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun PosterRows(list: LazyListState, contentPadding: PaddingValues, rows: LazyListScope.() -> Unit) =
    CompositionLocalProvider(LocalBringIntoViewSpec provides remember(list) { WholeRowScroll(list, tallRows = true) }) {
        LazyColumn(Modifier.fillMaxSize(), state = list, contentPadding = contentPadding, content = rows)
    }

/**
 * A heading and its posters along; coming back up or down to it finds the one left. The row
 * answers every request for the highlight itself, so [again], if it's in here, is the one it gives.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun PosterRow(
    name: String,
    again: FocusRequester?,
    posters: LazyListScope.(FocusRequester) -> Unit,
) {
    val first = remember { FocusRequester() }
    HeadedRow(
        name,
        headingContent = { BasicText(it, Modifier.padding(start = PageSide, bottom = 4.dp), style = HeadingStyle) },
    ) {
        // Along the row, posters scroll as anything else does; only the page goes by whole rows.
        CompositionLocalProvider(LocalBringIntoViewSpec provides QuickScroll) {
            LazyRow(
                Modifier.padding(bottom = 14.dp).focusRestorer(again ?: first),
                state = rememberLazyListState(prefetchStrategy = remember { LazyListPrefetchStrategy(POSTERS_ACROSS) }),
                contentPadding = PaddingValues(horizontal = PageSide, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(14.dp),
            ) { posters(first) }
        }
    }
}

@Composable
private fun Note(text: String, side: Boolean = true) =
    BasicText(text, Modifier.padding(horizontal = if (side) PageSide else 0.dp, vertical = 6.dp), style = SmallStyle)

/** The poster Select is held on; [point] if it's one of Continue Watching's. */
private class HeldTitle(val title: Title, val point: WatchPoint?)

@Composable
private fun HeldPanel(held: HeldTitle, listed: Boolean, viewModel: OnDemandViewModel, onClose: () -> Unit) = ChoicePanel(
    title = held.title.name,
    choices = listOfNotNull(
        Choice("Open its page", null, chosen = false) {
            onClose()
            viewModel.openTitle(held.title)
        },
        Choice(if (listed) "Remove from My List" else "Add to My List", null, chosen = false) {
            onClose()
            viewModel.toggleMyList(held.title)
        },
        held.point?.let {
            Choice("Remove from Continue Watching", null, chosen = false) {
                onClose()
                viewModel.forget(it)
            }
        },
    ),
    note = null,
    onClose = onClose,
)
