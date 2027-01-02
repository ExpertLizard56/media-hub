package app.tv.ui

import android.content.res.Configuration
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusProperties
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Text
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.hub.diagnostics.EventLog
import app.hub.ui.LocalUpright
import app.hub.ui.Notice
import app.hub.ui.NoticeBar
import app.hub.ui.RailAction
import app.hub.ui.moveKeys
import app.hub.ui.onKeyDown
import app.hub.ui.requestFocusWhenReady
import app.tv.repository.EventSchedule
import app.tv.repository.Arranged
import app.tv.repository.ListPart
import app.tv.repository.Section
import app.tv.repository.SectionKind
import app.tv.ui.ondemand.GuideStart
import app.tv.ui.ondemand.OnDemandPlace
import java.time.Instant
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * The main screen: the sidebar of sections, the details panel for what is highlighted, the time
 * header and the channel list with each row's guide (or event card). Search, the channel pop-up
 * and Reorder open over it.
 *
 * It stays one function, its complexity suppressed: what is highlighted, where the guide is scrolled
 * and which row is moving are read and changed by every part of it, so splitting it would thread
 * those through hand-in-hand functions with nothing gained. Its parts are named steps instead
 * (PanelContent, GuideBody and the guide's own pieces), which is what the count sums. What stands
 * apart from the highlight is elsewhere: SettingsBox, ChannelDialogs, ChannelEdits, SourceSettings.
 */
@Suppress("CyclomaticComplexMethod")
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun ChannelListScreen(
    rows: List<ChannelRow>,
    /** The time the rows' guide cells cover. */
    window: GuideWindow,
    /** The list's runs, listed in the sidebar. */
    sections: List<Section>,
    /** A touch screen's guide is one part at a time: the ones there are, the one these rows are (null on a TV: all), and going to another. */
    parts: List<GuidePart>,
    part: GuidePart?,
    onPart: (GuidePart) -> Unit,
    focusedIndex: Int,
    onPlay: (Int) -> Unit,
    /** Left past a programme's cut-off start, or Right past the last box: scroll the guide in time. */
    onShowGuideFrom: (Instant) -> Unit,
    /** The highlight is back on a channel: the guide returns to now. */
    onResetGuide: () -> Unit,
    /** Changes to the channels: Reorder, the channel pop-up's, categories, the sections' order. */
    edits: ChannelEdits,
    /** Settings, Sources. */
    sources: SourceSettings,
    onNotice: (String) -> Unit,
    /** A short message along the bottom ("… swapped with …"). */
    notice: Notice?,
    /** Settings, Lineup pressed. */
    onLineup: () -> Unit,
    /** A row took the highlight: where the list opens next time. */
    onHighlight: (Int) -> Unit,
    /** The channel on now is showing small at the top right (MiniPlayer), after Back went from it to here. */
    smallPicture: Boolean,
    /** Back with the small picture up: it goes. */
    onCloseSmallPicture: () -> Unit,
    /** What Settings, Media Hub says about On Demand here. */
    onDemandNote: String?,
    /** Asks the hub again whether this device has On Demand. */
    onAskOnDemand: () -> Unit,
    /** Its part of Settings, Arrange sections. */
    onDemandSections: Arranged,
    /** From the touch bar, opens On Demand, on search if that's open here. */
    onOnDemand: (searching: Boolean) -> Unit,
    /** On a TV, On Demand in here; null on a touch screen, where it has a screen of its own. */
    onDemand: GuideOnDemand?,
    /** What On Demand closed to it for. */
    start: GuideStart?,
    /** Search is about to open afresh. */
    onNewSearch: () -> Unit,
    /** Search, shown in its box: whether to start listening, and what Select and holding it do to a channel. */
    search: @Composable ColumnScope.(Boolean, (ChannelRow) -> Unit, (ChannelRow) -> Unit) -> Unit,
    /** Nothing set up: the empty list says where to add things. */
    noSources: Boolean,
    /** Why no channels came back from what's set up, or null: the empty list says it. */
    loadProblem: String?,
    /** Settings, Lineup, while it's open: shown in the Settings box. */
    lineup: (@Composable () -> Unit)?,
    onLineupBack: () -> Unit,
    /**
     * A downloaded update's version: the sidebar's Update row, the touch bar's round one, and the bar
     * along the bottom of the guide (and of the box Settings, Search and Lineup open in).
     */
    updateReady: String?,
    onUpdate: () -> Unit,
) {
    val settingsFocus = remember { FocusRequester() }
    // Settings' page showing in its box; null while Settings is closed.
    var settingsPage by remember { mutableStateOf(if (start == GuideStart.Settings) SettingsPage.MENU else null) }
    // Settings was opened from On Demand (its touch bar): closing it goes back there.
    var fromOnDemand by remember { mutableStateOf(start == GuideStart.Settings) }
    val emptyMessage =
        if (loadProblem != null) {
            "${loadProblem.trimEnd('.')}. It's asked again every few minutes; change it in Settings, Sources."
        } else if (noSources) {
            "No channels yet. Open Settings, then Sources, to add Xtream Codes, an M3U playlist or an HDHomeRun, or to get them from another of your devices."
        } else {
            "Nothing is ticked yet. Open Settings, then Lineup, to choose what this box shows."
        }
    // A touch screen's bar of buttons, measured so the open box can start under it.
    var touchBarHeight by remember { mutableIntStateOf(0) }
    // The pop-ups over the list: a channel's menu and what it opens.
    val dialogs = remember { ChannelDialogsState() }
    // Each part keeps its own place.
    val listStates = GuidePart.entries.associateWith {
        val from = if (part == null || it == part) focusedIndex - 3 else 0
        rememberLazyListState(initialFirstVisibleItemIndex = from.coerceAtLeast(0))
    }
    val listState = listStates.getValue(part ?: GuidePart.LIVE_TV)
    val focused = remember { FocusRequester() }
    // The Update button of the bar along the bottom of the guide: Down from the last channel.
    val updateFocus = remember { FocusRequester() }
    // Highlight the current channel once on entry; never again, or scrolling back past it would steal focus.
    // With On Demand open over it, the highlight is that's.
    var initialFocusDone by remember { mutableStateOf(onDemand?.open == true) }
    val scope = rememberCoroutineScope()
    // The focused channel, and so the section the sidebar marks as current.
    var currentIndex by remember { mutableIntStateOf(focusedIndex) }
    val currentSection by remember(sections) {
        derivedStateOf { sections.indexOfFirst { currentIndex >= it.start && currentIndex < it.end }.coerceAtLeast(0) }
    }
    // On a touch screen (the app on a phone) nothing takes the highlight as the list is swiped, so the
    // sidebar marked the first section whatever was in view (Oct 3): there it follows the top row.
    val touchScreen = LocalConfiguration.current.touchscreen != Configuration.TOUCHSCREEN_NOTOUCH
    if (touchScreen) {
        LaunchedEffect(listState) {
            snapshotFlow { listState.firstVisibleItemIndex }.collect { currentIndex = it }
        }
    }
    val places = remember(sections, onDemand?.places, onDemand?.parts) {
        sidebarPlaces(sections, onDemand?.places.orEmpty(), onDemand?.parts.orEmpty())
    }
    val placeFocus = remember(places.size) { List(places.size) { FocusRequester() } }
    // The one the sidebar marks: On Demand's while it's open.
    fun currentPlace() = places.indexOfFirst {
        when (it) {
            is SidebarPlace.Channels -> onDemand?.open != true && it.index == currentSection
            is SidebarPlace.Titles -> it.place == onDemand?.place
        }
    }
    // The channel that Right or Select in the sidebar lands on.
    var jumpTarget by remember { mutableIntStateOf(-1) }
    val jumpFocus = remember { FocusRequester() }
    // The guide box in focus, described above the guide.
    // What's highlighted, by identity — channel id, and the guide box's id or null for the channel
    // itself — so the details are looked up in the current rows and follow the guide as it loads
    // (Sep 27: the first channel, highlighted before the guide arrived, kept saying "No guide info").
    var highlighted by remember { mutableStateOf<Pair<String, Long?>?>(null) }
    // The time the guide's highlight is at (the highlighted programme's start, or the guide's left
    // edge if it began earlier), so Up and Down land on what's on then in the next row.
    var guideSecond by remember { mutableLongStateOf(0L) }
    // How to find each row's box for a time, by row.
    val boxAt = remember { HashMap<String, (Long) -> FocusRequester?>() }
    // The one highlight move still waiting on a redraw. A newer press replaces it: left running, Left's
    // move landed after the Up pressed straight after it and pulled the highlight back (Sep 28).
    var pendingFocus by remember { mutableStateOf<Job?>(null) }
    fun focusSoon(move: suspend () -> Unit) {
        pendingFocus?.cancel()
        pendingFocus = scope.launch { move() }
    }

    val rowScroll = remember(listState) { WholeRowScroll(listState) }

    /**
     * Up/Down in the guide: straight to the box in row [target] on at [guideSecond], never via
     * whatever box the focus search finds below (that drifted a programme ahead — Sep 27).
     * False to leave the move to the usual focus search (an event row there).
     */
    fun moveInGuide(target: Int): Boolean {
        // Past the last row, Down goes on to the update bar waiting at the bottom of the guide (Nov 9);
        // Up at the top stays put, as it always did.
        val r = rows.getOrNull(target)
        if (r == null) {
            if (target > 0 && updateReady != null && !touchScreen) updateFocus.requestFocus()
            return true
        }
        if (r.event != null) return false
        focusSoon {
            // Scrolled before the highlight moves: a row just past the edge is already laid out, took
            // the highlight, and stayed off screen when Down was pressed quickly (Sep 28).
            if (rowScroll.jumpTo(target)) withFrameNanos { }
            boxAt[r.key]?.invoke(guideSecond)?.requestFocusWhenReady()
        }
        return true
    }
    // While the highlight is in the sidebar: what's highlighted there (title, line under it).
    var sidebarInfo by remember { mutableStateOf<Pair<String, String>?>(null) }
    val rowsById = remember(rows) { rows.associateBy { it.channel.id } }
    fun openMenu(row: ChannelRow) {
        EventLog.event("channel_menu_opened", "channel" to row.channel.id)
        dialogs.menuFor = row
    }
    // After a change moves or removes the highlighted row (a new number, un-favouriting the Favorites
    // copy), the highlight follows it — to the same row, or else the channel in its own section —
    // instead of wherever the focus system drops it (the sidebar).
    var refocus by remember { mutableStateOf<ChannelRow?>(null) }
    // Reorder mode: the row being moved, by key. Up/Down move it; Select, Back, Left or Right finish.
    var movingKey by remember { mutableStateOf<String?>(null) }
    // Search open, from the sidebar.
    var searching by remember {
        mutableStateOf(start == GuideStart.Search || (start as? GuideStart.Part)?.searching == true || onDemand?.titleFromSearch == true)
    }
    // A title opened from search is over it, until Back.
    val searchShown = searching && onDemand?.titleFromSearch != true
    // Search opened by the remote's search key: start listening straight away.
    var searchByVoice by remember { mutableStateOf(false) }
    // Select on one of On Demand's places: the highlight goes in once there's a poster to take it.
    val onDemandEntry = remember { FocusRequester() }
    var entering by remember { mutableStateOf<Job?>(null) }
    fun openSearch(byVoice: Boolean) {
        entering?.cancel()
        onNewSearch()
        settingsPage = null
        searchByVoice = byVoice
        searching = true
    }
    val toOnDemand = { onOnDemand(searching) }
    fun closeOnDemand() {
        if (onDemand?.open != true) return
        entering?.cancel()
        searching = false
        onDemand.onClose()
    }
    fun jumpTo(row: ChannelRow) {
        closeOnDemand()
        // Straight to the channel in the list, highlighted.
        val index = rows.indexOfFirst { it.key == row.key }
        if (index >= 0) {
            scope.launch {
                jumpTarget = index
                listState.scrollToItem((index - 1).coerceAtLeast(0))
                withFrameNanos { }
                jumpFocus.requestFocusWhenReady()
            }
        } else if (part != null) {
            // In the guide's other part: there, and to it once its rows are in (LaunchedEffect(rows)).
            refocus = row
            parts.firstOrNull { it != part }?.let(onPart)
        }
    }
    // Search and Settings open the info box down over the guide (HeaderPanel); closing puts the
    // highlight back on the sidebar button.
    val searchFocus = remember { FocusRequester() }
    fun closeSearch() {
        searching = false
        scope.launch {
            withFrameNanos { }
            searchFocus.requestFocusWhenReady()
        }
    }
    fun closeSettings() {
        settingsPage = null
        if (fromOnDemand) {
            fromOnDemand = false
            onOnDemand(false)
            return
        }
        scope.launch {
            withFrameNanos { }
            settingsFocus.requestFocusWhenReady()
        }
    }

    /** Closes Settings on a change to the channels, whose loading (or what went wrong) shows here. */
    fun closeForChannels() {
        closeOnDemand()
        fromOnDemand = false
        closeSettings()
    }

    fun closePanel() {
        when {
            searching -> closeSearch()

            lineup != null -> {
                onLineupBack()
                scope.launch {
                    withFrameNanos { }
                    settingsFocus.requestFocusWhenReady()
                }
            }

            else -> closeSettings()
        }
    }

    // A touch screen's Settings and Search buttons: pressed again, they close what they opened (Oct 4).
    fun toggleSettings() {
        if (settingsPage != null || lineup != null) return closePanel()
        searching = false
        fromOnDemand = false
        settingsPage = SettingsPage.MENU
    }

    fun toggleSearch() {
        if (searching) return closeSearch()
        if (lineup != null) onLineupBack()
        closeForChannels()
        openSearch(byVoice = false)
    }

    /** Out of the open box and Reorder: a part or section was picked on the touch bar, and shows. */
    fun showGuide() {
        movingKey = null
        searching = false
        if (lineup != null) onLineupBack()
        if (settingsPage != null) closeForChannels()
    }

    fun pickPart(to: GuidePart) {
        showGuide()
        onPart(to)
    }

    fun pickSection(i: Int) {
        showGuide()
        scope.launch {
            listState.scrollToItem(sections[i].start)
            // A short section at the end can't reach the top, which marked the one before it: marked
            // as picked, once the scroll has had its say, until the list is moved.
            repeat(2) { withFrameNanos { } }
            currentIndex = sections[i].start
        }
    }

    /** What the sidebar says while the highlight is on a section, and jumping the list to it. */
    fun focusSection(i: Int) {
        closeOnDemand()
        val count = sections[i].size
        sidebarInfo = sections[i].title to when (sections[i].kind) {
            // Upcoming events are streams, not channels, and only as far ahead as they're listed.
            SectionKind.UPCOMING_EVENTS ->
                "${if (count == 1) "1 event stream" else "$count event streams"} in the next ${EventSchedule.SHOW_AHEAD.toHours()} hours"

            else -> if (count == 1) "1 channel" else "$count channels"
        }
        // Moving through the sidebar jumps the list; landing on the section already
        // in view (Left from a channel) leaves the list where it is.
        if (i != currentSection) {
            currentIndex = sections[i].start
            scope.launch { listState.scrollToItem(sections[i].start) }
        }
    }

    /** Select in the sidebar: the section's first row, highlighted. */
    fun enterSection(i: Int) {
        closeOnDemand()
        jumpTarget = if (i == currentSection) currentIndex else sections[i].start
        currentIndex = jumpTarget
        scope.launch {
            if (listState.layoutInfo.visibleItemsInfo.none { it.index == jumpTarget }) {
                listState.scrollToItem(jumpTarget)
            }
            withFrameNanos { } // jumpFocus moves to the new target on the next frame
            jumpFocus.requestFocusWhenReady()
        }
    }

    fun showPlace(place: OnDemandPlace) {
        searching = false
        onDemand?.onPlace?.invoke(place)
    }

    /** The highlight is on one of On Demand's places: it shows, unless that would stop the channel in the small picture. */
    fun focusPlace(place: OnDemandPlace) {
        sidebarInfo = place.title to place.description
        if (place == onDemand?.place) return
        entering?.cancel()
        if (!smallPicture) showPlace(place)
    }

    /** Select or Right on it: into its page, or back into the title that's open there. */
    fun enterPlace(place: OnDemandPlace) {
        if (place != onDemand?.place) showPlace(place)
        entering?.cancel()
        entering = scope.launch {
            withFrameNanos { }
            onDemandEntry.requestFocusWhenReady(maxFrames = ENTRY_FRAMES)
        }
    }

    /** Back from On Demand: the guide, where it was. */
    fun leaveOnDemand() {
        closeOnDemand()
        if (rows.isEmpty()) {
            scope.launch { settingsFocus.requestFocusWhenReady() }
        } else {
            enterSection(currentSection)
        }
    }

    /**
     * A row's own keys: Left goes to its section in the sidebar; Down from the last row goes on to
     * the update bar's Update button (Nov 9); the channel itself highlighted says what's on now.
     */
    fun channelRowModifier(index: Int, row: ChannelRow, downToUpdate: Boolean): Modifier = Modifier
        .then(if (index == focusedIndex) Modifier.focusRequester(focused) else Modifier)
        .then(if (index == jumpTarget) Modifier.focusRequester(jumpFocus) else Modifier)
        // The channel itself highlighted: what's on it now, above the guide.
        .onFocusChanged {
            if (it.isFocused) {
                highlighted = row.channel.id to null
                sidebarInfo = null
                onResetGuide()
            }
        }
        // Left from a channel goes to its own section in the sidebar, not the nearest
        // label. (Left inside the guide just moves back through the guide.)
        .onKeyDown(Key.DirectionLeft) { placeFocus.getOrNull(currentPlace())?.requestFocus() }
        // Down from the last row goes on to the update bar's Update button (Nov 9).
        .then(if (downToUpdate) Modifier.onKeyDown(Key.DirectionDown) { updateFocus.requestFocus() } else Modifier)

    /** What the open box holds: the same whether the guide is wide or upright. */
    @Composable
    fun ColumnScope.PanelContent() {
        if (lineup != null) {
            Box(Modifier.weight(1f)) { lineup() }
            return
        }
        if (searching) {
            search(
                searchByVoice,
                { row ->
                    searching = false
                    jumpTo(row)
                },
                // Select held on a result: its pop-up, as in the list (not for live or upcoming events).
                { row ->
                    if (hasMenu(row)) {
                        searching = false
                        jumpTo(row)
                        openMenu(row)
                    }
                },
            )
            return
        }
        SettingsBox(
            settingsPage ?: SettingsPage.MENU,
            onPage = { settingsPage = it },
            sources = sources,
            edits = edits,
            onLineup = {
                settingsPage = null
                onLineup()
            },
            onShareLogin = {
                settingsPage = null
                sources.shareLogin()
            },
            onNewCategory = { dialogs.naming = NewCategory(null) },
            onDemandNote = onDemandNote,
            onAskOnDemand = onAskOnDemand,
            onDemandSections = onDemandSections,
            onChangingChannels = ::closeForChannels,
            onClose = ::closeSettings,
        )
    }

    val panelContent: @Composable ColumnScope.() -> Unit = { PanelContent() }

    /**
     * Up and Down never take the highlight out of the list, except Down to the update bar when one
     * is waiting below it (Nov 9). Held down, the list scrolls faster than rows are built, a press
     * finds no row above and the highlight escaped to the sidebar (Sep 27). Left reaches the sidebar.
     */
    fun FocusProperties.stayInList() {
        onExit = {
            val down = requestedFocusDirection == FocusDirection.Down
            val toUpdate = down && updateReady != null && !touchScreen
            if (requestedFocusDirection == FocusDirection.Up || (down && !toUpdate)) {
                cancelFocusChange()
            }
        }
    }

    /** One row of the list: an event's card, or the channel and its guide. */
    @Composable
    fun GuideRowItem(index: Int, row: ChannelRow) {
        // The last row of the list, with an update waiting below it.
        val downToUpdate = index == rows.lastIndex && updateReady != null && !touchScreen
        val channelModifier = channelRowModifier(index, row, downToUpdate)
        Row(
            Modifier
                .fillMaxWidth()
                .height(GuideRowHeight)
                .onFocusChanged {
                    if (it.hasFocus && currentIndex != index) {
                        currentIndex = index
                        onHighlight(index)
                    }
                }
                // The top of the list: Up stays put. Nothing is above the guide, so holding
                // Up used to carry the highlight on into the sidebar.
                .then(
                    if (index == 0) {
                        Modifier.onPreviewKeyEvent { it.key == Key.DirectionUp }
                    } else {
                        Modifier
                    },
                ),
        ) {
            val card = row.event
            if (card != null) {
                // An event is one thing at one time: a single card across the row, no guide.
                EventRow(
                    row,
                    card,
                    channelModifier.fillMaxSize(),
                    moving = row.key == movingKey,
                    // Live and upcoming events are one-off streams: holding Select does nothing
                    // on them. Event feeds (League Pass) are channels and keep the pop-up.
                    onLongClick = if (hasMenu(row)) {
                        { openMenu(row) }
                    } else {
                        ({})
                    },
                ) { if (movingKey == null) onPlay(index) }
            } else {
                ChannelListRow(
                    row,
                    channelModifier.width(ChannelColumnWidth).fillMaxHeight(),
                    moving = row.key == movingKey,
                    onLongClick = { openMenu(row) },
                ) { if (movingKey == null) onPlay(index) }
                Spacer(Modifier.width(GuideGap))
                GuideStrip(
                    row, window, focusSoon = ::focusSoon,
                    onVertical = { down -> moveInGuide(index + if (down) 1 else -1) },
                    registerBoxAt = { boxAt[row.key] = it },
                    onShowFrom = onShowGuideFrom, onClick = { onPlay(index) },
                    onToChannel = {
                        jumpTarget = index
                        scope.launch {
                            withFrameNanos { }
                            jumpFocus.requestFocusWhenReady()
                        }
                    },
                    onFocusCell = {
                        highlighted = row.channel.id to it.id
                        guideSecond = maxOf(it.id, window.start.epochSecond)
                        sidebarInfo = null
                    },
                )
            }
        }
        if (index == focusedIndex && !initialFocusDone) {
            // Runs once this row is actually on screen, so the request can't miss.
            LaunchedEffect(Unit) {
                val frames = focused.requestFocusWhenReady()
                if (frames < 0) {
                    EventLog.event("list_focus_failed", "index" to index)
                } else {
                    EventLog.event(
                        "channel_list_shown",
                        "index" to index,
                        "focus_frames" to frames,
                    )
                }
                initialFocusDone = true
            }
        }
    }

    /** The scrolling rows, clipped to whole rows: the space above and below them stays empty. */
    @Composable
    fun GuideRows(guideInView: Boolean, pad: Dp) {
        LazyColumn(
            state = listState,
            contentPadding = PaddingValues(vertical = pad),
            verticalArrangement = Arrangement.spacedBy(RowGap),
            modifier = Modifier
                // No accessibility tree for the list's contents: with accessibility services on
                // (Projectivy and the button remapper use one), Compose recomputed every visible
                // row's accessibility nodes on each scroll frame (Sep 28: frame median 35 -> 25 ms).
                // Those services work from key presses, not screen contents.
                .clearAndSetSemantics { }
                // Whole rows only: the rows next to them that reach into the space above and
                // below aren't drawn there (with the small picture up that space is ~10 dp).
                .drawWithContent {
                    val edge = pad.toPx()
                    clipRect(
                        top = edge,
                        bottom = size.height - edge,
                    ) { this@drawWithContent.drawContent() }
                    if (window.showsNow && edge > 0f && guideInView) drawRowEdges(edge, listState, rows, window)
                }
                // Up and Down never take the highlight out of the list (stayInList).
                .focusProperties { stayInList() }
                .focusGroup()
                // Reorder with the remote (the kit's move mode): Up and Down move the row.
                .moveKeys(
                    movingKey != null,
                    onMove = { down -> movingKey?.let { edits.moveChannel(it, down) } },
                    onDone = { movingKey = null },
                ),
        ) {
            itemsIndexed(rows, key = { _, row -> row.key }) { index, row ->
                GuideRowItem(index, row)
            }
        }
    }

    /** The list's area: whole rows with even space above and below on a TV; a touch screen scrolls freely. */
    @Composable
    fun ColumnScope.GuideListArea(guideInView: Boolean) {
        BoxWithConstraints(
            Modifier.weight(1f).fillMaxWidth().then(
                if (touchScreen) {
                    Modifier.guideSwipe(
                        window,
                        ChannelColumnWidth + GuideGap,
                        onShowGuideFrom,
                    )
                } else {
                    Modifier
                },
            ),
        ) {
            val slots = ((maxHeight + RowGap) / (GuideRowHeight + RowGap)).toInt().coerceAtLeast(1)
            // Whole rows with even space above and below, on a TV; a touch screen scrolls freely.
            val pad = if (touchScreen) {
                0.dp
            } else {
                (maxHeight - (GuideRowHeight + RowGap) * slots + RowGap) / 2
            }
            // The list's height changed (the small picture came or went, and the box above with it):
            // back onto whole rows, with the highlighted one still in view.
            LaunchedEffect(slots, pad) {
                if (listState.layoutInfo.totalItemsCount == 0) return@LaunchedEffect
                val first =
                    listState.firstVisibleItemIndex +
                        if (listState.firstVisibleItemScrollOffset > 0) 1 else 0
                listState.scrollToItem(
                    first.coerceIn(
                        (currentIndex - slots + 1).coerceAtLeast(0),
                        currentIndex.coerceAtLeast(0),
                    ),
                )
            }
            CompositionLocalProvider(LocalBringIntoViewSpec provides rowScroll) {
                GuideRows(guideInView, pad)
            }
        }
    }

    /** The info box: what's highlighted (or the row being moved), or the highlighted guide box. */
    @Composable
    fun GuideInfoDetails(height: Dp) {
        // Its own recomposition scope: what's highlighted changes on every press, and read here
        // directly it recomposed the whole screen — sidebar, list and every visible row — each
        // time (Sep 28: most of a scroll frame's cost).
        RecomposeScope {
            val moving = movingKey?.let { key -> rows.firstOrNull { it.key == key } }
            val info = moving?.let {
                "Moving ${it.title}" to "Up and Down move it · Select or Back when it's in place"
            } ?: sidebarInfo
            val focusedCell = highlighted?.let { (channelId, cellId) ->
                rowsById[channelId]?.let { row ->
                    if (cellId == null) row.details else row.guide.firstOrNull { it.id == cellId } ?: row.details
                }
            }
            if (info != null) {
                GuideDetails(GuideCell(0, info.first, null, info.second), null, height)
            } else {
                GuideDetails(focusedCell, highlighted?.first?.let(rowsById::get)?.channel, height)
            }
        }
    }

    /** A touch screen's bar: Settings and Search, then the sections. */
    @Composable
    fun TouchBarBand() {
        Box(Modifier.onSizeChanged { touchBarHeight = it.height }) {
            GuideTouchBar(
                parts,
                part,
                sections,
                currentSection,
                onPart = ::pickPart,
                onSettings = ::toggleSettings,
                onSearch = ::toggleSearch,
                onSection = ::pickSection,
                onOnDemand = toOnDemand,
                updateReady = updateReady,
                onUpdate = onUpdate,
            )
        }
    }

    /** Above the guide: the touch bar (or the highlighted box's details), and the small picture's space. */
    @Composable
    fun GuideHeaderBand() {
        // The details, and beside them the small picture when a channel's on: the box grows to
        // the picture's height, so the details get more lines and the picture a proper size.
        val detailsHeight = if (smallPicture) MiniPlayerHeight else DetailsHeight
        // On a touch screen (the app on a phone, Oct 1) nothing is highlighted while the list is
        // swiped, so the box stood empty over a third of a short screen: none there.
        // On a touch screen, the bar of Settings, Search and the sections in its place, at the
        // bottom of the picture's height when a channel's on.
        Row(Modifier.fillMaxWidth().padding(end = HeaderEnd)) {
            Box(
                Modifier.weight(1f).then(
                    if (touchScreen && smallPicture) {
                        Modifier.height(MiniPlayerHeight)
                    } else {
                        Modifier
                    },
                ),
                contentAlignment = Alignment.BottomStart,
            ) {
                if (touchScreen) TouchBarBand()
                if (!touchScreen) GuideInfoDetails(detailsHeight)
            }
            // Clear for the picture, which is under this screen (MainActivity).
            if (smallPicture) {
                Spacer(Modifier.width(MiniPlayerGap + MiniPlayerWidth).height(MiniPlayerHeight))
            }
        }
    }

    /** The box Settings, Search or Lineup open in: the guide dimmed behind it (on a TV). */
    @Composable
    fun BoxScope.PanelOverlay() {
        // Taps outside the open box close it rather than reach the guide under it.
        val belowBar = if (touchScreen) {
            with(LocalDensity.current) { touchBarHeight.toDp() }
        } else {
            0.dp
        }
        Box(
            Modifier.matchParentSize().padding(top = belowBar)
                // On a TV the guide is hidden behind the open box: its edge showed beside it (Oct 28).
                .then(if (touchScreen) Modifier else Modifier.background(Color.Black))
                .pointerInput(Unit) { detectTapGestures { closePanel() } },
        )
        // On a TV, down to the sidebar's bottom, so the two end level (Oct 28); a
        // phone's box stops where what's in it does.
        val height = if (touchScreen) Modifier else Modifier.fillMaxHeight()
        Row(Modifier.fillMaxWidth().then(height).padding(top = belowBar, end = HeaderEnd)) {
            HeaderPanel(
                Modifier.weight(1f).then(height),
                onClose = ::closePanel,
            ) {
                panelContent()
                // The highlight stays in the box, so the sidebar's Update row can't be
                // reached from in here: the bar is at the box's bottom (Nov 9).
                if (!touchScreen && updateReady != null) UpdateBar(updateReady, onUpdate)
            }
            // The small picture stays clear, beside it.
            if (smallPicture) Spacer(Modifier.width(MiniPlayerGap + MiniPlayerWidth))
        }
    }

    /** The guide's column: what's highlighted, the time marks, and the rows. */
    @Composable
    fun GuideColumn(modifier: Modifier) {
        Column(modifier.fillMaxSize()) {
            GuideHeaderBand()
            Spacer(Modifier.height(8.dp))
            // Time marks only mean something beside a guide, not beside event cards (Favorites can hold both).
            val guideInView = sections.getOrNull(currentSection)
                ?.let { section -> (section.start until section.end).any { rows.getOrNull(it)?.event == null } }
                ?: true
            GuideTimes(window, visible = guideInView)
            // Whole rows only, the same space above and below them (see WholeRowScroll).
            GuideListArea(guideInView)
            // A downloaded update along the bottom of the guide (Nov 9): a row in the
            // sidebar alone was easy to miss, and the box Settings opens covers this one
            // (that box has one of its own at its bottom).
            if (!touchScreen && updateReady != null) {
                UpdateBar(updateReady, onUpdate, Modifier.padding(top = 8.dp), updateFocus)
            }
        }
    }

    /** Beside the sidebar: the guide or On Demand, and the open box over either. */
    @Composable
    fun RowScope.BesideSidebar() {
        // The guide runs to the screen's right edge, and on a touch screen to the bottom edge, rows
        // passing under it as they scroll (Oct 3); the boxes above keep their margin.
        val margins = Modifier.padding(top = 24.dp, bottom = if (touchScreen) 0.dp else 24.dp)
        Box(Modifier.weight(1f).fillMaxHeight()) {
            if (onDemand?.open == true) {
                // Up to the screen's edges: its pictures and rows pass under them.
                onDemand.pane(onDemandEntry, placeFocus[currentPlace()], ::leaveOnDemand)
            } else {
                GuideColumn(margins)
            }
            if (settingsPage != null || searchShown || lineup != null) {
                Box(Modifier.matchParentSize().then(if (touchScreen) Modifier else Modifier.background(Color.Black)).then(margins)) {
                    PanelOverlay()
                }
            }
        }
    }

    /** Settings and Search pinned on top, then the sections; Left goes back to the list. */
    @Composable
    fun ChannelSidebar() {
        Box(Modifier.width(SidebarWidth).fillMaxHeight().padding(vertical = 24.dp)) {
            SectionSidebar(
                actions = listOf(
                    RailAction("Settings", "Lineup, your channel sources, categories and more", {
                        searching = false
                        settingsPage = SettingsPage.MENU
                    }, settingsFocus),
                    RailAction("Search", "Find a channel, show or event by name, or say it", { openSearch(byVoice = false) }, searchFocus),
                ) + listOfNotNull(
                    updateReady?.let {
                        RailAction(
                            "Update",
                            "TV $it is ready: select to install it",
                            onUpdate,
                            highlight = true,
                        )
                    },
                ),
                places = places,
                current = currentPlace(),
                focusRequesters = placeFocus,
                onFocusAction = {
                    entering?.cancel()
                    sidebarInfo = it.label to it.description
                },
                onFocusItem = { i ->
                    when (val to = places[i]) {
                        is SidebarPlace.Channels -> focusSection(to.index)
                        is SidebarPlace.Titles -> focusPlace(to.place)
                    }
                },
                onEnterItem = { i ->
                    when (val to = places[i]) {
                        is SidebarPlace.Channels -> enterSection(to.index)
                        is SidebarPlace.Titles -> enterPlace(to.place)
                    }
                },
            )
        }
        Spacer(Modifier.width(12.dp))
    }

    /** Sidebar at the far left edge; the rest of the screen is the guide. */
    @Composable
    fun WideGuide() {
        // No background of its own: the black is MainActivity's, with the video window under it.
        Column(Modifier.fillMaxSize().padding(start = 16.dp)) {
            if (rows.isEmpty() && onDemand?.open != true) {
                Spacer(Modifier.height(48.dp))
                Text(emptyMessage, color = Dim)
                LaunchedEffect(Unit) { settingsFocus.requestFocusWhenReady() }
                Spacer(Modifier.height(16.dp))
            }
            Row(Modifier.weight(1f)) {
                // A touch screen has no sidebar (Oct 3): the bar above the guide instead
                // (TouchBar), and the guide reaches to the left edge.
                if (!touchScreen) ChannelSidebar()
                BesideSidebar()
            }
        }
    }

    /** The list screen itself: the guide (or the upright list), the notices, and the reorder bar. */
    @Composable
    fun GuideBody() {
        Box(
            Modifier.fillMaxSize().onPreviewKeyEvent { event ->
                // The remote's search key, if it reaches the app (many send it to the Assistant instead).
                if (event.key == Key.Search && event.type == KeyEventType.KeyUp && !searchShown) {
                    openSearch(byVoice = true)
                    true
                } else {
                    event.key == Key.Search
                }
            },
        ) {
            if (LocalUpright.current) {
                UprightGuide(
                    rows, listState, smallPicture,
                    touchBar = { TouchBarBand() },
                    panelOpen = settingsPage != null || searchShown || lineup != null,
                    panelContent = panelContent,
                    onClosePanel = ::closePanel,
                    onPlay = { if (movingKey == null) onPlay(it) },
                    onMenu = ::openMenu,
                    window = window,
                    onShowGuideFrom = onShowGuideFrom,
                    movingKey = movingKey,
                    emptyMessage = emptyMessage,
                )
            } else {
                WideGuide()
            }
            // Reorder on a touch screen, which has no Up and Down keys (Oct 3): buttons along the bottom.
            if (touchScreen) {
                movingKey?.let { key ->
                    TouchMoveBar(
                        rows.firstOrNull { it.key == key }?.title.orEmpty(),
                        onMove = { down -> edits.moveChannel(key, down) },
                        onDone = { movingKey = null },
                    )
                }
            }
            // The latest notice, along the bottom; the view model's Notices clears it after a few seconds.
            NoticeBar(notice, Modifier.align(Alignment.BottomCenter))
        }
    }

    ChannelDialogs(
        dialogs,
        edits,
        smallPicture,
        touchScreen,
        onReorder = { movingKey = it.key },
        onNotice = onNotice,
        onBackOn = { refocus = it },
    )
    val shareCode by sources.shareCode.collectAsStateWithLifecycle()
    shareCode?.let { LoginShareDialog(it, smallPicture, sources::closeLoginShare) }
    // Back on the guide with the small picture up closes it; Back again leaves as before.
    BackSteps(
        (movingKey != null) to { movingKey = null },
        smallPicture to onCloseSmallPicture,
    )
    LaunchedEffect(rows) {
        // A row being moved stays in view as it goes. After the list has laid itself out: it keeps its
        // top row in place, so moving that one down takes the rows above it off the screen.
        movingKey?.let { key ->
            withFrameNanos { }
            val index = rows.indexOfFirst { it.key == key }
            if (index >= 0) rowScroll.jumpTo(index)
        }
        val target = refocus ?: return@LaunchedEffect
        refocus = null
        val index = rows.indexOfFirst { it.key == target.key }.takeIf { it >= 0 }
            ?: rows.indexOfFirst { it.channel.id == target.channel.id }.takeIf { it >= 0 }
            // Gone from the list (hidden): the row that took its place, or the highlight falls to the sidebar.
            ?: currentIndex.coerceAtMost(rows.lastIndex).takeIf { it >= 0 }
            ?: return@LaunchedEffect
        jumpTarget = index
        listState.scrollToItem((index - 1).coerceAtLeast(0))
        // Let the list redraw first: until then jumpFocus is still on the row that was at the old
        // target, and focusing it would highlight the wrong channel (Sep 27: a renumbered channel's
        // highlight landed on the channel it swapped with).
        withFrameNanos { }
        jumpFocus.requestFocusWhenReady()
    }

    GuideBody()
}

/** On Demand beside a TV's sidebar, in the guide's place. */
class GuideOnDemand(
    /** All its places, and where it comes amongst the guide's parts, as arranged on this device. */
    val places: List<OnDemandPlace>,
    val parts: List<ListPart>,
    /** The place that's open, if one is. */
    val place: OnDemandPlace?,
    /** What's open is a title found by the guide's search, which is still open behind it. */
    val titleFromSearch: Boolean,
    val onPlace: (OnDemandPlace) -> Unit,
    val onClose: () -> Unit,
    /** Its page: what puts the highlight in it, where Left goes, and what Back from it does. */
    val pane: @Composable (entry: FocusRequester, sidebar: FocusRequester, onLeave: () -> Unit) -> Unit,
) {
    val open: Boolean get() = place != null
}

/** Live and upcoming events are one-off streams: holding Select does nothing on them. Feeds keep the pop-up. */
private fun hasMenu(row: ChannelRow): Boolean = row.event == null || row.event.badgeKind == BadgeKind.FEED

/** How long Select on one of On Demand's places waits for its first posters: about ten seconds. */
private const val ENTRY_FRAMES = 600

/** Runs [content] in a recomposition scope of its own, so state it reads recomposes only it. */
@Composable
private fun RecomposeScope(content: @Composable () -> Unit) = content()
