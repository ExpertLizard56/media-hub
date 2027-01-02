package app.tv.core

import app.hub.text.CoreRecords
import app.tv.model.Channel
import app.tv.model.Programme
import java.time.Instant

/** The Rust core's answers: a record a line, tab-separated fields, the first saying what it is. */
class Records(text: String) {
    val all: List<List<String>> = CoreRecords.all(text)

    /** The records of one kind, without the kind. */
    fun of(kind: String): List<List<String>> = all.filter { it[0] == kind }.map { it.drop(1) }

    fun first(kind: String): List<String>? = all.firstOrNull { it[0] == kind }?.drop(1)

    fun channels(): List<Channel> = of("C").map { f ->
        Channel(
            id = f[0],
            sourceId = f[1],
            name = f[2],
            number = f[3].toIntOrNull(),
            group = f[4].orNull(),
            logoUrl = f[5].orNull(),
            streamUrl = f[6],
            guideId = f[7].orNull(),
            network = f[8].orNull(),
            country = f[9].orNull(),
            numberLabel = f[10].orNull(),
        )
    }

    /** Programmes by channel id; every channel the guide answered for (a `G`) has a list. */
    fun guide(): Map<String, List<Programme>> {
        val found = LinkedHashMap<String, MutableList<Programme>>()
        for (f in all) {
            when (f[0]) {
                "G" -> found.getOrPut(f[1]) { mutableListOf() }
                "P" -> found.getOrPut(f[1]) { mutableListOf() } += programme(f)
            }
        }
        return found
    }

    fun programmes(): List<Programme> = all.filter { it[0] == "P" }.map(::programme)

    private fun programme(f: List<String>) = Programme(
        channelId = f[1],
        start = Instant.ofEpochSecond(f[2].toLong()),
        end = Instant.ofEpochSecond(f[3].toLong()),
        title = f[4],
        description = f[5].orNull(),
        episode = f[6].orNull(),
    )

    private companion object {
        fun String.orNull() = ifEmpty { null }
    }
}

/** "key\tchannel id" lines, what the core takes for the channels a guide is wanted for. */
fun wantedLines(pairs: Iterable<Pair<String, String>>): String =
    pairs.joinToString("\n") { (key, id) -> "$key\t$id" }
