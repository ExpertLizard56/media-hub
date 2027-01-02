package app.music.model

/**
 * One song, as the app knows it, whatever it came from. Sources translate into this the moment
 * their data arrives (CONVENTIONS.md, The one rule); nothing else sees a source's own format.
 */
data class Track(
    /** Unique across sources: the source's prefix and its own id ("hub:07bf6c51fc4e2849"). */
    val id: String,
    val title: String,
    /** Empty when nothing says who it's by. */
    val artist: String,
    /** The album's artist when it differs from the track's (compilations); else [artist]. */
    val albumArtist: String,
    /** Empty when it isn't on a known album. */
    val album: String,
    val trackNumber: Int,
    val disc: Int,
    val year: Int,
    val durationMs: Long,
    /** Where it plays from: the original at home, the small copy (if any) away from home. */
    val streamUrl: String,
    /** Its cover, or null to draw one. */
    val artUrl: String?,
    /** When it was added to the library (ms). */
    val addedAt: Long,
    /** What a download saves: the small copy if there is one, else the original. */
    val downloadUrl: String = streamUrl,
    /** Its shape for the waveform progress bar, or null if there's none (yet). */
    val waveUrl: String? = null,
)

/**
 * A song that was removed from the library while its album still has others: only its place on the
 * album's page. Not a [Track], so nothing can play, find or count it.
 */
data class RemovedSong(
    val id: String,
    val title: String,
    val artist: String,
    val albumArtist: String,
    val album: String,
    val trackNumber: Int,
    val disc: Int,
)

/** What a source has: its tracks, and the songs removed from albums it still has. */
data class Songs(val tracks: List<Track>, val removed: List<RemovedSong> = emptyList())

/** An album: tracks sharing an album name and album artist, in disc and track order. */
data class Album(
    val id: String,
    val title: String,
    val artist: String,
    val year: Int,
    val tracks: List<Track>,
    /** The songs removed from it, in the same order. */
    val removed: List<RemovedSong> = emptyList(),
) {
    val artUrl: String? get() = tracks.firstNotNullOfOrNull { it.artUrl }
    val durationMs: Long get() = tracks.sumOf { it.durationMs }
}

/** An artist: their albums, and every track that names them. */
data class Artist(val id: String, val name: String, val albums: List<Album>, val tracks: List<Track>) {
    val artUrl: String? get() = albums.firstNotNullOfOrNull { it.artUrl } ?: tracks.firstNotNullOfOrNull { it.artUrl }
}

/** A playlist the person made: its tracks by id, in their order. */
data class Playlist(val id: String, val name: String, val trackIds: List<String>, val createdAt: Long)

/** Where music comes from: the hub's library now; TorBox later. */
interface MusicSource {
    /** A short name for logs and for the track ids' prefix. */
    val name: String

    /** Every track this source has, and what was removed. Throws if it can't be reached. */
    suspend fun songs(): Songs

    /** Deletes these tracks at the source, for good. The ones that are gone now. Throws if it can't be reached. */
    suspend fun remove(trackIds: List<String>): Set<String>
}
