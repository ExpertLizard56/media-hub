package app.music.repository

import app.hub.diagnostics.EventLog
import app.hub.store.SafeFile
import app.music.core.Native
import app.music.model.Songs
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.File
import java.io.IOException

/** The last library, saved on the phone in the app's own shape (never a source's); read back by the Rust core. */
class TrackCache(file: File) {
    private val saved = SafeFile(file, "library_saved")

    fun read(): Songs {
        val text = saved.read() ?: return Songs(emptyList())
        return try {
            Native.songs(Native.saved(text))
        } catch (e: IOException) {
            // Not the JSON this app saved: logged, and the hub's library loads afresh.
            EventLog.error("library_saved_unreadable", e)
            Songs(emptyList())
        }
    }

    fun write(songs: Songs) {
        val json = buildJsonArray {
            for (t in songs.tracks) {
                add(
                    buildJsonObject {
                        put("id", t.id)
                        put("title", t.title)
                        put("artist", t.artist)
                        put("albumArtist", t.albumArtist)
                        put("album", t.album)
                        put("track", t.trackNumber)
                        put("disc", t.disc)
                        put("year", t.year)
                        put("durationMs", t.durationMs)
                        put("streamUrl", t.streamUrl)
                        put("downloadUrl", t.downloadUrl)
                        t.waveUrl?.let { put("waveUrl", it) }
                        t.artUrl?.let { put("artUrl", it) }
                        put("addedAt", t.addedAt)
                    },
                )
            }
            for (s in songs.removed) {
                add(
                    buildJsonObject {
                        put("removed", true)
                        put("id", s.id)
                        put("title", s.title)
                        put("artist", s.artist)
                        put("albumArtist", s.albumArtist)
                        put("album", s.album)
                        put("track", s.trackNumber)
                        put("disc", s.disc)
                    },
                )
            }
        }
        saved.write(json.toString())
    }
}
