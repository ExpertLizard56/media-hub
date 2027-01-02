package app.music.source.hub

import app.hub.Hub
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

/**
 * Getting new music through the hub (server/src/music/brainz.rs, fetch.rs): albums as MusicBrainz
 * knows them, the Usenet copies that are really them, and TorBox getting one into the library.
 * The phone only ever sees ids; the keys and download links stay on the Pi.
 */
class HubFetches(private val hub: Hub, http: OkHttpClient) {
    // The hub waits on MusicBrainz and NZBgeek, so longer than the library's 30 s.
    private val http = http.newBuilder().readTimeout(75, TimeUnit.SECONDS).build()

    /**
     * An album that exists (MusicBrainz); [inLibrary] when the library has songs of it (search answers only).
     * [kind] is Live, Compilation, Soundtrack… (empty for a studio album); [group] is the search answer's
     * heading it goes under (Top result, Albums, EPs, Live albums, Compilations, Other releases, More).
     */
    data class Album(
        val id: String,
        val title: String,
        val artist: String,
        val year: Int,
        val type: String,
        val coverUrl: String,
        val inLibrary: Boolean = false,
        val kind: String = "",
        val group: String = "",
    )

    data class Song(val disc: Int, val number: Int, val title: String, val durationMs: Long, val have: Boolean)

    /** One Usenet copy of it, best first; [quality]: FLAC, MP3 320… */
    data class Copy(val id: String, val title: String, val bytes: Long, val posted: String, val quality: String)

    data class AlbumPage(
        val album: Album,
        val songs: List<Song>,
        val durationMs: Long,
        val copies: List<Copy>,
        /** Why there are no copies, when it's not that there are none (no key, NZBgeek down). */
        val copiesError: String?,
        val fetch: Fetch?,
    )

    data class Fetch(
        /** The album's id, for an album. */
        val id: String,
        val title: String,
        /** sending, downloading, copying, done, failed */
        val state: String,
        val progress: Float,
        val error: String?,
        val songs: Int,
        /** Which copy is being tried, of how many (the next one's tried when one fails). */
        val attempt: Int,
        val attempts: Int,
    ) {
        val finished: Boolean get() = state == "done" || state == "failed"
    }

    /** The hub's own words when it says no (no key yet, MusicBrainz down), shown as they are. */
    class HubSaid(message: String) : IOException(message)

    suspend fun lookup(query: String): List<Album> {
        val base = hub.url(http)
        return call(Request.Builder().url("$base/music/lookup?q=" + enc(query)).build()) { o ->
            o["albums"]?.jsonArray.orEmpty().mapNotNull { (it as? JsonObject)?.let { a -> parseAlbum(a, base) } }
        }
    }

    suspend fun album(id: String): AlbumPage {
        val base = hub.url(http)
        return call(Request.Builder().url("$base/music/album/" + enc(id)).build()) { o ->
            AlbumPage(
                album = parseAlbum(o, base) ?: throw IOException("The hub's answer had no album in it"),
                songs = o["tracks"]?.jsonArray.orEmpty().mapNotNull { e ->
                    val t = e as? JsonObject ?: return@mapNotNull null
                    Song(
                        disc = t["disc"]?.jsonPrimitive?.intOrNull ?: 1,
                        number = t["number"]?.jsonPrimitive?.intOrNull ?: 0,
                        title = t.string("title").orEmpty(),
                        durationMs = t["durationMs"]?.jsonPrimitive?.longOrNull ?: 0,
                        have = t["have"]?.jsonPrimitive?.booleanOrNull ?: false,
                    )
                },
                durationMs = o["durationMs"]?.jsonPrimitive?.longOrNull ?: 0,
                copies = o["copies"]?.jsonArray.orEmpty().mapNotNull { e ->
                    val r = e as? JsonObject ?: return@mapNotNull null
                    Copy(
                        id = r.string("id") ?: return@mapNotNull null,
                        title = r.string("title").orEmpty(),
                        bytes = r["bytes"]?.jsonPrimitive?.longOrNull ?: 0,
                        posted = r.string("posted").orEmpty(),
                        quality = r.string("quality").orEmpty(),
                    )
                },
                copiesError = o.string("copiesError"),
                fetch = (o["fetch"] as? JsonObject)?.let(::parseFetch),
            )
        }
    }

    /** Gets [copyId] of album [albumId]; the album's other copies are the hub's spares. */
    suspend fun get(copyId: String, albumId: String): Fetch = call(
        Request.Builder().url("${hub.url(http)}/music/fetch?id=${enc(copyId)}&album=${enc(albumId)}")
            .post(ByteArray(0).toRequestBody()).build(),
    ) { parseFetch(it) ?: throw IOException("The hub's answer had no fetch in it") }

    suspend fun list(): List<Fetch> = call(Request.Builder().url("${hub.url(http)}/music/fetches").build()) { o ->
        o["fetches"]?.jsonArray.orEmpty().mapNotNull { (it as? JsonObject)?.let(::parseFetch) }
    }

    private suspend fun <T> call(request: Request, read: (JsonObject) -> T): T = withContext(Dispatchers.IO) {
        val (code, body) = try {
            http.newCall(request).execute().use { it.code to it.body.string() }
        } catch (e: IOException) {
            hub.forget()
            throw e
        }
        val o = runCatching { Json.parseToJsonElement(body).jsonObject }.getOrNull()
            ?: throw IOException("HTTP $code from the hub")
        if (code !in 200..299) throw HubSaid(o.string("message") ?: "HTTP $code from the hub")
        read(o)
    }

    private fun parseAlbum(o: JsonObject, base: String): Album? {
        val id = o.string("id") ?: return null
        return Album(
            id = id,
            title = o.string("title") ?: return null,
            artist = o.string("artist").orEmpty(),
            year = o["year"]?.jsonPrimitive?.intOrNull ?: 0,
            type = o.string("type").orEmpty(),
            coverUrl = "$base/music/cover/$id",
            inLibrary = o["inLibrary"]?.jsonPrimitive?.booleanOrNull ?: false,
            kind = o.string("kind").orEmpty(),
            group = o.string("group").orEmpty(),
        )
    }

    private fun parseFetch(o: JsonObject): Fetch? = Fetch(
        id = o.string("id") ?: return null,
        title = o.string("title").orEmpty(),
        state = o.string("state").orEmpty(),
        progress = (o["progress"]?.jsonPrimitive?.doubleOrNull ?: 0.0).toFloat().coerceIn(0f, 1f),
        error = o.string("error"),
        songs = o["songs"]?.jsonPrimitive?.intOrNull ?: 0,
        attempt = (o["try"]?.jsonPrimitive?.intOrNull ?: 0) + 1,
        attempts = o["tries"]?.jsonPrimitive?.intOrNull ?: 1,
    )

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")
    private fun JsonObject.string(key: String) = this[key]?.jsonPrimitive?.contentOrNull
}
