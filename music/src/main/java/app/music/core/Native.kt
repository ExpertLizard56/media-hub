package app.music.core

import app.hub.text.CoreRecords
import app.music.model.RemovedSong
import app.music.model.Songs
import app.music.model.Track
import java.io.IOException

/**
 * The shared Rust core in its Music mode (shared/core, libmedia_core.so; shared/core/src/music.rs):
 * the hub's library list and the copy kept on the phone, read in one pass. A failure is an
 * [IOException] with a plain-language message.
 */
object Native {
    init {
        System.loadLibrary("media_core")
    }

    /** The hub's /music/library.json as `T` and `R` records; [away] is "1" when streaming the small copies. */
    @Throws(IOException::class) external fun library(body: String, base: String, away: String): String

    /** The library the app saved last time (TrackCache's JSON) as `T` and `R` records. */
    @Throws(IOException::class) external fun saved(body: String): String

    /** The songs in the core's records: `T` is a track, `R` a removed one. */
    fun songs(records: String): Songs {
        val all = CoreRecords.all(records)
        return Songs(
            tracks = all.filter { it.size >= 15 && it[0] == "T" }.map(::track),
            removed = all.filter { it.size >= 8 && it[0] == "R" }.map(::removed),
        )
    }

    private fun removed(f: List<String>) = RemovedSong(
        id = f[1],
        title = f[2],
        artist = f[3],
        albumArtist = f[4],
        album = f[5],
        trackNumber = f[6].toIntOrNull() ?: 0,
        disc = f[7].toIntOrNull() ?: 0,
    )

    private fun track(f: List<String>) = Track(
        id = f[1],
        title = f[2],
        artist = f[3],
        albumArtist = f[4],
        album = f[5],
        trackNumber = f[6].toIntOrNull() ?: 0,
        disc = f[7].toIntOrNull() ?: 0,
        year = f[8].toIntOrNull() ?: 0,
        durationMs = f[9].toLongOrNull() ?: 0,
        streamUrl = f[10],
        downloadUrl = f[11],
        waveUrl = f[12].ifEmpty { null },
        artUrl = f[13].ifEmpty { null },
        addedAt = f[14].toLongOrNull() ?: 0,
    )
}
