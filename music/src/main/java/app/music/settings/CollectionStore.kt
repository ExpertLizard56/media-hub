package app.music.settings

import app.hub.diagnostics.EventLog
import app.hub.store.SafeFile
import app.music.model.Playlist
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import java.io.File
import java.util.UUID

/**
 * What the person has made of the library, kept on the phone (collection.json): their playlists,
 * the songs they've liked, and what they played lately (for Home). Everything refers to tracks by
 * id, so a track that leaves the library just stops showing.
 */
class CollectionStore(dir: File) {
    data class Collection(
        val playlists: List<Playlist> = emptyList(),
        /** Track ids, most recently liked first. */
        val liked: List<String> = emptyList(),
        /** What was played lately, newest first: "album:…", "artist:…", "playlist:…", "liked", or a track id. */
        val recent: List<String> = emptyList(),
    )

    private val file = SafeFile(File(dir, "collection.json"), "collection")
    private val _state = MutableStateFlow(read())
    val state: StateFlow<Collection> = _state.asStateFlow()

    fun isLiked(trackId: String) = trackId in _state.value.liked

    fun toggleLiked(trackId: String) = change {
        it.copy(liked = if (trackId in it.liked) it.liked - trackId else listOf(trackId) + it.liked)
    }

    fun createPlaylist(name: String, trackIds: List<String> = emptyList()): Playlist {
        val playlist = Playlist(
            UUID.randomUUID().toString(),
            name.trim().ifEmpty { "My playlist" },
            trackIds,
            System.currentTimeMillis(),
        )
        change { it.copy(playlists = listOf(playlist) + it.playlists) }
        EventLog.event("playlist_created", "tracks" to trackIds.size)
        return playlist
    }

    fun renamePlaylist(id: String, name: String) = changePlaylist(
        id,
    ) { it.copy(name = name.trim().ifEmpty { it.name }) }

    fun deletePlaylist(id: String) = change { c ->
        c.copy(
            playlists = c.playlists.filterNot { it.id == id },
            recent = c.recent - "playlist:$id",
        )
    }

    /** Adds tracks to the end; ones already there aren't added twice. */
    fun addToPlaylist(id: String, trackIds: List<String>) = changePlaylist(
        id,
    ) { p -> p.copy(trackIds = p.trackIds + trackIds.filterNot { it in p.trackIds }) }

    fun removeFromPlaylist(id: String, trackId: String) = changePlaylist(
        id,
    ) { p -> p.copy(trackIds = p.trackIds - trackId) }

    fun moveInPlaylist(id: String, from: Int, to: Int) = changePlaylist(id) { p ->
        if (from !in p.trackIds.indices || to !in p.trackIds.indices) return@changePlaylist p
        p.copy(trackIds = p.trackIds.toMutableList().apply { add(to, removeAt(from)) })
    }

    /** Notes something was played, for Home's "Jump back in". */
    fun played(key: String) = change { c -> c.copy(recent = (listOf(key) + (c.recent - key)).take(RECENT_KEPT)) }

    /** Songs removed from the library leave the playlists and Liked Songs; [recent] is what else is gone from Home. */
    fun forget(trackIds: Set<String>, recent: Set<String>) = change { c ->
        c.copy(
            playlists = c.playlists.map { p -> p.copy(trackIds = p.trackIds.filterNot { it in trackIds }) },
            liked = c.liked.filterNot { it in trackIds },
            recent = c.recent.filterNot { it in trackIds || it in recent },
        )
    }

    private fun changePlaylist(id: String, edit: (Playlist) -> Playlist) =
        change { c -> c.copy(playlists = c.playlists.map { if (it.id == id) edit(it) else it }) }

    private fun change(edit: (Collection) -> Collection) {
        _state.update(edit)
        file.writeLater(toJson(_state.value))
    }

    private fun read(): Collection {
        val text = file.read() ?: return Collection()
        return try {
            val o = Json.parseToJsonElement(text).jsonObject
            Collection(
                playlists = o["playlists"]?.jsonArray.orEmpty().mapNotNull { element ->
                    val p = element as? JsonObject ?: return@mapNotNull null
                    Playlist(
                        id = p["id"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null,
                        name = p["name"]?.jsonPrimitive?.contentOrNull ?: "Playlist",
                        trackIds = p["tracks"]?.jsonArray.strings(),
                        createdAt = p["created"]?.jsonPrimitive?.longOrNull ?: 0,
                    )
                },
                liked = o["liked"]?.jsonArray.strings(),
                recent = o["recent"]?.jsonArray.strings(),
            )
        } catch (e: IllegalArgumentException) {
            // Not the JSON this app wrote (a cut-off write, an older shape): logged, and it starts empty.
            EventLog.error("collection_unreadable", e)
            Collection()
        }
    }

    private fun JsonArray?.strings(): List<String> = this.orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull }

    private fun toJson(c: Collection): String = buildJsonObject {
        put(
            "playlists",
            buildJsonArray {
                for (p in c.playlists) {
                    add(
                        buildJsonObject {
                            put("id", p.id)
                            put("name", p.name)
                            put("tracks", JsonArray(p.trackIds.map(::JsonPrimitive)))
                            put("created", p.createdAt)
                        },
                    )
                }
            },
        )
        put("liked", JsonArray(c.liked.map(::JsonPrimitive)))
        put("recent", JsonArray(c.recent.map(::JsonPrimitive)))
    }.toString()

    private companion object {
        const val RECENT_KEPT = 12
    }
}
