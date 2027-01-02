package app.tv.repository

import app.hub.diagnostics.EventLog
import app.hub.store.SafeFile
import app.tv.model.Title
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import java.io.File

/** On Demand's My List: the movies and shows added on this device. The channels' is FavoritesStore. */
class MyList(file: File) {
    private val saved = SafeFile(file, "my_list")

    /** Newest first. */
    private val _titles = MutableStateFlow<List<Title>>(emptyList())
    val titles: StateFlow<List<Title>> = _titles.asStateFlow()

    init {
        saved.read()?.let(::load)
    }

    /** Adds [title], or takes it off if it's there. */
    fun toggle(title: Title) {
        val without = _titles.value.filter { it.id != title.id }
        val added = without.size == _titles.value.size
        _titles.value = if (added) listOf(title) + without else without
        EventLog.event("my_list_changed", "title" to title.id, "added" to added, "count" to _titles.value.size)
        val text = buildJsonArray { _titles.value.forEach { add(buildJsonObject { putTitle(it) }) } }.toString()
        saved.writeLater(text)
    }

    private fun load(text: String) {
        try {
            _titles.value = (Json.parseToJsonElement(text) as? JsonArray).orEmpty()
                .mapNotNull { (it as? JsonObject)?.savedTitle() }
        } catch (e: SerializationException) {
            EventLog.error("my_list_unreadable", e)
        }
    }
}
