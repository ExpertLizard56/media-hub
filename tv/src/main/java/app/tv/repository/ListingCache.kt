package app.tv.repository

import app.hub.diagnostics.EventLog
import app.hub.store.SafeFile
import app.tv.model.Channel
import app.tv.model.Programme
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import java.io.File
import java.time.DateTimeException
import java.time.Instant

/**
 * The channel list as last shown, with its guide listings, kept so the app can show it the moment
 * it opens and swap in the fresh one when the provider answers (~1.5 s later). Kept in the app's
 * private storage: stream addresses carry the provider login.
 */
class ListingCache(file: File) {
    private val file = SafeFile(file, "listing_cache")

    data class Snapshot(val listing: ChannelRepository.Listing, val guide: Map<String, List<Programme>>)

    fun save(listing: ChannelRepository.Listing, guide: (Channel) -> List<Programme>) {
        try {
            val now = Instant.now()
            val json = buildJsonObject {
                put("version", VERSION)
                put(
                    "channels",
                    buildJsonArray { listing.channels.distinctBy { it.id }.forEach { add(channelJson(it)) } },
                )
                put("order", buildJsonArray { listing.channels.forEach { add(JsonPrimitive(it.id)) } })
                put(
                    "sections",
                    buildJsonArray {
                        listing.sections.forEach { s ->
                            add(
                                buildJsonObject {
                                    put(
                                        "kind",
                                        s.kind.name,
                                    )
                                    put("start", s.start)
                                    put("size", s.size)
                                    put("title", s.title)
                                },
                            )
                        }
                    },
                )
                put(
                    "guide",
                    buildJsonObject {
                        for (channel in listing.channels.distinctBy { it.id }) {
                            // The next few hours only: enough for the first screen, and a day's listings for
                            // every channel made the file slow to read at start-up. The rest is fetched.
                            val programmes = guide(
                                channel,
                            ).filter { it.end.isAfter(now) && it.start.isBefore(now.plusSeconds(CACHED_HOURS * 3600)) }
                            if (programmes.isEmpty()) continue
                            put(
                                channel.id,
                                buildJsonArray {
                                    programmes.forEach { p ->
                                        add(
                                            buildJsonObject {
                                                put(
                                                    "title",
                                                    p.title,
                                                )
                                                put("start", p.start.epochSecond)
                                                put("end", p.end.epochSecond)
                                                p.description?.let { put("description", it) }
                                                p.episode?.let { put("episode", it) }
                                            },
                                        )
                                    }
                                },
                            )
                        }
                    },
                )
            }
            file.write(json.toString())
        } catch (e: IllegalArgumentException) {
            // A value the writer won't take: logged, and the next save tries again.
            EventLog.error("listing_cache_save_failed", e)
        }
    }

    fun load(): Snapshot? {
        val text = file.read() ?: return null
        return try {
            val root = Json.parseToJsonElement(text).jsonObject
            if (root["version"]?.jsonPrimitive?.intOrNull != VERSION) return null
            val byId = root.list("channels").map { channelFrom(it.jsonObject) }.associateBy { it.id }
            val channels = root.list("order").mapNotNull { byId[it.jsonPrimitive.content] }
            val sections = root.list("sections").map { e ->
                val o = e.jsonObject
                Section(
                    SectionKind.valueOf(o.required("kind")),
                    o.number("start"),
                    o.number("size"),
                    o.required("title"),
                )
            }
            if (sections.sumOf { it.size } != channels.size) return null
            val guide = root["guide"]?.jsonObject.orEmpty().mapValues { (channelId, list) ->
                list.jsonArray.map { e ->
                    val o = e.jsonObject
                    Programme(
                        channelId,
                        o.str("title").orEmpty(),
                        o.time("start"),
                        o.time("end"),
                        o.str("description"),
                        o.str("episode"),
                    )
                }
            }
            Snapshot(ChannelRepository.Listing(channels, sections), guide)
        } catch (e: IllegalArgumentException) {
            // A cache from an older build, or a half-written one: start as if there were none.
            EventLog.error("listing_cache_load_failed", e)
            null
        }
    }

    private companion object {
        /** Bump when the shape changes: an old cache is then ignored. */
        const val VERSION = 1

        /** How far ahead the saved guide goes. */
        const val CACHED_HOURS = 6L
    }
}

/** A channel as the caches keep it (ListingCache, SourceCache). */
internal fun channelJson(c: Channel): JsonObject = buildJsonObject {
    put("id", c.id)
    put("sourceId", c.sourceId)
    put("name", c.name)
    put("streamUrl", c.streamUrl)
    c.number?.let { put("number", it) }
    c.numberLabel?.let { put("numberLabel", it) }
    c.group?.let { put("group", it) }
    c.logoUrl?.let { put("logoUrl", it) }
    c.guideId?.let { put("guideId", it) }
    c.network?.let { put("network", it) }
    c.country?.let { put("country", it) }
    c.customName?.let { put("customName", it) }
}

internal fun channelFrom(o: JsonObject) = Channel(
    id = o.required("id"),
    sourceId = o.required("sourceId"),
    name = o.required("name"),
    number = o["number"]?.jsonPrimitive?.intOrNull,
    numberLabel = o.str("numberLabel"),
    group = o.str("group"),
    logoUrl = o.str("logoUrl"),
    streamUrl = o.required("streamUrl"),
    guideId = o.str("guideId"),
    network = o.str("network"),
    country = o.str("country"),
    customName = o.str("customName"),
)

private fun JsonObject.str(key: String) = (this[key] as? JsonPrimitive)?.contentOrNull

/** A field a channel or a saved list always has: one without it isn't one, so it throws. */
private fun JsonObject.required(key: String) = str(key) ?: throw IllegalArgumentException("no $key")

private fun JsonObject.number(key: String): Int =
    (this[key] as? JsonPrimitive)?.intOrNull ?: throw IllegalArgumentException("no $key")

/** A saved time; a number that isn't one reads as a cache to ignore, not a crash. */
private fun JsonObject.time(key: String): Instant {
    val seconds = (this[key] as? JsonPrimitive)?.longOrNull ?: throw IllegalArgumentException("no $key")
    return try {
        Instant.ofEpochSecond(seconds)
    } catch (e: DateTimeException) {
        throw IllegalArgumentException("$key isn't a time: $seconds", e)
    }
}

/** A saved list of them (SourceCache's channels too). */
internal fun JsonObject.list(key: String): JsonArray =
    this[key] as? JsonArray ?: throw IllegalArgumentException("no $key")

private fun JsonObject?.orEmpty(): Map<String, JsonElement> = this ?: emptyMap()
