package app.tv.repository

import app.tv.model.Channel
import java.time.Duration
import java.time.LocalDateTime
import java.time.Month
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.Locale

/**
 * Reads the start time out of provider event-slot names, so empty, finished and far-off events
 * can be hidden. Eaglecast's event slots ("NFL 04: …", "US (ESPN+ 028) | …") carry the event
 * and its start time in the name, in a few fixed formats, all US Eastern (ESPN+ names show both
 * "11:00AM ET" and "(… 11:00:00)", which is how the bracketed format is known to be Eastern).
 *
 * Only the formats below are read. A slot whose time can't be read stays visible — a wrong
 * guess would silently hide a real event. Real examples are in EventScheduleTest.
 */
object EventSchedule {

    enum class Status {
        /** Not an event slot — an ordinary channel. Always shown. */
        NOT_EVENT,

        /** A slot with no event in it. */
        EMPTY,

        /** Started more than [ENDED_AFTER] ago. */
        ENDED,

        /** On now, or starting within [SHOW_AHEAD]. */
        CURRENT,

        /** Starts more than [SHOW_AHEAD] from now. */
        LATER,

        /** An event whose time couldn't be read. Shown, to be safe. */
        TIME_UNKNOWN,
    }

    data class Event(val status: Status, val start: ZonedDateTime?)

    /** Long enough for a full UFC card; most games end far sooner. */
    val ENDED_AFTER: Duration = Duration.ofHours(12)

    /** How far ahead upcoming events are listed (Sep 27: two days). */
    val SHOW_AHEAD: Duration = Duration.ofHours(48)

    val EASTERN: ZoneId = ZoneId.of("America/New_York")

    fun isShown(status: Status) =
        status == Status.NOT_EVENT || status == Status.CURRENT || status == Status.TIME_UNKNOWN

    private fun rx(p: String) = Regex(p, RegexOption.IGNORE_CASE)

    /** "US (ESPN+ 028) | …", "(FLSP 001) | …", "CA (TSN+ 006) | …", "(F1TV 03) | …" */
    private val bracketSlot = rx(
        """^\s*(?:US |CA )?\((?:FLSP|ESPN\+|Peacock|Paramount|TSN\+|SN\+|F1TV)\s*\d+\)\s*\|(.*)$""",
    )

    /** "NFL 04: …", "US MLB 03: …", "NCAAF 138", "PPV EVENT 08", "TC+ 25:", "NBA 1 :" */
    private val numberedSlot = rx(
        """^\s*(?:US )?(?:NFL|NBA|WNBA|MLB|MILB|NHL|NCAAF|NCAAB|Soccer|PPV EVENT|TC\+)\s+\d+\s*:?(.*)$""",
    )

    /** "(2026-09-27 13:00:00)"; the provider uses 2098 as "nothing scheduled". */
    private val bracketTime = rx("""\((\d{4})-(\d{2})-(\d{2}) (\d{2}):(\d{2}):\d{2}\)""")

    /** "1:00 PM ET Sep 27" (and the provider's occasional "7:000 PM") */
    private val timeThenDate = rx("""(\d{1,2}):(\d{2})\d?\s*([AP]M)\s*ET\s+([A-Z][a-z]{2})\w*\.?\s+(\d{1,2})""")

    /** "@ Sep 26 3:30 PM" */
    private val atDateTime = rx("""@\s*([A-Z][a-z]{2})\w*\.?\s+(\d{1,2})\s+(\d{1,2}):(\d{2})\s*([AP]M)""")

    /** "(9.27 7:00 PM ET)" */
    private val dottedDate = rx("""\((\d{1,2})\.(\d{1,2})\s+(\d{1,2}):(\d{2})\s*([AP]M)""")

    /** "12/02 12:50pm," */
    private val slashDate = rx("""(\d{1,2})/(\d{1,2})\s+(\d{1,2}):(\d{2})\s*([AP]M)""")

    /** True for provider event slots — their channel numbers are meaningless to people. */
    fun isEventSlot(name: String) = bracketSlot.matches(name) || numberedSlot.matches(name)

    /** "Sep 27 11:00AM ET" — only ever next to a bracketed time, so it's only stripped, never read. */
    private val dateThenTime = rx("""[A-Z][a-z]{2}\w*\.?\s+\d{1,2}\s+\d{1,2}:\d{2}\s*[AP]M\s*ET""")

    /**
     * The name without its date/time text, for display: the start time is shown separately
     * ("Starts 1:00 PM"), so "(2026-09-27 13:00:00)" and "1:00 PM ET Sep 27" are clutter.
     */
    fun withoutTime(name: String): String {
        if (!isEventSlot(name)) return name
        var text = name
        for (pattern in listOf(bracketTime, timeThenDate, atDateTime, dateThenTime, slashDate)) {
            text = pattern.replace(text, " ")
        }
        text = dottedDate.find(text)?.let { m ->
            // "(9.27 7:00 PM ET)": drop the whole bracket, not just the time inside it.
            val close = text.indexOf(')', m.range.last)
            text.removeRange(m.range.first, if (close >= 0) close + 1 else m.range.last + 1)
        } ?: text
        return text.replace(Regex("""\s+"""), " ")
            .replace(Regex("""([:|])\s*,\s*"""), "$1 ")
            .trim().trimEnd(',', '@', '-', '·').trim()
    }

    /**
     * A slot label at the start of a name ("(ESPN+ 006) | ", "NFL 05: ", "(Peacock 008) | ",
     * "PPV EVENT 02: ", "TC+ 1: "): a short label, a space, a slot number, then ":" or "|". Matched by
     * shape rather than a list of networks, so new slot families are covered too.
     */
    private val slotLabel = Regex("""^\(?[A-Za-z][A-Za-z0-9+ ]{0,15}?\s\d{1,3}\s*\)?\s*[:|]\s*""")

    /** The name without its slot label, for display; unchanged if nothing would be left. */
    fun withoutSlotLabel(name: String): String = slotLabel.replace(name, "").trim().ifEmpty { name }

    private val trailingBracket = Regex("""^(.*\S)\s*\(([^()]*)\)\s*$""")
    private val word = Regex("""[\p{L}\p{N}_]+""")

    /**
     * Drops a trailing "(…)" that only repeats the name before it — "Sunday NFL Countdown (Sunday NFL
     * Countdown)", "Grand Valley State vs UW_Parkside _ Women`s (Grand Valley vs UW_Parkside)" — i.e.
     * every word in the brackets already appears earlier. Brackets that add something stay:
     * "(Mets Broadcast)", "(Home)", "(ESP)".
     */
    fun withoutRepeatedBracket(name: String): String {
        val match = trailingBracket.matchEntire(name) ?: return name
        val (before, inside) = match.destructured
        val insideWords = word.findAll(inside.lowercase()).map { it.value }.toList()
        if (insideWords.isEmpty()) return name
        val beforeWords = word.findAll(before.lowercase()).map { it.value }.toSet()
        return if (insideWords.all { it in beforeWords }) before.trim() else name
    }

    fun classify(channel: Channel, now: ZonedDateTime): Event {
        val name = channel.name
        val rest = (bracketSlot.matchEntire(name) ?: numberedSlot.matchEntire(name))?.groupValues?.get(1)
            ?: return Event(Status.NOT_EVENT, null)
        val text = rest.trim()
        if (text.isEmpty()) return Event(Status.EMPTY, null)

        bracketTime.find(text)?.let { m ->
            val (y, mo, d, h, mi) = m.destructured
            if (y.toInt() >= 2090) return Event(Status.EMPTY, null)
            val start = LocalDateTime.of(y.toInt(), mo.toInt(), d.toInt(), h.toInt(), mi.toInt()).atZone(EASTERN)
            return Event(statusAt(start, now), start)
        }
        val start = timeThenDate.find(text)?.let { m ->
            val (h, mi, ampm, mon, d) = m.destructured
            dateNearNow(month(mon), d.toInt(), hour(h, ampm), mi.toInt(), now)
        } ?: atDateTime.find(text)?.let { m ->
            val (mon, d, h, mi, ampm) = m.destructured
            dateNearNow(month(mon), d.toInt(), hour(h, ampm), mi.toInt(), now)
        } ?: dottedDate.find(text)?.let { m ->
            val (mo, d, h, mi, ampm) = m.destructured
            dateNearNow(Month.of(mo.toInt()), d.toInt(), hour(h, ampm), mi.toInt(), now)
        } ?: slashDate.find(text)?.let { m ->
            val (mo, d, h, mi, ampm) = m.destructured
            dateNearNow(Month.of(mo.toInt()), d.toInt(), hour(h, ampm), mi.toInt(), now)
        }
        return if (start == null) Event(Status.TIME_UNKNOWN, null) else Event(statusAt(start, now), start)
    }

    private fun statusAt(start: ZonedDateTime, now: ZonedDateTime): Status = when {
        start.isBefore(now.minus(ENDED_AFTER)) -> Status.ENDED
        start.isAfter(now.plus(SHOW_AHEAD)) -> Status.LATER
        else -> Status.CURRENT
    }

    private fun month(abbrev: String): Month? =
        Month.entries.firstOrNull { it.name.startsWith(abbrev.uppercase(Locale.US).take(3)) }

    private fun hour(h: String, ampm: String): Int {
        val base = h.toInt() % 12
        return if (ampm.equals("PM", ignoreCase = true)) base + 12 else base
    }

    /** Names without a year: pick the year that puts the date closest to now. */
    private fun dateNearNow(month: Month?, day: Int, hour: Int, minute: Int, now: ZonedDateTime): ZonedDateTime? {
        if (month == null || day !in 1..31) return null
        val nowEastern = now.withZoneSameInstant(EASTERN)
        return (nowEastern.year - 1..nowEastern.year + 1)
            .mapNotNull { year ->
                // Feb 29 in a non-leap year etc. just isn't a candidate year.
                runCatching { LocalDateTime.of(year, month, day, hour, minute).atZone(EASTERN) }.getOrNull()
            }
            .minByOrNull { Duration.between(it, nowEastern).abs() }
    }
}
