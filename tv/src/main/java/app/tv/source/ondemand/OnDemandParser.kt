package app.tv.source.ondemand

import app.tv.model.CatalogRow
import app.tv.model.Episode
import app.tv.model.Title
import app.tv.model.TitleDetails
import app.tv.model.TitleKind
import app.tv.model.Version
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import java.io.IOException

/** The hub's On Demand answers into the app's own types; an entry missing what it needs is left out. */
internal object OnDemandParser {
    fun rows(text: String): List<CatalogRow> = root(text).objects("rows").mapNotNull { r ->
        CatalogRow(
            key = r.text("id") ?: return@mapNotNull null,
            name = r.text("name") ?: return@mapNotNull null,
            kind = kind(r) ?: return@mapNotNull null,
        )
    }

    /** The titles, and whether there are more after them. */
    fun titles(text: String): Pair<List<Title>, Boolean> {
        val root = root(text)
        return root.objects("titles").mapNotNull(::title).distinctBy { it.id } to (root.text("more") == "true")
    }

    fun details(text: String): TitleDetails {
        val root = root(text)
        return TitleDetails(
            title = (root["title"] as? JsonObject)?.let(::title) ?: throw unreadable(),
            runtime = root.text("runtime"),
            cast = root.texts("cast"),
            episodes = root.objects("episodes").mapNotNull(::episode),
            trailer = root.text("trailer")?.takeIf { it.startsWith("https://www.youtube.com/") },
        )
    }

    /** [address] makes the whole address of a version's path on the hub. */
    fun versions(text: String, address: (String) -> String?): List<Version> = root(text).objects("versions").mapNotNull { v ->
        Version(
            name = v.text("name") ?: "Version",
            details = v.text("details").orEmpty(),
            url = v.text("url")?.let(address) ?: return@mapNotNull null,
            group = v.text("group"),
        )
    }

    private fun kind(from: JsonObject): TitleKind? = when (from.text("kind")) {
        "movie" -> TitleKind.MOVIE
        "show" -> TitleKind.SERIES
        else -> null
    }

    private fun title(from: JsonObject): Title? = Title(
        id = from.text("id") ?: return null,
        kind = kind(from) ?: return null,
        name = from.text("name") ?: return null,
        poster = from.text("poster"),
        background = from.text("background"),
        description = from.text("description"),
        genres = from.texts("genres"),
        rating = from.text("rating"),
        year = from.text("year"),
    )

    private fun episode(from: JsonObject): Episode? = Episode(
        id = from.text("id") ?: return null,
        season = from.value("season")?.intOrNull ?: return null,
        number = from.value("number")?.intOrNull ?: return null,
        name = from.text("name"),
        overview = from.text("overview"),
        still = from.text("still"),
        released = from.value("released")?.longOrNull,
    )

    private fun root(text: String): JsonObject = try {
        Json.parseToJsonElement(text) as? JsonObject
    } catch (e: SerializationException) {
        throw unreadable(e)
    } ?: throw unreadable()

    private fun unreadable(cause: Exception? = null) = IOException("The Media Hub's answer couldn't be read", cause)

    private fun JsonObject.value(key: String): JsonPrimitive? = this[key] as? JsonPrimitive

    private fun JsonObject.text(key: String): String? = value(key)?.contentOrNull?.takeIf { it.isNotBlank() }

    private fun JsonObject.objects(key: String): List<JsonObject> =
        (this[key] as? JsonArray).orEmpty().filterIsInstance<JsonObject>()

    private fun JsonObject.texts(key: String): List<String> =
        (this[key] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.takeIf(String::isNotBlank) }
}
