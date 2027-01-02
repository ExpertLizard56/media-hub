package app.music.settings

import app.hub.diagnostics.EventLog
import app.hub.store.SafeFile
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.put
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * What's been listened to, for the smart shuffle (repository/SmartShuffle): per song, how often
 * it was heard and how often skipped, and when last. Kept on the phone only (history.json) and
 * never shown (Oct 11: no play counts on screen; the algorithm may remember).
 *
 * A play is a song heard for 30 s, or half of it if it's shorter; less than that, moved on from,
 * is a skip. A song stopped (the app closed, the queue replaced) before then is neither.
 */
class ListeningHistory(dir: File) {
    data class Entry(val plays: Int = 0, val skips: Int = 0, val lastHeard: Long = 0)

    private val file = SafeFile(File(dir, "history.json"), "history")
    private val entries = ConcurrentHashMap<String, Entry>(read())

    fun entry(trackId: String): Entry? = entries[trackId]

    /** A song ended: [how] as the playback log has it (finished, skipped, replaced, error, stopped). */
    fun record(trackId: String, playedMs: Long, durationMs: Long, how: String, now: Long = System.currentTimeMillis()) {
        val enough = if (durationMs > 0) minOf(30_000L, durationMs / 2) else 30_000L
        val old = entries[trackId] ?: Entry()
        val new = when {
            playedMs >= enough -> old.copy(plays = old.plays + 1, lastHeard = now)
            how == "skipped" -> old.copy(skips = old.skips + 1, lastHeard = now)
            else -> return
        }
        entries[trackId] = new
        file.writeLater(toJson())
        EventLog.event("listened", "track" to trackId, "counted" to if (new.plays > old.plays) "play" else "skip")
    }

    private fun toJson(): String = buildJsonObject {
        for ((id, e) in entries) {
            put(
                id,
                buildJsonObject {
                    put("p", e.plays)
                    put("s", e.skips)
                    put("t", e.lastHeard)
                },
            )
        }
    }.toString()

    private fun read(): Map<String, Entry> {
        val text = file.read() ?: return emptyMap()
        return try {
            Json.parseToJsonElement(text).jsonObject.mapNotNull { (id, v) ->
                val o = v as? JsonObject ?: return@mapNotNull null
                id to Entry(
                    plays = o["p"]?.jsonPrimitive?.int ?: 0,
                    skips = o["s"]?.jsonPrimitive?.int ?: 0,
                    lastHeard = o["t"]?.jsonPrimitive?.long ?: 0,
                )
            }.toMap()
        } catch (e: IllegalArgumentException) {
            // Not the JSON this app wrote (a cut-off write, an older shape): logged, and it starts empty.
            EventLog.error("history_unreadable", e)
            emptyMap()
        }
    }
}
