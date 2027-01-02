package app.music.ui

import app.music.download.DownloadStore
import app.music.model.Track
import app.music.repository.LibraryIndex
import app.music.repository.LibraryRepository
import app.music.settings.CollectionStore

/** Everything a screen reads, gathered once in [MusicScreens]. */
class ScreenData(
    val library: LibraryRepository.State,
    val downloads: DownloadStore.State,
    val collection: CollectionStore.Collection,
    val currentId: String?,
    val actions: TrackActions,
    val vm: AppViewModel,
    /** Tablet-wide: tiles get bigger and grids wider. */
    val wide: Boolean,
) {
    val index: LibraryIndex get() = library.index
    val liked: List<Track> get() = collection.liked.mapNotNull(index::track)
    fun playlistTracks(id: String): List<Track> =
        collection.playlists.firstOrNull { it.id == id }?.trackIds?.mapNotNull(index::track).orEmpty()
}
