package app.tv.repository

import app.hub.diagnostics.EventLog
import app.hub.text.SearchText
import app.tv.model.Channel
import java.io.File
import java.io.IOException
import java.security.MessageDigest

/**
 * This box's own channel numbers, from a small file in the app's folder
 * (`Android/data/app.tv/files/channel-numbers.txt`, pushed with adb): one channel a line, "name,
 * number", split on the last comma. Blank lines and lines starting with # are ignored; a line that
 * can't be read is skipped and counted.
 *
 * [apply] runs after the channels load. A channel whose name matches a line takes its number, saved
 * as an edit of this box's ([app.tv.settings.ChannelEditsStore]), so it wins over the provider's
 * number like one set by hand; names match folded (case, accents and punctuation aside), with a
 * trailing "HD", "FHD", "UHD", "4K", "East" or "West" dropped one at a time. The caller remembers
 * [Numbers.hash], so a file already applied isn't applied again: numbers set by hand afterwards stay.
 * Channels off the antenna are never matched: a station's broadcast number (3.1) is its own. Nothing
 * on screen and no permission: this is for a box its owner pushes a file to (Nov 14).
 */
class ChannelNumbersFile(private val file: File) {
    /** A numbers file read: its channel lines in its order (name as written, and number), and lines skipped. */
    data class Parsed(val lines: List<Pair<String, Int>>, val bad: Int)

    /** What the file gave once matched: the channel edits to save, and what to log and remember. */
    data class Numbers(
        /** Channel id to number: the file's numbers, for the channels it matched. */
        val numbers: Map<String, Int>,
        /** The file's names that matched no channel, at most [UNMATCHED_SHOWN], as it writes them. */
        val unmatched: List<String>,
        /** How many of its names matched no channel. */
        val unmatchedCount: Int,
        /** Channel lines read ([Parsed.lines]), and the lines skipped ([Parsed.bad]). */
        val lines: Int,
        val bad: Int,
        /**
         * The file's contents' hash, to remember ([app.tv.settings.ChannelEditsStore]) so it isn't
         * applied again; null when it matched no channel at all, so a box whose provider is away (or
         * whose subscription has lapsed, leaving only the antenna's channels) applies it when the
         * channels it names come back.
         */
        val hash: String?,
    )

    /**
     * The file's numbers for [channels], or null when there's no file, or its contents are the ones
     * [appliedHash] says were applied already. Logged once, here: what it matched and what it didn't.
     */
    fun apply(channels: List<Channel>, appliedHash: String?): Numbers? {
        val text = read() ?: return null
        val digest = hash(text)
        if (digest == appliedHash) return null
        val parsed = parse(text)
        val byName = parsed.lines.associate { SearchText.fold(it.first) to it.second }
        val numbers = LinkedHashMap<String, Int>()
        val used = HashSet<String>()
        for (channel in channels) {
            if (channel.sourceId == ChannelNumbering.ANTENNA) continue
            val name = nameIn(byName, channel.name) ?: continue
            used += name
            numbers[channel.id] = byName.getValue(name)
        }
        val unmatched = parsed.lines.map { it.first }.filter { SearchText.fold(it) !in used }
        val applied = Numbers(
            numbers = numbers,
            unmatched = unmatched.take(UNMATCHED_SHOWN),
            unmatchedCount = unmatched.size,
            lines = parsed.lines.size,
            bad = parsed.bad,
            hash = digest.takeIf { numbers.isNotEmpty() },
        )
        EventLog.event(
            "channel_numbers_file",
            "lines" to applied.lines,
            "matched" to numbers.size,
            "unmatched" to applied.unmatched.joinToString("|"),
            "bad" to applied.bad,
        )
        return applied
    }

    /** The file's text, or null when there's no file. */
    private fun read(): String? {
        if (!file.isFile) return null
        return try {
            file.readText(Charsets.UTF_8)
        } catch (e: IOException) {
            EventLog.error("channel_numbers_file_failed", e)
            null
        }
    }

    /** The file's name (folded) that [name] matches, or null. */
    private fun nameIn(byName: Map<String, Int>, name: String): String? {
        var folded = SearchText.fold(name)
        while (folded.isNotEmpty()) {
            if (folded in byName) return folded
            // "ESPN - East HD" is "espn east hd", then "espn east", then "espn".
            folded = SUFFIXES.firstOrNull { folded.endsWith(it) }
                ?.let { folded.removeSuffix(it).trimEnd() }
                ?.takeUnless { it.isEmpty() }
                ?: return null
        }
        return null
    }

    private fun hash(text: String): String =
        MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8))
            .joinToString("") { byte -> (byte.toInt() and 0xFF).toString(16).padStart(2, '0') }

    companion object {
        /** The file's name, in the app's own external files folder (`Android/data/app.tv/files/`). */
        const val NAME = "channel-numbers.txt"

        /** How many of the file's names the log line lists when nothing matched them. */
        private const val UNMATCHED_SHOWN = 20

        /** Words a provider adds to the same channel: "ESPN HD", "ESPN - East HD". */
        private val SUFFIXES = listOf(" hd", " fhd", " uhd", " 4k", " east", " west")

        /**
         * The file's channel lines in its order: "name, number", split on the last comma (a name may
         * hold one). Blank lines and lines starting with # are ignored; a line whose name or number
         * can't be read is skipped and counted in [Parsed.bad].
         */
        fun parse(text: String): Parsed {
            var bad = 0
            val lines = mutableListOf<Pair<String, Int>>()
            for (raw in text.lineSequence()) {
                val line = raw.trim()
                if (line.isEmpty() || line.startsWith("#")) continue
                val comma = line.lastIndexOf(',')
                val name = if (comma < 0) "" else line.substring(0, comma).trim()
                val number = if (comma < 0) null else line.substring(comma + 1).trim().toIntOrNull()
                if (name.isEmpty() || number == null || SearchText.fold(name).isEmpty()) {
                    bad++
                } else {
                    lines += name to number
                }
            }
            return Parsed(lines, bad)
        }
    }
}
