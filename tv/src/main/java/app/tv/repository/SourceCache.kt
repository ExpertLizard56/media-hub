package app.tv.repository

import app.hub.diagnostics.EventLog
import app.hub.store.SafeFile
import app.tv.model.Channel
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.io.File

/**
 * Each source's channels as it last gave them, all of them (not just those ticked in Lineup), so
 * a source that fails to answer keeps its channels on the list instead of them vanishing until it
 * does (Oct 1: the provider's server answered 500 and the box was left with only the antenna's).
 * Kept in the app's private storage: stream addresses carry the provider login.
 */
class SourceCache(private val dir: File) {

    fun save(sourceId: String, channels: List<Channel>) {
        try {
            val json = buildJsonObject {
                put("version", VERSION)
                put("channels", buildJsonArray { channels.forEach { add(channelJson(it)) } })
            }
            fileFor(sourceId).write(json.toString())
        } catch (e: IllegalArgumentException) {
            // A value the writer won't take: logged, and the next save tries again.
            EventLog.error("source_cache_save_failed", e, "source" to sourceId)
        }
    }

    fun load(sourceId: String): List<Channel>? {
        val text = fileFor(sourceId).read() ?: return null
        return try {
            val root = Json.parseToJsonElement(text).jsonObject
            if (root["version"]?.jsonPrimitive?.intOrNull != VERSION) return null
            root.list("channels").map { channelFrom(it.jsonObject) }
        } catch (e: IllegalArgumentException) {
            // A cache from an older build, or a half-written one: start as if there were none.
            EventLog.error("source_cache_load_failed", e, "source" to sourceId)
            null
        }
    }

    private fun fileFor(sourceId: String) = SafeFile(File(dir, "source-$sourceId.json"), "source_cache")

    private companion object {
        /** Bump when the shape changes: an old cache is then ignored. */
        const val VERSION = 1
    }
}
