package app.music.ui

import android.app.Application
import android.os.SystemClock
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import app.hub.diagnostics.EventLog
import app.hub.lifecycle.AppUpkeep
import app.hub.net.NetworkWatch
import app.hub.ui.Notices
import app.music.MusicApp
import app.music.model.Album
import app.music.model.Track
import app.music.source.hub.HubFetches
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException

/** Where the app is: a tab, and the screens opened on top of it. */
sealed interface Route {
    data object Home : Route
    data object Search : Route
    data object Library : Route
    data class Album(val id: String) : Route
    data class Artist(val id: String) : Route
    data class Playlist(val id: String) : Route
    data object Liked : Route
    data object AllSongs : Route

    /** Finding music that isn't in the library yet (GetMusic.kt). */
    data class GetMusic(val query: String) : Route

    /** An album that may not be in the library yet, as MusicBrainz knows it (GetMusic.kt). */
    data class OnlineAlbum(val id: String) : Route
}

enum class Tab(val root: Route) { HOME(Route.Home), SEARCH(Route.Search), LIBRARY(Route.Library) }

/** What a queue was started from: Home's "Jump back in" key, and "Playing from …" on the player. */
data class PlayContext(val key: String, val label: String)

class AppViewModel(app: Application) : AndroidViewModel(app) {
    private val container = (app as MusicApp).container
    val library = container.library.state
    val collection = container.collection.state
    val playback = container.player.state
    val downloads = container.downloads.state

    data class Navigation(
        val tab: Tab = Tab.HOME,
        val stacks: Map<Tab, List<Route>> = Tab.entries.associateWith { listOf(it.root) },
        val nowPlaying: Boolean = false,
        val queueOpen: Boolean = false,
    ) {
        val current: Route get() = stacks.getValue(tab).last()
    }

    private val _navigation = MutableStateFlow(Navigation())
    val navigation: StateFlow<Navigation> = _navigation.asStateFlow()

    // Kept with the queue, so "Playing from" is right after a restart too.
    private val prefs = app.getSharedPreferences("playing_from", android.content.Context.MODE_PRIVATE)
    private val _playingFrom = MutableStateFlow(
        prefs.getString("key", null)?.let { PlayContext(it, prefs.getString("label", null).orEmpty()) },
    )
    val playingFrom: StateFlow<PlayContext?> = _playingFrom.asStateFlow()

    /** Short messages along the bottom ("Added to queue"), the kit's way (app.hub.ui.Notices). */
    val notices = Notices(viewModelScope)

    /** Updates and the log's upload, as every app does them (app.hub.lifecycle.AppUpkeep). */
    private val upkeep = AppUpkeep(viewModelScope, container.updater, container.diagnostics)

    /** A newer version, downloaded and waiting: its name. */
    val updateReady: StateFlow<String?> = upkeep.updateReady

    // When the network comes up (app.hub.net.NetworkWatch): the hub's route again, then whatever
    // failed without it. Started before the Wi-Fi was up, the app used to stay stuck (Oct 11).
    private val stopWatching = NetworkWatch.onUp {
        container.hub.forget()
        upkeep.networkUp()
        viewModelScope.launch {
            if (library.value.error != null || library.value.index.tracks.isEmpty()) container.library.refresh()
            container.player.retryIfFailed()
            container.downloads.resume(container.library::track)
        }
    }
    private var seenForeground = false

    init {
        viewModelScope.launch {
            // The saved library first, so the saved queue can find its tracks, then a fresh look.
            container.library.loadSaved()
            container.player.connect()
            container.downloads.resume(container.library::track)
            container.library.refresh()
            followFetches()
        }
        upkeep.start(busy = { playback.value.isPlaying })
    }

    // ---- navigation ----

    fun open(route: Route) = _navigation.update { n ->
        EventLog.event(
            "screen",
            "open" to route.toString().substringBefore('('),
            "id" to ((route as? Route.Album)?.id ?: (route as? Route.Artist)?.id ?: (route as? Route.Playlist)?.id),
        )
        n.copy(stacks = n.stacks + (n.tab to n.stacks.getValue(n.tab) + route), nowPlaying = false, queueOpen = false)
    }

    fun selectTab(tab: Tab) = _navigation.update { n ->
        // The tab that's already showing goes back to its start, as in most music apps.
        if (n.tab == tab) n.copy(stacks = n.stacks + (tab to listOf(tab.root))) else n.copy(tab = tab)
    }

    /** False when there's nowhere to go back to (the app is left). */
    fun back(): Boolean {
        val n = _navigation.value
        _navigation.value = when {
            n.queueOpen -> n.copy(queueOpen = false)

            n.nowPlaying -> n.copy(nowPlaying = false)

            n.stacks.getValue(
                n.tab,
            ).size > 1 -> n.copy(stacks = n.stacks + (n.tab to n.stacks.getValue(n.tab).dropLast(1)))

            n.tab != Tab.HOME -> n.copy(tab = Tab.HOME)

            else -> return false
        }
        return true
    }

    fun showNowPlaying(show: Boolean) = _navigation.update {
        if (show) EventLog.event("screen", "open" to "Player")
        it.copy(nowPlaying = show, queueOpen = false)
    }
    fun showQueue(show: Boolean) = _navigation.update { it.copy(queueOpen = show) }

    // ---- playing ----

    /** On a TV, starting music opens the player, as music apps do there (MainActivity sets it). */
    var openPlayerOnPlay = false

    fun play(tracks: List<Track>, start: Int, from: PlayContext) {
        container.player.play(tracks, start)
        playedFrom(from)
        if (openPlayerOnPlay) showNowPlaying(true)
    }

    fun shuffle(tracks: List<Track>, from: PlayContext) {
        container.player.play(tracks, shuffle = true)
        playedFrom(from)
        if (openPlayerOnPlay) showNowPlaying(true)
    }

    private fun playedFrom(from: PlayContext) {
        _playingFrom.value = from
        prefs.edit().putString("key", from.key).putString("label", from.label).apply()
        container.collection.played(from.key)
    }

    /**
     * Songs asked for when the app is opened (scripts/smoke.sh:
     * `am start -n app.music/.ui.MainActivity --es play "<words>"`, or `*` for the whole library
     * shuffled), once the library and player are ready. Not added to recently played. Logged as
     * `play_requested`, with `tracks=0` if nothing matched.
     */
    fun playRequested(query: String) {
        viewModelScope.launch {
            val ready = withTimeoutOrNull(120_000) {
                val state = library.first { it.index.tracks.isNotEmpty() }
                while (!container.player.connected) delay(200)
                state.index
            }
            val tracks = when {
                ready == null -> emptyList()
                query == "*" -> ready.tracks
                else -> ready.search(query).tracks
            }
            EventLog.event(
                "play_requested",
                "query" to query,
                "tracks" to tracks.size,
                "first" to tracks.firstOrNull()?.id,
            )
            if (tracks.isNotEmpty()) container.player.play(tracks, shuffle = query == "*")
        }
    }

    fun playPause() = container.player.playPause()
    fun next() = container.player.next()
    fun previous() = container.player.previous()
    fun seekTo(ms: Long) = container.player.seekTo(ms)
    fun toggleShuffle() = container.player.toggleShuffle()
    fun cycleRepeat() = container.player.cycleRepeat()
    fun skipTo(position: Int) = container.player.skipTo(position)
    fun moveInQueue(from: Int, to: Int) = container.player.move(from, to)
    suspend fun waveform(track: Track): ByteArray? = container.waves.load(track)
    fun removeFromQueue(position: Int) = container.player.removeAt(position)
    fun clearPlaybackError() = container.player.clearError()

    fun playNext(track: Track) {
        container.player.playNext(track)
        say("Playing next")
    }

    fun addToQueue(tracks: List<Track>) {
        container.player.addToQueue(tracks)
        say(if (tracks.size == 1) "Added to queue" else "Added ${tracks.size} songs to queue")
    }

    // ---- your music ----

    fun toggleLiked(track: Track) {
        val liked = !container.collection.isLiked(track.id)
        container.collection.toggleLiked(track.id)
        EventLog.event("liked", "track" to track.id, "liked" to liked)
        say(if (liked) "Added to Liked Songs" else "Removed from Liked Songs")
    }

    fun createPlaylist(name: String, tracks: List<Track> = emptyList()) {
        val playlist = container.collection.createPlaylist(name, tracks.map { it.id })
        say(if (tracks.isEmpty()) "Made ${playlist.name}" else "Added to ${playlist.name}")
        if (tracks.isEmpty()) open(Route.Playlist(playlist.id))
    }

    fun addToPlaylist(playlistId: String, tracks: List<Track>) {
        container.collection.addToPlaylist(playlistId, tracks.map { it.id })
        val name = collection.value.playlists.firstOrNull { it.id == playlistId }?.name ?: "playlist"
        say("Added to $name")
    }

    fun removeFromPlaylist(playlistId: String, track: Track) = container.collection.removeFromPlaylist(
        playlistId,
        track.id,
    )
    fun moveInPlaylist(playlistId: String, from: Int, to: Int) = container.collection.moveInPlaylist(
        playlistId,
        from,
        to,
    )
    fun renamePlaylist(playlistId: String, name: String) = container.collection.renamePlaylist(playlistId, name)

    fun deletePlaylist(playlistId: String) {
        container.collection.deletePlaylist(playlistId)
        back()
        say("Playlist deleted")
    }

    /** Puts [tracks] on the phone, or, if they're all there already, takes them off. */
    fun toggleDownload(tracks: List<Track>) {
        if (tracks.isEmpty()) return
        val state = downloads.value
        if (tracks.all { it.id in state.downloaded }) {
            container.downloads.remove(tracks.map { it.id })
            say(if (tracks.size == 1) "Removed download" else "Removed ${tracks.size} downloads")
        } else {
            container.downloads.download(tracks)
            say(
                if (tracks.size ==
                    1
                ) {
                    "Downloading"
                } else {
                    "Downloading ${tracks.count { it.id !in state.downloaded }} songs"
                },
            )
        }
    }

    fun refresh() {
        viewModelScope.launch { container.library.refresh() }
    }

    // ---- removing from the library ----

    /** Songs, or an album, about to be deleted from the hub: asked about first; [busy] once it's going. */
    data class Removal(
        val name: String,
        val tracks: List<Track>,
        val album: Boolean,
        /** A song whose album has others: its place there stays, greyed out. */
        val placeStays: Boolean = false,
        val busy: Boolean = false,
    )

    private val _removal = MutableStateFlow<Removal?>(null)
    val removal: StateFlow<Removal?> = _removal.asStateFlow()

    fun askToRemove(track: Track) {
        val others = library.value.index.albumOf(track).let { it != null && it.tracks.size > 1 }
        _removal.value = Removal(track.title, listOf(track), album = false, placeStays = others)
    }

    fun askToRemove(album: Album) {
        _removal.value = Removal(album.title, album.tracks, album = true)
    }

    fun cancelRemoval() = _removal.update { if (it?.busy == true) it else null }

    /** Yes: deleted on the hub first, then everything here that pointed at it. */
    fun confirmRemoval() {
        val asked = _removal.value?.takeIf { !it.busy } ?: return
        _removal.value = asked.copy(busy = true)
        viewModelScope.launch {
            try {
                val gone = container.library.remove(asked.tracks.map { it.id })
                EventLog.event(
                    "library_removed",
                    "album" to asked.album,
                    "asked" to asked.tracks.size,
                    "removed" to gone.size,
                )
                forgetRemoved(gone)
                val left = asked.tracks.size - gone.size
                say(if (left == 0) "Removed ${asked.name}" else "Couldn't remove ${songCount(left)} of ${asked.name}")
            } catch (e: IOException) {
                removeFailed(asked, e)
            } catch (e: IllegalArgumentException) {
                // A hub address that isn't one, or an answer the app can't read: the same as unreachable.
                removeFailed(asked, e)
            } finally {
                _removal.value = null
            }
        }
    }

    /** The answer may have been lost after the songs were deleted, so the library itself says what's gone. */
    private suspend fun removeFailed(asked: Removal, error: Exception) {
        container.library.refresh()
        val gone = asked.tracks.map { it.id }.filter { container.library.track(it) == null }.toSet()
        EventLog.event("library_remove_failed", "error" to error.message, "gone_anyway" to gone.size)
        if (gone.isNotEmpty()) forgetRemoved(gone)
        say(if (gone.size == asked.tracks.size) "Removed ${asked.name}" else unreachable(error))
    }

    /** Removed songs leave the queue, the downloads, the playlists and Liked Songs, and pages with nothing left close. */
    private fun forgetRemoved(gone: Set<String>) {
        val index = library.value.index
        fun isGone(route: Route) = (route is Route.Album && index.album(route.id) == null) ||
            (route is Route.Artist && index.artist(route.id) == null)
        val emptied = container.player.removeTracks(gone)
        _navigation.update { n ->
            n.copy(
                stacks = n.stacks.mapValues { (_, stack) -> stack.filterNot(::isGone) },
                nowPlaying = n.nowPlaying && !emptied,
                queueOpen = n.queueOpen && !emptied,
            )
        }
        container.downloads.remove(gone)
        container.collection.forget(
            gone,
            recent = collection.value.recent.filter {
                (it.startsWith("album:") && index.album(it) == null) ||
                    (it.startsWith("artist:") && index.artist(it) == null)
            }.toSet(),
        )
        // What Get new music says is in the library is out of date now.
        _onlineAlbum.value = null
        (navigation.value.current as? Route.OnlineAlbum)?.let { loadOnlineAlbum(it.id) }
        _getMusic.value.let { if (it.albums != null) searchOnline(it.query, again = true) }
        followFetches()
    }

    // ---- getting new music ----

    data class GetMusicState(
        val query: String = "",
        val searching: Boolean = false,
        val albums: List<HubFetches.Album>? = null,
        val error: String? = null,
        val fetches: List<HubFetches.Fetch> = emptyList(),
    )

    private val _getMusic = MutableStateFlow(GetMusicState())
    val getMusic: StateFlow<GetMusicState> = _getMusic.asStateFlow()
    private var searchJob: kotlinx.coroutines.Job? = null

    /** Albums matching [query] (MusicBrainz, through the hub); asked already, not again unless [again]. */
    fun searchOnline(query: String, again: Boolean = false) {
        val q = query.trim()
        if (q.length < 2) return
        if (!again) _getMusic.value.let { if (it.query == q && (it.searching || it.albums != null)) return } // asked already
        searchJob?.cancel()
        _getMusic.update { it.copy(query = q, searching = true, error = null) }
        searchJob = viewModelScope.launch {
            val started = SystemClock.elapsedRealtime()
            try {
                val found = container.fetches.lookup(q)
                EventLog.event(
                    "get_music_lookup",
                    "chars" to q.length,
                    "albums" to found.size,
                    "ms" to SystemClock.elapsedRealtime() - started,
                )
                _getMusic.update { it.copy(searching = false, albums = found) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: IOException) {
                lookupFailed(e)
            } catch (e: IllegalArgumentException) {
                // A hub address that isn't one, or an answer the app can't read: the same as unreachable.
                lookupFailed(e)
            }
        }
    }

    /** A search the hub couldn't answer: logged, and the screen says why. */
    private fun lookupFailed(error: Exception) {
        EventLog.event("get_music_lookup_failed", "error" to error.message)
        _getMusic.update { it.copy(searching = false, error = unreachable(error)) }
    }

    /** One album's page: loading (null page, no error), its page, or why not. */
    data class OnlineAlbumState(
        val page: HubFetches.AlbumPage? = null,
        val error: String? = null,
        val asking: Boolean = false,
    )

    private val _onlineAlbum = MutableStateFlow<Pair<String, OnlineAlbumState>?>(null)
    val onlineAlbum: StateFlow<Pair<String, OnlineAlbumState>?> = _onlineAlbum.asStateFlow()

    fun loadOnlineAlbum(id: String) {
        if (_onlineAlbum.value?.first == id && _onlineAlbum.value?.second?.page != null) return
        _onlineAlbum.value = id to OnlineAlbumState()
        viewModelScope.launch {
            val started = SystemClock.elapsedRealtime()
            val state = try {
                val page = container.fetches.album(id)
                EventLog.event(
                    "get_music_album",
                    "id" to id,
                    "songs" to page.songs.size,
                    "have" to page.songs.count { it.have },
                    "copies" to page.copies.size,
                    "ms" to SystemClock.elapsedRealtime() - started,
                )
                OnlineAlbumState(page = page)
            } catch (e: IOException) {
                albumFailed(id, e)
            } catch (e: IllegalArgumentException) {
                // A hub address that isn't one, or an answer the app can't read: the same as unreachable.
                albumFailed(id, e)
            }
            if (_onlineAlbum.value?.first == id) _onlineAlbum.value = id to state
        }
    }

    /** An album page the hub couldn't answer: logged, and the page says why. */
    private fun albumFailed(id: String, error: Exception): OnlineAlbumState {
        EventLog.event("get_music_album_failed", "id" to id, "error" to error.message)
        return OnlineAlbumState(error = unreachable(error))
    }

    /** Gets the album: [copy] first, the album's other copies after it if it fails. */
    fun getAlbum(page: HubFetches.AlbumPage, copy: HubFetches.Copy = page.copies.first()) {
        val id = page.album.id
        _onlineAlbum.update { if (it?.first == id) id to it.second.copy(asking = true) else it }
        viewModelScope.launch {
            try {
                val fetch = container.fetches.get(copy.id, id)
                EventLog.event("get_music_started", "album" to id, "copy" to copy.title)
                say("Getting ${page.album.title}: it shows up in your library when it's done")
                _onlineAlbum.update {
                    if (it?.first == id) {
                        id to it.second.copy(
                            asking = false,
                            page = page.copy(fetch = fetch),
                        )
                    } else {
                        it
                    }
                }
                _getMusic.update { s -> s.copy(fetches = listOf(fetch) + s.fetches.filter { it.id != fetch.id }) }
                followFetches()
            } catch (e: IOException) {
                getFailed(id, e)
            } catch (e: IllegalArgumentException) {
                // A hub address that isn't one, or an answer the app can't read: the same as unreachable.
                getFailed(id, e)
            }
        }
    }

    /** A Get that didn't start: logged, the page's button back to Get, and why said. */
    private fun getFailed(id: String, error: Exception) {
        EventLog.event("get_music_start_failed", "error" to error.message)
        _onlineAlbum.update { if (it?.first == id) id to it.second.copy(asking = false) else it }
        say(unreachable(error))
    }

    private var following: kotlinx.coroutines.Job? = null

    /**
     * Follows the hub's fetches, whichever screen is open: looks once, then every 5 s while one is
     * going, and stops when none is or the app is left. Called at start, on coming back to the app,
     * on a Get, and by the Get screens.
     */
    fun followFetches() {
        if (following?.isActive == true) return
        following = viewModelScope.launch {
            refreshFetches()
            while (_getMusic.value.fetches.any { !it.finished }) {
                kotlinx.coroutines.delay(5_000)
                refreshFetches()
            }
        }
    }

    /** The hub's list of fetches; one that has just finished brings its songs into the library. */
    private suspend fun refreshFetches() {
        val list = try {
            container.fetches.list()
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            fetchesFailed(e)
            return
        } catch (e: IllegalArgumentException) {
            // A hub address that isn't one, or an answer the app can't read: the same as unreachable.
            fetchesFailed(e)
            return
        }
        val before = _getMusic.value.fetches.associateBy { it.id }
        _getMusic.update { it.copy(fetches = list) }
        // The open album page follows its fetch.
        _onlineAlbum.update { current ->
            val (id, state) = current ?: return@update current
            val fetch = list.firstOrNull { it.id == id } ?: return@update current
            id to state.copy(page = state.page?.copy(fetch = fetch))
        }
        val justDone = list.filter { it.state == "done" && before[it.id]?.let { b -> !b.finished } == true }
        if (justDone.isNotEmpty()) {
            container.library.refresh()
            say(if (justDone.size == 1) "${justDone[0].title} is in your library" else "${justDone.size} albums added")
        }
    }

    /** The hub's list of fetches couldn't be had this time: logged, and the next look tries again. */
    private fun fetchesFailed(error: Exception) {
        EventLog.event("get_music_fetches_failed", "error" to error.message)
    }

    /** Why a hub call failed, as the person reads it: the hub's own words when it said no, else unreachable. */
    private fun unreachable(error: Exception) = (error as? HubFetches.HubSaid)?.message ?: "Couldn't reach the hub"

    // ---- updates ----

    fun onForeground() {
        upkeep.onForeground()
        // A phone back from away (or home) may need the other route; a fresh look finds it.
        // (Not on the first start: init has just loaded it.)
        if (seenForeground) {
            refresh()
            container.downloads.resume(container.library::track)
            followFetches()
        }
        seenForeground = true
    }

    /** Leaving the app: the log goes, and a waiting update goes in if it needs nobody and nothing's playing. */
    fun onBackground() {
        following?.cancel()
        upkeep.onBackground()
    }

    fun installUpdate() = upkeep.installUpdate(
        onNeedsPermission = { say("Turn on Music in the list that opens, press Back, then tap Update again") },
        onInstalling = { say("Updating Music to $it") },
    )

    fun say(message: String) = notices.show(message)

    override fun onCleared() {
        stopWatching()
        EventLog.event("view_model_cleared")
    }
}
