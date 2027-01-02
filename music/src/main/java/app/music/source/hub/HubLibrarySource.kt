package app.music.source.hub

import app.hub.Hub
import app.hub.diagnostics.EventLog
import app.music.model.MusicSource
import app.music.model.Songs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.util.concurrent.TimeUnit

/** The music on the Media Hub (server/src/music): /share/media-hub/music on the Pi. */
class HubLibrarySource(private val hub: Hub, private val http: OkHttpClient) : MusicSource {
    override val name = "hub"

    // Removing looks at the whole library again before it answers, so longer than the library's 30 s.
    private val patient = http.newBuilder().readTimeout(75, TimeUnit.SECONDS).build()

    override suspend fun songs(): Songs = withContext(Dispatchers.IO) {
        val base = hub.url(http)
        val started = System.currentTimeMillis()
        val body = try {
            http.newCall(Request.Builder().url("$base/music/library.json").build()).execute().use { response ->
                if (!response.isSuccessful) throw IOException("HTTP ${response.code} for the music library")
                response.body.string()
            }
        } catch (e: IOException) {
            hub.forget()
            throw e
        }
        HubLibraryParser.parse(body, base, away = hub.away).also {
            EventLog.event(
                "library_loaded",
                "source" to name,
                "tracks" to it.tracks.size,
                "ms" to System.currentTimeMillis() - started,
            )
        }
    }

    override suspend fun remove(trackIds: List<String>): Set<String> = withContext(Dispatchers.IO) {
        val ids = JsonArray(trackIds.map { JsonPrimitive(it.removePrefix("$name:")) })
        val request = Request.Builder().url("${hub.url(http)}/music/remove")
            .post(JsonObject(mapOf("ids" to ids)).toString().toRequestBody("application/json".toMediaType())).build()
        val (code, body) = try {
            patient.newCall(request).execute().use { it.code to it.body.string() }
        } catch (e: IOException) {
            hub.forget()
            throw e
        }
        if (code == 404 || code == 405) throw HubFetches.HubSaid("This Media Hub can't remove music yet: update it")
        val answer = runCatching { Json.parseToJsonElement(body).jsonObject }.getOrNull()
            ?: throw IOException("HTTP $code from the hub")
        if (code !in 200..299) {
            throw HubFetches.HubSaid(answer["message"]?.jsonPrimitive?.contentOrNull ?: "HTTP $code from the hub")
        }
        answer["removed"]?.jsonArray.orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
            .map { "$name:$it" }.toSet()
    }
}
