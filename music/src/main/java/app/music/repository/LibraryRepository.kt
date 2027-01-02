package app.music.repository

import app.hub.diagnostics.EventLog
import app.music.model.MusicSource
import app.music.model.RemovedSong
import app.music.model.Songs
import app.music.model.Track
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

/**
 * The library: every source's tracks, merged and indexed. The last load is kept on the phone
 * ([TrackCache]), so the app opens with its music at once, and still lists it when the hub can't
 * be reached.
 */
class LibraryRepository(private val sources: List<MusicSource>, cacheDir: File) {
    data class State(
        val index: LibraryIndex = LibraryIndex.EMPTY,
        /** True until the first load (saved or fresh) is in. */
        val loading: Boolean = true,
        /** Why the last refresh failed, if it did; the saved library still shows. */
        val error: String? = null,
    )

    private val cache = TrackCache(File(cacheDir, "library.json"))
    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()
    private val refreshing = Mutex()

    /** The library as it was last time, from the phone: quick, and there with no network. */
    suspend fun loadSaved() {
        if (_state.value.index.tracks.isEmpty()) {
            val saved = withContext(Dispatchers.IO) { cache.read() }
            if (saved.tracks.isNotEmpty()) {
                val index = withContext(Dispatchers.Default) { LibraryIndex.build(saved) }
                _state.update { it.copy(index = index, loading = false) }
                EventLog.event("library_from_saved", "tracks" to saved.tracks.size)
            }
        }
    }

    /** Asks every source again. A source that fails keeps its saved tracks. */
    suspend fun refresh() = refreshing.withLock {
        val previous = _state.value.index
        var failure: String? = null

        // A source that couldn't be reached: logged, its reason kept for the screen, its saved tracks kept.
        fun kept(error: Exception, source: MusicSource): Songs {
            EventLog.error("library_load_failed", error, "source" to source.name)
            failure = "Couldn't reach your music (${error.message ?: error::class.simpleName})"
            val its = source.name + ":"
            return Songs(
                previous.tracks.filter { it.id.startsWith(its) },
                previous.removed.filter { it.id.startsWith(its) },
            )
        }

        val loaded = sources.map { source ->
            try {
                source.songs()
            } catch (e: CancellationException) {
                throw e
            } catch (e: IOException) {
                // The hub wasn't reachable, or cut the library off part-way.
                kept(e, source)
            } catch (e: IllegalArgumentException) {
                // The hub's address isn't one (a library.json the app can't read is an IOException).
                kept(e, source)
            }
        }
        val all = Songs(loaded.flatMap { it.tracks }, loaded.flatMap { it.removed })
        val index = withContext(Dispatchers.Default) { LibraryIndex.build(all) }
        _state.value = State(index = index, loading = false, error = failure)
        EventLog.event(
            "library_indexed",
            "tracks" to index.tracks.size,
            "albums" to index.albums.size,
            "artists" to index.artists.size,
            "from_saved" to (failure != null),
        )
        if (failure == null) withContext(Dispatchers.IO) { cache.write(all) }
    }

    /**
     * Deletes these tracks where they come from, for good, and takes them out of the library here:
     * on an album with other songs, only their places stay.
     * The ids that are gone. Throws when the source can't be reached or says no.
     */
    suspend fun remove(trackIds: List<String>): Set<String> = refreshing.withLock {
        val gone = sources.flatMap { source ->
            val its = trackIds.filter { it.startsWith(source.name + ":") }
            if (its.isEmpty()) emptySet() else source.remove(its)
        }.toSet()
        val before = _state.value.index
        val (taken, tracks) = before.tracks.partition { it.id in gone }
        val left = Songs(tracks, before.removed + taken.filter { it.album.isNotEmpty() }.map(::placeOf))
        val index = withContext(Dispatchers.Default) { LibraryIndex.build(left) }
        _state.update { it.copy(index = index) }
        withContext(Dispatchers.IO) { cache.write(Songs(index.tracks, index.removed)) }
        gone
    }

    private fun placeOf(t: Track) =
        RemovedSong(t.id, t.title, t.artist, t.albumArtist, t.album, t.trackNumber, t.disc)

    fun track(id: String): Track? = _state.value.index.track(id)
}
