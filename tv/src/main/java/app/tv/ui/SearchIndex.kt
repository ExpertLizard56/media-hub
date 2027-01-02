package app.tv.ui

import app.hub.text.SearchText

/** A channel found by [SearchIndex], and why: the line under its name, or the programme that matched. */
data class SearchResult(val row: ChannelRow, val why: String?)

/**
 * What search looks through, made once when search opens (off the main thread) rather than on
 * every letter typed: each channel once (its own section's row, not the Favorites copy), its name
 * folded (SearchText: lower case, accents and punctuation off), and the titles in its guide folded, each title once (a day's listings repeat
 * shows), earliest first. Sep 28: going through every listing on each key press made typing crawl.
 *
 * Letters: names first, then programmes in the guide (event names are their channels' names),
 * each ranked by how well it matches — the whole name, then starting with the query as a word
 * ("FX West"), then starting with it ("FXM"), then a later word starting with it, then anywhere —
 * and then the shorter, then alphabetically. Never by channel number: "FX" put FXM first when the
 * list order decided (Sep 27). Digits: channel numbers, the exact number first.
 */
class SearchIndex private constructor(private val channels: List<Channel>) {
    private class Channel(val row: ChannelRow, val name: String, val titles: List<Pair<String, GuideCell>>)

    fun search(query: String, limit: Int = 30): List<SearchResult> {
        val q = folded(query)
        if (isNumber(query)) return byNumber(q).take(limit)
        if (q.isEmpty()) return emptyList()
        // One character: only names that are it or start with it (a channel can be renamed to one
        // letter), not every name or programme that contains it somewhere.
        val short = q.length == 1
        val nameMatches = byName(q)
        if (short) return nameMatches.take(limit)
        val named = nameMatches.mapTo(HashSet()) { it.row.channel.id }
        return (nameMatches + byProgramme(q, named)).take(limit)
    }

    /** Channels whose number starts with [q], the exact number first. */
    private fun byNumber(q: String): List<SearchResult> {
        fun numberOf(row: ChannelRow) = row.channel.numberLabel ?: row.channel.number?.toString()
        return channels.map { it.row }
            .filter { numberOf(it)?.startsWith(q) == true && it.leftBottom == null }
            .sortedWith(compareBy({ numberOf(it) != q }, { it.channel.number }, { it.channel.minorNumber }))
            .map { SearchResult(it, it.subtitle) }
    }

    /** Channels whose name matches [q], best match first. */
    private fun byName(q: String): List<SearchResult> {
        val short = q.length == 1
        return channels.mapNotNull { c ->
            rank(c.name, q)?.takeIf { !short || it <= 2 }?.let { Triple(c.row, it, c.name) }
        }
            .sortedWith(compareBy({ it.second }, { it.third.length }, { it.third }))
            .map { (row, _, _) -> SearchResult(row, row.subtitle) }
    }

    /** Channels not found by name ([named], by channel id) with a guide programme matching [q], that programme named. */
    private fun byProgramme(q: String, named: Set<String>): List<SearchResult> =
        channels.filter { it.row.channel.id !in named }.mapNotNull { c -> programmeHit(c, q) }
            .sortedWith(compareBy({ it.first }, { it.second.length }, { it.second }))
            .map { it.third }

    /**
     * A channel's best guide match for [q] — its rank, the folded title and the result to show — or
     * null if none of its titles matches.
     */
    private fun programmeHit(channel: Channel, q: String): Triple<Int, String, SearchResult>? {
        var best: GuideCell? = null
        var bestRank = Int.MAX_VALUE
        var bestTitle = ""
        for ((title, cell) in channel.titles) {
            val r = rank(title, q) ?: continue
            if (r < bestRank) {
                best = cell
                bestRank = r
                bestTitle = title
            }
            if (r == 0) break
        }
        val cell = best ?: return null
        val why = listOfNotNull(cell.title, cell.time).joinToString(" · ")
        return Triple(bestRank, bestTitle, SearchResult(channel.row, why))
    }

    companion object {
        /** "#149" finds channel 149, as numbers are shown. */
        private fun folded(query: String) = SearchText.fold(query.trim().removePrefix("#"))

        /** Digits find channel numbers; "41.1" a broadcast channel's. */
        fun isNumber(query: String): Boolean {
            val q = folded(query)
            return q.isNotEmpty() && q.all { it.isDigit() || it == '.' } && q.first().isDigit()
        }

        fun of(rows: List<ChannelRow>): SearchIndex = SearchIndex(
            rows.filter { it.key == it.channel.id }.map { row ->
                val seen = HashSet<String>()
                Channel(
                    row,
                    SearchText.fold(row.title),
                    row.guide.mapNotNull { cell ->
                        SearchText.fold(cell.title).takeIf { it.isNotEmpty() && seen.add(it) }?.let { it to cell }
                    },
                )
            },
        )
    }
}

/**
 * How well folded [t] matches folded [q], 0 best, null not at all: the whole of it, then starting with the query as a word, then
 * starting with it, then a later word starting with it, then anywhere. No patterns: this runs for
 * every title in the guide.
 */
private fun rank(t: String, q: String): Int? {
    if (t == q) return 0
    if (t.startsWith(q)) return if (!t[q.length].isLetterOrDigit()) 1 else 2
    var i = t.indexOf(q, 1)
    if (i < 0) return null
    while (i >= 0) {
        if (!t[i - 1].isLetterOrDigit()) return 3
        i = t.indexOf(q, i + 1)
    }
    return 4
}
