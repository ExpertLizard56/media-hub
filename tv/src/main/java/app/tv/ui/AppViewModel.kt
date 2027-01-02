package app.tv.ui

import android.app.Application
import android.os.SystemClock
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import app.hub.diagnostics.EventLog
import app.hub.lifecycle.AppUpkeep
import app.hub.net.NetworkWatch
import app.hub.ui.Notices
import app.tv.TvApp
import app.tv.model.Channel
import app.tv.model.GUIDE_HOURS
import app.tv.player.LivePlayer
import app.tv.player.PlayerStatus
import app.tv.repository.ChannelNumbering
import app.tv.repository.ChannelRepository
import app.tv.repository.Section
import app.tv.repository.SectionKind
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.time.Duration
import java.time.Instant
import kotlin.math.abs

/**
 * The TV app's one view model: the list and its rows, the guide, playback and the update check, all
 * over the one screen's state. Settings' jobs are classes of their own, held here: [sources],
 * [lineup] and [edits].
 */
class AppViewModel(app: Application) : AndroidViewModel(app) {
    private val container = (app as TvApp).container
    private val repository = container.channelRepository
    private val upkeep = AppUpkeep(viewModelScope, container.updater, container.diagnostics)
    private val listPositionStore = container.listPositionStore

    val player = LivePlayer(app, container.http)

    private val _state = MutableStateFlow(UiState())
    val state: StateFlow<UiState> = _state.asStateFlow()

    /** Settings, Sources; Settings, Lineup; and changes to the channels listed. */
    val sources = SourceSettings(app, container, viewModelScope, ::showNotice, ::load)
    val lineup = LineupEditor(repository, ::showChannelList)
    val edits = ChannelEdits(repository, { _state.value }, ::relist, ::showNotice)

    // When the network comes up (app.hub.net.NetworkWatch): the hub's route again, then whatever
    // failed without it, at once rather than when its retry comes round: a source, a channel, the
    // update check.
    private val stopWatching = NetworkWatch.onUp {
        container.hub.forget()
        viewModelScope.launch {
            val state = _state.value
            if (state.screen == Screen.Channels && retryJob?.isActive == true) {
                retryJob?.cancel()
                load()
            }
            if (state.screen == Screen.Playing && player.status.value is PlayerStatus.Failed) play(state.currentIndex)
            upkeep.networkUp()
        }
    }

    init {
        // Keep "what's on" current while the list is on screen.
        viewModelScope.launch {
            while (true) {
                delay(GUIDE_TICK_MS)
                refreshGuide()
            }
        }
        // Update checks and the event log's uploads, on the schedule every app shares (app.hub.lifecycle).
        // On a developer device an update can go in while watching: the list is saved first, as on leaving.
        upkeep.start(beforeInstall = { saveCache()?.join() })
        // A downloaded update shows as an Update button (the sidebar's top, or the touch bar's) until
        // it's chosen, as the Music app does (Oct 11): nothing opens or installs over
        // what's on screen. One that needs no one still installs quietly when the app is left.
        viewModelScope.launch {
            upkeep.updateReady.collect { version -> _state.update { it.copy(updateReady = version) } }
        }
        load()
    }

    /** When channels were last fetched from the provider; its event slots are renamed through the day. */
    private var loadedAt = 0L

    /** [quietly]: a retry on its own, which leaves the empty guide (and Settings open over it) up meanwhile. */
    private fun load(quietly: Boolean = false) {
        loadedAt = SystemClock.elapsedRealtime()
        // Nothing to ask (a new device, or everything removed): an empty guide that says where to add things.
        if (!sources.any()) {
            repository.forgetChannels()
            _state.update {
                it.withList(emptyList(), emptyList())
                    .copy(screen = Screen.Channels, noSources = true, loadProblem = null)
            }
            return
        }
        if (!quietly || _state.value.loadProblem == null) showSavedList()
        viewModelScope.launch {
            val result = repository.loadChannels()
            val failure = result.failures.values.firstOrNull()
            val loadedAnything = repository.groups().isNotEmpty()
            val onList = _state.value.screen == Screen.Channels && _state.value.channels.isNotEmpty()
            if (!loadedAnything && onList) {
                // Keep the saved list rather than swap it for an error; say what went wrong.
                showNotice(failure?.let { "Couldn't refresh the channel list: $it" } ?: "No live channels came back")
                return@launch
            }
            showResult(result, loadedAnything, failure)
            lineup.channelsLoaded()
            refreshGuide()
            // A source didn't answer (its saved channels stood in): asked again shortly.
            if (result.failures.isNotEmpty()) retryLoadSoon()
            // Nothing saved stood in (a new phone's first load got the provider's HTTP 500, Oct 1):
            // its channels are simply missing, so say which, once while it stays down. It was said
            // on every retry, 2 minutes apart, for a lapsed login (Oct 25).
            showMissingSources(result.missing)
        }
    }

    /**
     * Shows something at once: the list already on screen, or else the one saved last time; the
     * provider's answer (~1.5 s) replaces it. Only a first run with nothing saved shows Loading.
     */
    private fun showSavedList() {
        val showing = _state.value.screen == Screen.Channels && _state.value.channels.isNotEmpty()
        val cached = if (!showing &&
            !repository.isLoaded
        ) {
            repository.cachedListing()?.takeIf { it.channels.isNotEmpty() }
        } else {
            null
        }
        when {
            showing -> {}

            cached != null -> {
                _state.update {
                    val withRows = it.withList(cached.channels, cached.sections)
                    withRows.copy(screen = Screen.Channels, currentIndex = savedIndex(withRows.rows))
                }
                // The saved guide runs out a few hours after it was saved: opened the next day, every
                // row said "No guide info" until the provider answered, which an expired one takes 10 s
                // to fail to do (Oct 12). The guide is asked for at once instead, source by source.
                viewModelScope.launch { if (repository.refreshGuides(cached.channels)) redrawRows() }
            }

            else -> _state.update { it.copy(screen = Screen.Loading) }
        }
    }

    /** The provider's answer on screen: the new list, or an empty guide that says what went wrong. */
    private fun showResult(result: ChannelRepository.LoadResult, loadedAnything: Boolean, failure: String?) {
        _state.update {
            when {
                !loadedAnything -> it.withList(emptyList(), emptyList()).copy(
                    screen = Screen.Channels,
                    noSources = false,
                    loadProblem = failure ?: "No live channels came back.",
                )

                // Replacing the saved list: stay on the channel that was highlighted, and on
                // whatever screen was open (a cached channel may already be playing).
                else -> {
                    val current = it.channels.getOrNull(it.currentIndex)?.id
                    // May be empty if every category is hidden; the list screen points to Lineup then.
                    val withRows = it.withList(result.listing.channels, result.listing.sections)
                    val index = if (it.screen == Screen.Channels || it.screen == Screen.Playing) {
                        result.listing.channels.indexOfFirst { c -> c.id == current }.coerceAtLeast(0)
                    } else {
                        savedIndex(withRows.rows)
                    }
                    val screen = if (it.screen == Screen.Playing) it.screen else Screen.Channels
                    withRows.copy(screen = screen, currentIndex = index, noSources = false, loadProblem = null)
                }
            }
        }
    }

    /** Sources with nothing saved to stand in, each said once while it stays down. */
    private fun showMissingSources(missing: Map<String, String>) {
        val newlyMissing = missing.filterKeys { it !in toldMissing }
        toldMissing.retainAll(missing.keys)
        toldMissing += newlyMissing.keys
        if (newlyMissing.isEmpty()) return
        showNotice(
            "${newlyMissing.values.joinToString(
                " and ",
            )} didn't answer. It's asked again every few minutes; change it in Settings.",
        )
    }

    private var retryJob: Job? = null

    /** Sources already said to be missing, while they stay so. */
    private val toldMissing = HashSet<String>()

    private fun retryLoadSoon() {
        if (retryJob?.isActive == true) return
        retryJob = viewModelScope.launch {
            delay(RETRY_FAILED_SOURCE_MS)
            EventLog.event("source_retry")
            // Let go first: the load may ask for the next retry.
            retryJob = null
            load(quietly = true)
        }
    }

    /**
     * The row highlighted in the channel list, by key. Kept here, not in the UI state: it changes on
     * every press, and the list keeps its own highlight. Saved when the app is left, so it opens
     * on the same row next time.
     */
    private var highlightedKey: String? = null

    fun onHighlight(index: Int) {
        _state.value.rows.getOrNull(index)?.let { highlightedKey = it.key }
    }

    /** Where the list opens: the row highlighted when the app was last left, if it's still listed. */
    private fun savedIndex(rows: List<ChannelRow>): Int {
        val key = listPositionStore.load() ?: return 0
        return rows.indexOfFirst { it.key == key }.takeIf { it >= 0 }
            // Un-favourited since: the channel in its own section.
            ?: rows.indexOfFirst { it.channel.id == key.removePrefix("fav:") }.coerceAtLeast(0)
    }

    /** [channels] with their rows drawn as of now, and the guide window moved on to now. */
    private fun UiState.withList(channels: List<Channel>, sections: List<Section>): UiState =
        withRows(channels, sections, buildRows(channels, sections))

    private fun buildRows(channels: List<Channel>, sections: List<Section>): List<ChannelRow> {
        val t0 = SystemClock.elapsedRealtime()
        return channelRows(
            channels,
            sections,
            repository::nowPlaying,
            repository::nextUp,
            repository::programmes,
            repository::isFavorite,
        )
            // Only when slow, so the log shows if it creeps back up (Sep 28: 2.3 s, on the main thread).
            .also {
                val ms = SystemClock.elapsedRealtime() - t0
                if (ms > 300) {
                    EventLog.event(
                        "rows_built_slow",
                        "rows" to it.size,
                        "ms" to ms,
                    )
                }
            }
    }

    private fun UiState.withRows(channels: List<Channel>, sections: List<Section>, rows: List<ChannelRow>) = copy(
        channels = channels,
        sections = sections,
        rows = rows,
        window = GuideWindow.at(Instant.now()).shifted(guideShift),
    )

    /**
     * Redraws the rows (new guide listings, or the time moving on) with the building done off the
     * main thread: ~0.2 s of work for a few hundred channels that, done on it, held up key presses.
     * Skipped if the list itself changed meanwhile.
     */
    private suspend fun redrawRows() {
        val before = _state.value
        val rows = withContext(Dispatchers.Default) { buildRows(before.channels, before.sections) }
        _state.update {
            if (it.channels === before.channels && it.sections == before.sections) {
                it.withRows(
                    it.channels,
                    it.sections,
                    rows,
                )
            } else {
                it
            }
        }
    }

    private var guideJob: Job? = null

    /**
     * Fetches guide listings for the networks on the list that need them (never asked, or running
     * short of a day ahead; see ChannelRepository.refreshGuides) and redraws the rows. Cheap enough
     * to run every minute: most minutes nothing needs fetching and it's just the redraw.
     */
    private fun refreshGuide() {
        // One refresh at a time: start-up asked twice at once and fetched every guide twice (Sep 28).
        if (guideJob?.isActive == true) return
        // The saved list isn't the repository's yet: wait for the provider's (its load starts one).
        if (!repository.isLoaded) return
        guideJob = viewModelScope.launch {
            if (_state.value.screen != Screen.Channels) return@launch
            refreshGuidesAround(_state.value)
            if (_state.value.screen != Screen.Channels) return@launch
            // Re-sort only if the guide moved something between sections; otherwise just redraw text.
            val fresh = repository.listing()
            if (fresh.sections != _state.value.sections ||
                fresh.channels.map { it.id } != _state.value.channels.map { it.id }
            ) {
                relist()
            } else {
                redrawRows()
            }
            if (SystemClock.elapsedRealtime() - cacheSavedAt > CACHE_SAVE_EVERY_MS) saveCache()
        }
    }

    /** Fetches [state]'s channels' guides in batches, nearest the highlighted channel first, redrawing after each. */
    private suspend fun refreshGuidesAround(state: UiState) {
        val wanted = wantedGuides(state)
        // The first batch is what's on screen; the rest go in bigger ones, since each batch waits
        // for its slowest request before the next starts.
        val batches = listOf(wanted.take(GUIDE_FIRST_BATCH)) + wanted.drop(GUIDE_FIRST_BATCH).chunked(GUIDE_BATCH)
        for ((i, batch) in batches.withIndex()) {
            if (batch.isEmpty()) continue
            val changed = repository.refreshGuides(batch)
            if (_state.value.screen != Screen.Channels) return
            // Redraw between batches (the last one is handled by the caller, with the re-sort check).
            if (changed && i < batches.lastIndex) redrawRows()
        }
    }

    /**
     * The channels whose guide to fetch, nearest the highlighted one first: the networks, plus
     * event feeds that have a guide id — a feed whose guide starts listing real programmes (a game
     * on League Pass) moves back up among the networks.
     */
    private fun wantedGuides(state: UiState): List<Channel> {
        val listing = ChannelRepository.Listing(state.channels, state.sections)
        val feeds = state.sections.filter { it.kind == SectionKind.EVENT_FEEDS }
            .flatMap { state.channels.subList(it.start, it.end) }.filter { !it.guideId.isNullOrBlank() }
        // Nearest the highlighted channel first: fetched all at once, the guide stayed empty for
        // ~5 s after start-up (Sep 28) until every channel was in.
        val position = HashMap<String, Int>(state.channels.size)
        state.channels.forEachIndexed { i, c -> position.putIfAbsent(c.id, i) }
        val around = state.channels.getOrNull(state.currentIndex)?.let { position[it.id] } ?: 0
        return (listing.networks + feeds).distinctBy { it.id }
            .sortedBy { abs((position[it.id] ?: 0) - around) }
    }

    private var cacheSavedAt = 0L

    /** Saves the list and guide as shown, for the next start-up to show at once. */
    private fun saveCache(): Job? {
        if (!repository.isLoaded) return null
        cacheSavedAt = SystemClock.elapsedRealtime()
        val state = _state.value
        val listing = ChannelRepository.Listing(state.channels, state.sections)
        return viewModelScope.launch(Dispatchers.IO) { repository.saveCache(listing) }
    }

    /**
     * Shows the channel list, re-checked against the clock so events that finished while you
     * were elsewhere drop off. Keeps the current channel highlighted if it is still listed.
     */
    private fun showChannelList() {
        _state.update { it.copy(screen = Screen.Channels) }
        relist()
        refreshGuide()
    }

    /** Rebuilds the list from the repository (clock, selection, guide), keeping the current channel. */
    private fun relist() {
        if (!repository.isLoaded) return
        val current = _state.value.channels.getOrNull(_state.value.currentIndex)?.id
        val listing = repository.listing()
        // A favourite is listed twice; stay on the copy that was current if it's still there.
        val index = _state.value.currentIndex.takeIf { listing.channels.getOrNull(it)?.id == current }
            ?: listing.channels.indexOfFirst { it.id == current }.coerceAtLeast(0)
        _state.update {
            it.withList(listing.channels, listing.sections).copy(currentIndex = index)
        }
    }

    /**
     * Scrolls the guide so it starts at [start], redrawing the rows for that stretch. Where to, not
     * how far: presses that arrive before the guide has redrawn ask for the same place again rather
     * than piling up (Sep 27: rapid Rights scrolled past the end, the highlighted programme left the
     * screen, and the highlight fell to the sidebar). Never earlier than the guide at rest (now), at most a day on.
     */
    fun showGuideFrom(start: Instant) {
        val base = GuideWindow.at(Instant.now()).start
        val shift = Duration.between(base, start).toMinutes().toInt().coerceIn(0, MAX_GUIDE_SHIFT)
        // Only the window moves: each row places its own boxes in it.
        if (shift != _state.value.guideShift) {
            _state.update {
                it.copy(
                    guideShift = shift,
                    window = GuideWindow.at(Instant.now()).shifted(shift),
                )
            }
        }
    }

    /** Back to now, when the highlight leaves the guide. */
    fun resetGuide() {
        if (_state.value.guideShift != 0) {
            _state.update {
                it.copy(
                    guideShift = 0,
                    window = GuideWindow.at(Instant.now()),
                )
            }
        }
    }

    /** Short messages along the bottom of the list ("… swapped with …"), each for a few seconds. */
    val notices = Notices(viewModelScope, NOTICE_MS)

    /** The newest replaces the one showing: TV's come in runs (a Reorder press each), and only the latest matters. */
    fun showNotice(text: String) = notices.show(text, replace = true)

    fun play(index: Int) {
        val channels = _state.value.channels
        if (index !in channels.indices) return
        // Already on in the small picture: back to full screen as it is, not tuned again.
        val already = player.playing.value?.id == channels[index].id && player.status.value !is PlayerStatus.Failed
        _state.update { it.copy(screen = Screen.Playing, currentIndex = index) }
        if (already) {
            EventLog.event(
                "player_full_screen",
                "channel" to channels[index].id,
            )
        } else {
            player.play(channels[index])
        }
        highlightedKey = _state.value.rows.getOrNull(index)?.key
    }

    /**
     * A channel asked for when the app is opened (scripts/smoke.sh:
     * `am start -n app.tv/.ui.MainActivity --es play 3.1`): the one with that number, else the first
     * whose name has it in, once the list is up. Logged as `play_requested`, with `channel=null` if none.
     */
    fun playRequested(query: String) {
        viewModelScope.launch {
            val state = withTimeoutOrNull(
                120_000,
            ) { _state.first { it.screen != Screen.Loading && it.channels.isNotEmpty() } }
            val channels = state?.channels.orEmpty()
            // A number: "3.1" the station shown as 3.1, "3" the channel numbered 3 (the antenna's 3.1
            // sorts after it) — byNumber in repository/ChannelNumbering.kt keeps that order.
            val match = ChannelNumbering.byNumber(channels, query)
            val index = match?.let { m -> channels.indexOfFirst { it.id == m.id } }?.takeIf { it >= 0 }
                ?: channels.indexOfFirst { it.name.contains(query, ignoreCase = true) }
            EventLog.event(
                "play_requested",
                "query" to query,
                "channel" to channels.getOrNull(index)?.id,
                "name" to channels.getOrNull(index)?.name,
            )
            if (index >= 0) play(index)
        }
    }

    /** Channel up/down while watching. Wraps around the list. */
    fun zap(delta: Int) {
        val state = _state.value
        if (state.channels.isEmpty()) return
        val next = Math.floorMod(state.currentIndex + delta, state.channels.size)
        EventLog.event("zap", "direction" to if (delta > 0) "up" else "down")
        play(next)
    }

    /** A phone turned sideways with a channel on: that channel full screen, as it is. */
    fun showPlayingFullScreen() {
        val playing = player.playing.value ?: return
        val index = _state.value.channels.indexOfFirst { it.id == playing.id }
        if (index >= 0) play(index)
    }

    /** Back while watching: to the guide, the channel carrying on in the small picture (MiniPlayer). */
    fun closePlayer() {
        player.playing.value?.let { EventLog.event("player_small", "channel" to it.id) }
        showChannelList()
    }

    /** Back on the guide while the small picture is up: it goes, and the channel stops. */
    fun stopSmallPicture() {
        player.stop()
    }

    /** The Update button: installs, or first opens the "install apps" setting it needs. */
    fun installUpdate() = upkeep.installUpdate(
        onNeedsPermission = { showNotice("Turn on TV in the list that opens, press Back, then choose Update again") },
        onInstalling = { showNotice("Updating TV to $it") },
    )

    /** A source failed and its retry was waiting when the app was left: asked again on return. */
    private var retryOnReturn = false

    /** App left the foreground (Home pressed, box asleep): stop the stream so it isn't held open. */
    fun onBackground() {
        // No retries while away: a phone cuts an app off the network in the background, so each one
        // failed every source and left the list without its guide (Oct 12, a lapsed provider retried
        // every 2 minutes all evening). The source is asked again when the app comes back.
        retryOnReturn = retryOnReturn || retryJob?.isActive == true
        retryJob?.cancel()
        highlightedKey?.let(listPositionStore::save)
        val cacheSaved = saveCache()
        // Full screen or small, the stream isn't held open while the app's away.
        player.stop()
        // Leaving with Home skips Done/Back; log the selection anyway so changes are traceable.
        if (lineup.open.value != null) repository.logSelection()
        // The log goes to the hub, then a waiting update installs if Android lets it happen unasked:
        // after the list is saved, since the update closes the app.
        upkeep.onBackground(beforeInstall = { cacheSaved?.join() })
    }

    fun onForeground() {
        upkeep.onForeground()
        val state = _state.value
        when {
            state.screen == Screen.Playing -> play(state.currentIndex)

            state.screen == Screen.Channels && SystemClock.elapsedRealtime() - loadedAt > RELOAD_AFTER_MS -> load()

            // A source that failed is asked again now rather than when the retry comes round.
            state.screen == Screen.Channels && (retryOnReturn || retryJob?.isActive == true) -> {
                retryOnReturn = false
                retryJob?.cancel()
                load()
            }

            state.screen == Screen.Channels -> showChannelList()
        }
    }

    override fun onCleared() {
        stopWatching()
        player.release()
    }
}

/** A source that failed is asked again after this long (its saved channels show meanwhile). */
private const val RETRY_FAILED_SOURCE_MS = 2 * 60_000L

/** The list is fetched again when the app comes back after this long: event slots are renamed through the day. */
private const val RELOAD_AFTER_MS = 60 * 60 * 1000L

/** How often the guide is topped up and the rows redrawn (the time moves on). */
private const val GUIDE_TICK_MS = 60 * 1000L

/** How long a notice stays along the bottom. */
private const val NOTICE_MS = 6_000L

/** How far on from now the guide can be scrolled: as far as its listings go. */
private const val MAX_GUIDE_SHIFT = GUIDE_HOURS.toInt() * 60

/** Guide listings are fetched nearest the highlight first: a screenful, then this many at a time. */
private const val GUIDE_FIRST_BATCH = 24
private const val GUIDE_BATCH = 90

/** How often the list and guide are saved for the next start-up (and always on leaving the app). */
private const val CACHE_SAVE_EVERY_MS = 10 * 60_000L
