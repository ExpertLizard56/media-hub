package app.tv.repository

import app.hub.diagnostics.EventLog
import app.hub.store.SafeFile
import app.tv.model.Episode
import app.tv.model.Title
import app.tv.model.WatchPoint
import java.io.File
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put

/**
 * What's part way through on this device (Continue Watching) and which movies and episodes have
 * been seen. Its own, on this device only: nothing is read from or written to Stremio.
 */
class WatchProgress(file: File) {
    private val saved = SafeFile(file, "watch_progress")

    /** Newest first, one for each movie or show. */
    private val _points = MutableStateFlow<List<WatchPoint>>(emptyList())
    val points: StateFlow<List<WatchPoint>> = _points.asStateFlow()

    /** The ids of movies and episodes watched to the end. */
    private val _seen = MutableStateFlow<Set<String>>(emptySet())
    val seen: StateFlow<Set<String>> = _seen.asStateFlow()

    init {
        saved.read()?.let(::load)
    }

    fun of(title: Title): WatchPoint? = _points.value.find { it.title.id == title.id }

    /** Where it's got to. */
    fun keep(point: WatchPoint) {
        _points.value = (listOf(point) + _points.value.filter { it.title.id != point.title.id }).take(MOST_KEPT)
        save()
    }

    /**
     * Watched to the end: a show moves on to [next], waiting at its start; a movie, or a show with
     * nothing after it, leaves Continue Watching.
     */
    fun finished(title: Title, episode: Episode?, next: Episode?, group: String?) {
        _seen.value += episode?.id ?: title.id
        EventLog.event("on_demand_finished", "title" to (episode?.id ?: title.id), "next" to next?.id)
        if (next != null) {
            keep(WatchPoint(title, next, 0, 0, System.currentTimeMillis(), group))
        } else {
            remove(title)
        }
    }

    fun remove(title: Title) {
        _points.value = _points.value.filter { it.title.id != title.id }
        save()
    }

    private fun save() {
        val points = _points.value
        val seen = _seen.value
        val text = buildJsonObject {
            put("points", buildJsonArray { points.forEach { add(json(it)) } })
            put("seen", buildJsonArray { seen.forEach { add(JsonPrimitive(it)) } })
        }.toString()
        saved.writeLater(text)
    }

    private fun load(text: String) {
        try {
            val root = Json.parseToJsonElement(text) as? JsonObject ?: return
            _points.value = (root["points"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonObject)?.let(::point) }
            _seen.value = (root["seen"] as? JsonArray).orEmpty()
                .mapNotNullTo(LinkedHashSet()) { (it as? JsonPrimitive)?.contentOrNull }
        } catch (e: SerializationException) {
            EventLog.error("watch_progress_unreadable", e)
        }
    }

    private fun json(p: WatchPoint) = buildJsonObject {
        putTitle(p.title)
        put("position", p.positionMs)
        put("duration", p.durationMs)
        put("at", p.at)
        put("group", p.group)
        p.episode?.let { e ->
            put("episode", e.id)
            put("season", e.season)
            put("number", e.number)
            put("episode_name", e.name)
        }
    }

    private fun point(o: JsonObject): WatchPoint? {
        fun text(key: String) = (o[key] as? JsonPrimitive)?.contentOrNull
        fun long(key: String) = text(key)?.toLongOrNull() ?: 0
        val title = o.savedTitle() ?: return null
        val episode = text("episode")?.let {
            Episode(it, long("season").toInt(), long("number").toInt(), text("episode_name"))
        }
        return WatchPoint(title, episode, long("position"), long("duration"), long("at"), text("group"))
    }

    private companion object {
        const val MOST_KEPT = 60
    }
}
