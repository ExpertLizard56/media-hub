package app.tv.repository

import app.tv.model.Title
import app.tv.model.TitleKind
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put

/** Only what a poster shows is kept of a title (Continue Watching, My List): its page is fetched again. */
internal fun JsonObjectBuilder.putTitle(title: Title) {
    put("id", title.id)
    put("kind", title.kind.name)
    put("name", title.name)
    put("poster", title.poster)
    put("background", title.background)
    put("year", title.year)
}

/** What [putTitle] kept; null if it isn't one. */
internal fun JsonObject.savedTitle(): Title? {
    fun text(key: String) = (this[key] as? JsonPrimitive)?.contentOrNull
    return Title(
        id = text("id") ?: return null,
        kind = TitleKind.entries.find { it.name == text("kind") } ?: return null,
        name = text("name") ?: return null,
        poster = text("poster"),
        background = text("background"),
        year = text("year"),
    )
}
