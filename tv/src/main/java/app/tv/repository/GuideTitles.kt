package app.tv.repository

import java.util.Optional
import java.util.concurrent.ConcurrentHashMap

/**
 * Decides whether a guide title says anything about what's on. Providers fill gaps with
 * placeholders: the channel's own name or brand ("NFL RedZone : Week 3", "NBA League Pass" on
 * NBA League Pass 1), a bare sequence marker ("Week 3") or a time-slot description ("Every Sunday
 * Afternoon"). A channel whose current listing is a placeholder is treated as having no guide —
 * which is how game-only feeds like League Pass are told from real networks.
 */
object GuideTitles {
    private val sequenceOnly = Regex("""(?i)(week|wk|day|round|rd|game|episode|ep|part|match)\s*\d+""")
    private val scheduleFiller = Regex("""(?i)(every|each)\s+\S.*""")
    private val bracketed = Regex("""\s*\([^)]*\)""")

    /** Per channel name: its name without tags, and the "Name :" prefix pattern — built once, not per title. */
    private val prefixes = ConcurrentHashMap<String, Pair<String, Regex?>>()

    /** The title worth showing for [channelName], or null for a placeholder. */
    fun informative(title: String, channelName: String): String? {
        // The same titles come up again and again (each redraw asks for every channel's programme on now).
        val key = channelName + "\u0000" + title
        known[key]?.let { return it.orNull() }
        return work(title, channelName).also {
            if (known.size > KNOWN_MAX) known.clear()
            known[key] = Optional.ofNullable(it)
        }
    }

    private val known = ConcurrentHashMap<String, Optional<String>>()
    private const val KNOWN_MAX = 20_000
    private fun <T : Any> Optional<T>.orNull(): T? = orElse(null)

    private fun work(title: String, channelName: String): String? {
        // Channel name without bracketed tags: "NFL RedZone (ALT)" → "NFL RedZone".
        val (base, prefix) = prefixes.getOrPut(channelName) {
            val b = channelName.replace(bracketed, "").trim()
            // "NFL RedZone : Week 3" → "Week 3"; "ESPN FC" on ESPN has no separator, so it stays.
            b to b.takeIf { it.isNotEmpty() }?.let {
                Regex(
                    """^${Regex.escape(it)}\s*[:|\-–]\s*""",
                    RegexOption.IGNORE_CASE,
                )
            }
        }
        var text = EventSchedule.withoutRepeatedBracket(title).trim()
        if (prefix != null) text = prefix.replace(text, "").trim()
        val norm = normalise(text)
        val isBrand = norm.isNotEmpty() && (normalise(base).startsWith(norm) || normalise(channelName) == norm)
        return text.takeUnless { it.isEmpty() || isBrand || sequenceOnly.matches(it) || scheduleFiller.matches(it) }
    }

    private fun normalise(s: String) = s.lowercase().filter { it.isLetterOrDigit() }
}
