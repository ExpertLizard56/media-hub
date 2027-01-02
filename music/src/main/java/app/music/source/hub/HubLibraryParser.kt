package app.music.source.hub

import app.music.core.Native
import app.music.model.Songs
import java.io.IOException

/**
 * The hub's /music/library.json (server/src/music) into [Songs], read by the Rust core
 * (shared/core/src/music.rs) field by field, so a missing or odd field costs that field, not the
 * library. [base] is the hub's address the tracks play from.
 */
object HubLibraryParser {
    const val PREFIX = "hub:"

    /** [away]: the phone is reaching the hub over the internet, so it streams the small copies. */
    @Throws(IOException::class)
    fun parse(json: String, base: String, away: Boolean = false): Songs =
        Native.songs(Native.library(json, base, if (away) "1" else "0"))
}
