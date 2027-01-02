package app.tv.ui.ondemand

import android.app.Application
import android.os.SystemClock
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import app.hub.diagnostics.EventLog
import app.tv.TvApp
import app.tv.model.CatalogRow
import app.tv.model.Episode
import app.tv.model.OnDemandAccess
import app.tv.model.Title
import app.tv.model.TitleDetails
import app.tv.model.TitleKind
import app.tv.model.Version
import app.tv.model.WatchPoint
import app.tv.player.SubtitleSize
import app.tv.player.TitlePlayer
import app.tv.ui.GuidePart
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.IOException

/**
 * On Demand: its pages, what they show and what's playing. Apart from the channels' AppViewModel,
 * which carries on underneath: while this has a page open it's shown in the guide's place.
 */
class OnDemandViewModel(app: Application) : AndroidViewModel(app) {
    private val container = (app as TvApp).container
    private val repository = container.onDemandRepository
    private val progress get() = container.watchProgress

    private val _state = MutableStateFlow(OnDemandState())
    val state: StateFlow<OnDemandState> = _state.asStateFlow()

    /** Whether the hub gives this device its movies and shows. */
    val access: StateFlow<OnDemandAccess> get() = repository.access

    /** Continue Watching, newest first, and what's been seen. */
    val points: StateFlow<List<WatchPoint>> get() = progress.points
    val seen: StateFlow<Set<String>> get() = progress.seen

    private val _player = MutableStateFlow<TitlePlayer?>(null)
    val player: StateFlow<TitlePlayer?> = _player.asStateFlow()

    /** Called before a film or episode starts: whatever else is on has to stop first. */
    var beforePlaying: () -> Unit = {}

    init {
        viewModelScope.launch { container.sectionOrderStore.order.collect { order -> _state.update { it.copy(order = order) } } }
    }

    // ---- Pages ----

    /** [searching]: search was open in the guide, and stays open with its words. */
    fun open(searching: Boolean) {
        if (_state.value.page != null) return
        EventLog.event("on_demand_open")
        showFewFound()
        _state.update { it.copy(pages = listOfNotNull(OnDemandPage.HOME, OnDemandPage.SEARCH.takeIf { searching })) }
        val old = SystemClock.elapsedRealtime() - rowsLoadedAt > ROWS_KEPT_MS
        if (_state.value.rows == null || rowsLoadedAt == 0L || old) loadRows()
    }

    /** All the way out, to the guide. */
    fun close() {
        stopWatching()
        _state.update { it.copy(pages = emptyList(), versions = null) }
    }

    /** To [part] of the guide by its button: search, if it's open, stays open with its words. */
    fun toGuide(part: GuidePart) {
        showFewFound()
        leaveFor(GuideStart.Part(part, searching = _state.value.page == OnDemandPage.SEARCH))
    }

    /** Settings is the guide's, so it's opened there; closing it comes back here (ChannelListScreen). */
    fun openSettings() = leaveFor(GuideStart.Settings)

    /** A channel found by search: the guide opens on it. */
    fun goToChannel(key: String) = leaveFor(GuideStart.Channel(key))

    private fun leaveFor(start: GuideStart?) {
        guideStart = start
        close()
    }

    var guideStart: GuideStart? = null
        private set

    fun guideStarted() {
        guideStart = null
    }

    fun back() {
        if (_state.value.versions != null) return closeVersions()
        if (_state.value.page == OnDemandPage.WATCHING) stopWatching()
        // A title opened from the guide's search: back to it.
        if (_state.value.pages == listOf(OnDemandPage.TITLE)) return leaveFor(GuideStart.Search)
        _state.update { it.copy(pages = it.pages.dropLast(1)) }
    }

    /** [place]'s home page: out of search or a title if one's open. */
    fun showPlace(place: OnDemandPlace) {
        // Asked again if there was nothing to show: the hub may give it now.
        if (_state.value.page == null) open(searching = false) else if (_state.value.rowProblem != null) loadRows()
        _state.update { it.copy(place = place, pages = listOf(OnDemandPage.HOME), versions = null) }
    }

    fun openSearch() {
        newSearch()
        _state.update { it.copy(pages = it.pages + OnDemandPage.SEARCH) }
    }

    // ---- Rows ----

    private var rowsLoadedAt = 0L
    private var rowsJob: Job? = null
    val subtitleSize: StateFlow<SubtitleSize> get() = container.subtitleSizeStore.size

    fun setSubtitleSize(size: SubtitleSize) = container.subtitleSizeStore.save(size)

    private val contents = HashMap<String, MutableStateFlow<RowContent>>()

    /** Its owner may have allowed this device since, or stopped it: the rows' answer says. */
    fun askAgain() {
        val showing = _state.value.page != null && _state.value.rowProblem == null
        if (container.hub.enabled && !showing && rowsJob?.isActive != true) loadRows()
    }

    fun loadRows() {
        rowsJob?.cancel()
        contents.clear()
        _state.update { it.copy(rows = null, rowProblem = null) }
        rowsJob = viewModelScope.launch {
            try {
                val rows = repository.rows()
                rowsLoadedAt = SystemClock.elapsedRealtime()
                _state.update { it.copy(rows = rows) }
                // The tops of the pages, before one's opened: built with their posters, not filled in as it first scrolls.
                TitleKind.entries.forEach { kind -> _state.value.rowsOf(kind)?.take(FIRST_ROWS)?.forEach(::content) }
            } catch (e: IOException) {
                rowsLoadedAt = 0
                _state.update { it.copy(rows = emptyList(), rowProblem = e.message) }
            }
        }
    }

    /** [row]'s titles, asked for as it's first shown. */
    fun content(row: CatalogRow): StateFlow<RowContent> = contents.getOrPut(row.key) {
        MutableStateFlow(RowContent()).also { load(row, it) }
    }

    /** The highlight is near [row]'s end. */
    fun more(row: CatalogRow) {
        val content = contents[row.key] ?: return
        if (content.value.more && !content.value.loading) load(row, content)
    }

    private fun load(row: CatalogRow, into: MutableStateFlow<RowContent>) {
        into.update { it.copy(loading = true, problem = null) }
        viewModelScope.launch {
            try {
                val (page, more) = repository.titles(row, skip = into.value.titles.size)
                // Pages overlap when the catalog changes between them: each title once.
                val all = (into.value.titles + page).distinctBy { it.id }
                into.value = RowContent(all, more = more && all.size > into.value.titles.size)
            } catch (e: IOException) {
                into.update { it.copy(loading = false, more = false, problem = e.message ?: "Couldn't load this row") }
            }
        }
    }

    // ---- Search ----

    private var searchJob: Job? = null

    /** Search opened afresh, here or in the guide. */
    fun newSearch() = search("")

    fun showAllFound() = _state.update { it.copy(search = it.search.copy(all = !it.search.all)) }

    /** The other half goes on top now, and it's short to begin with. */
    private fun showFewFound() = _state.update { it.copy(search = it.search.copy(all = false, opened = null)) }

    fun search(words: String) {
        if (words == _state.value.search.words) return
        searchJob?.cancel()
        val asked = words.trim()
        // Without the hub's movies and shows, search only keeps its words here.
        if (asked.isEmpty() || access.value != OnDemandAccess.ALLOWED) return _state.update { it.copy(search = Search(words)) }
        // What was found stays until the new answer.
        _state.update { it.copy(search = Search(words, it.search.titles, searching = true)) }
        searchJob = viewModelScope.launch {
            delay(TYPING_PAUSE_MS)
            try {
                val found = repository.search(asked)
                _state.update { it.copy(search = it.search.copy(titles = found, searching = false)) }
            } catch (e: IOException) {
                _state.update { it.copy(search = it.search.copy(titles = emptyList(), searching = false, problem = e.message)) }
            }
        }
    }

    // ---- My List ----

    val myList: StateFlow<List<Title>> get() = container.myList.titles

    fun toggleMyList(title: Title) = container.myList.toggle(title)

    // ---- A title's page ----

    private var titleJob: Job? = null

    /** [fromSearch], the title is remembered there, for Back. */
    fun openTitle(title: Title, fromSearch: Boolean = false) {
        _state.update {
            it.copy(
                search = it.search.copy(opened = title.id.takeIf { fromSearch }),
                // One title at a time: found by a search opened over another, it takes that one's place.
                pages = it.pages - OnDemandPage.TITLE + OnDemandPage.TITLE,
                 title = TitlePage(TitleDetails(title)),
                versions = null,
            )
        }
        titleJob?.cancel()
        titleJob = viewModelScope.launch {
            val page = try {
                TitlePage(repository.details(title), loaded = true)
            } catch (e: IOException) {
                TitlePage(TitleDetails(title), loaded = true, problem = "Couldn't load more about this: ${e.message}")
            }
            _state.update { it.copy(title = page) }
        }
    }

    /** What Play does on a title's page: where it was left, or a show's first episode not yet seen. */
    fun upNext(details: TitleDetails): Episode? {
        progress.of(details.title)?.episode?.let { left -> return details.episodes.find { it.id == left.id } ?: left }
        val now = System.currentTimeMillis()
        val out = details.episodes.filter { it.season > 0 && it.isOut(now) }.ifEmpty { details.episodes }
        return out.firstOrNull { it.id !in progress.seen.value } ?: out.firstOrNull()
    }

    /** Continue Watching's Select: straight on with it, its page behind for Back. */
    fun resume(point: WatchPoint) {
        openTitle(point.title)
        play(point.title, point.episode)
    }

    fun forget(point: WatchPoint) = progress.remove(point.title)

    // ---- Versions ----

    private class Cached(val videoId: String, val versions: List<Version>, val at: Long)

    private var cachedVersions: Cached? = null
    private var versionsJob: Job? = null

    private suspend fun versions(title: Title, episode: Episode?): List<Version> {
        val id = episode?.id ?: title.id
        cachedVersions?.takeIf { it.videoId == id && SystemClock.elapsedRealtime() - it.at < VERSIONS_KEPT_MS }
            ?.let { return it.versions }
        return repository.versions(id).also {
            if (it.isNotEmpty()) cachedVersions = Cached(id, it, SystemClock.elapsedRealtime())
        }
    }

    fun showVersions(title: Title, episode: Episode?) {
        _state.update { it.copy(versions = VersionList(episode)) }
        versionsJob?.cancel()
        versionsJob = viewModelScope.launch {
            val list = try {
                VersionList(episode, versions(title, episode))
            } catch (e: IOException) {
                VersionList(episode, emptyList(), e.message)
            }
            _state.update { it.copy(versions = list) }
        }
    }

    fun closeVersions() {
        versionsJob?.cancel()
        _state.update { it.copy(versions = null) }
    }

    // ---- Watching ----

    private var playJob: Job? = null
    private var savingJob: Job? = null

    /** Episodes begun by themselves since a button was last pressed. */
    private var unattended = 0

    /** Someone's there. */
    fun attended() {
        unattended = 0
    }

    /**
     * Plays it from where it was left ([fromStart]: from the beginning). Without a [version], the kind
     * of file it was on before, or the hub's first.
     */
    fun play(title: Title, episode: Episode?, version: Version? = null, fromStart: Boolean = false) {
        val before = _state.value.watching
        val same = before != null && before.videoId == (episode?.id ?: title.id)
        val player = _player.value
        // Another version of what's on carries on from the same place.
        val here = if (same) player?.positionMs?.takeIf { it > 0 && player.durationMs > 0 } else null
        if (before != null) savePosition(leaving = !same)
        player?.setPaused(true)
        beforePlaying()
        val point = progress.of(title)
        val start = when {
            fromStart -> 0
            here != null -> here
            else -> point?.takeIf { it.episode?.id == episode?.id }?.positionMs ?: 0
        }
        val group = before?.takeIf { it.title.id == title.id }?.version?.group ?: point?.group
        _state.update {
            val pages = if (it.page == OnDemandPage.WATCHING) it.pages else it.pages + OnDemandPage.WATCHING
            it.copy(pages = pages, versions = null, watching = Watching(title, episode, version))
        }
        playJob?.cancel()
        playJob = viewModelScope.launch {
            val chosen = version ?: run {
                var problem = "There's no version of this to play"
                val found = try {
                    versions(title, episode)
                } catch (e: IOException) {
                    problem = e.message ?: problem
                    emptyList()
                }
                val pick = found.find { group != null && it.group == group } ?: found.firstOrNull()
                if (pick == null) {
                    _state.update { it.copy(watching = it.watching?.copy(problem = problem)) }
                    return@launch
                }
                pick
            }
            _state.update { it.copy(watching = it.watching?.copy(version = chosen, problem = null)) }
            val on = _player.value
                ?: TitlePlayer(getApplication(), container.http, onStarted = ::started, onEnded = ::ended).also { _player.value = it }
            on.play(episode?.id ?: title.id, chosen.url, start)
            keepSaving()
        }
    }

    /** The version that failed, again. */
    fun tryAgain() {
        val on = _state.value.watching ?: return
        if (on.version == null) cachedVersions = null
        play(on.title, on.episode, on.version)
    }

    /** The episode after the one on, if there is one and it's out. */
    fun next(): Episode? {
        val on = _state.value.watching ?: return null
        val details = _state.value.title?.details?.takeIf { it.title.id == on.title.id } ?: return null
        return on.episode?.let { details.after(it, System.currentTimeMillis()) }
    }

    fun playNext() {
        val on = _state.value.watching ?: return
        next()?.let { play(on.title, it, fromStart = true) }
    }

    /** The hub's finder learns from it which files are good. */
    private fun started(url: String) {
        viewModelScope.launch { repository.played(url) }
    }

    /** Leaving it, for the next one or for its page, is what notes it as seen ([savePosition]). */
    private fun ended() {
        val on = _state.value.watching ?: return
        viewModelScope.launch {
            // Which episode is next is on the show's page.
            titleJob?.join()
            if (_state.value.watching != on) return@launch
            val next = next()
            if (next != null && unattended < MOST_UNATTENDED) {
                unattended++
                play(on.title, next, fromStart = true)
            } else {
                back()
            }
        }
    }

    private fun keepSaving() {
        savingJob?.cancel()
        savingJob = viewModelScope.launch {
            while (true) {
                delay(SAVE_EVERY_MS)
                if (_player.value?.paused?.value == false) savePosition(leaving = false)
            }
        }
    }

    /**
     * Keeps where it's got to. [leaving] it in its last minutes (the credits) counts as watched to
     * the end; a look at its first minute isn't kept.
     */
    fun savePosition(leaving: Boolean) {
        val on = _state.value.watching ?: return
        val player = _player.value ?: return
        val duration = player.durationMs
        if (on.version == null || duration <= 0) return
        val position = player.positionMs
        val point = WatchPoint(on.title, on.episode, position, duration, System.currentTimeMillis(), on.version.group)
        val nearEnd = point.fraction >= 0.95f || (point.fraction >= 0.9f && duration - position < CREDITS_MS)
        when {
            nearEnd && leaving -> {
                val next = next()
                progress.finished(on.title, on.episode, next, on.version.group)
            }

            nearEnd -> Unit

            position >= WORTH_KEEPING_MS || progress.of(on.title) != null -> progress.keep(point)
        }
    }

    private fun stopWatching() {
        if (_state.value.watching == null) return
        savePosition(leaving = true)
        playJob?.cancel()
        savingJob?.cancel()
        unattended = 0
        _state.update { it.copy(watching = null) }
        _player.value?.release()
        _player.value = null
    }

    /** The app was left: the film stops, so its stream isn't held open, and its page is there on return. */
    fun onBackground() {
        if (_state.value.page != OnDemandPage.WATCHING) return
        closeVersions()
        back()
    }

    override fun onCleared() = stopWatching()

    private companion object {
        /** How many of a page's rows are fetched before it's opened: those on the screen, and the next few. */
        const val FIRST_ROWS = 5

        /** Rows are fetched again when On Demand is opened after this long. */
        const val ROWS_KEPT_MS = 60 * 60_000L
        const val VERSIONS_KEPT_MS = 10 * 60_000L

        /** Typing stopped this long: search. */
        const val TYPING_PAUSE_MS = 400L
        const val SAVE_EVERY_MS = 15_000L
        const val WORTH_KEEPING_MS = 60_000L
        const val CREDITS_MS = 3 * 60_000L

        /** Episodes that play on by themselves with nobody pressing anything. */
        const val MOST_UNATTENDED = 3
    }
}
