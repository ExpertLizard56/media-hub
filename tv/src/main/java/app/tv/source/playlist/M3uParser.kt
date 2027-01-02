package app.tv.source.playlist

/**
 * M3U playlists, the channel list private IPTV servers and tools like Threadfin hand out. Read by
 * the Rust core (shared/core/src/m3u.rs); this is what the Kotlin side needs before that.
 */
object M3uParser {
    const val SOURCE_ID = "playlist"

    /** Whether [text] is a playlist at all. */
    fun isPlaylist(text: String): Boolean = text.trimStart('\uFEFF', ' ', '\n', '\r', '\t').startsWith("#EXTM3U")
}
