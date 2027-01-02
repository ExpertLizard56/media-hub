package app.tv.ui

import app.tv.model.Channel
import app.tv.model.Programme
import app.tv.repository.GuideTitles
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import java.util.concurrent.ConcurrentHashMap

/** The stretch of time the guide shows: [minutes] from [start], a half hour boundary. */
data class GuideWindow(val start: Instant, val minutes: Int = 140, val nowMinute: Int = 0) {
    val end: Instant get() = start.plusSeconds(minutes * 60L)

    /** Half-hour marks inside the window, for the time header: minutes from [start], and the time. */
    val marks: List<Pair<Int, String>> get() {
        val zone = ZoneId.systemDefault()
        val first = start.atZone(zone).let { (30 - it.minute % 30) % 30 }
        return (first until minutes step 30).map { m ->
            val t = start.plusSeconds(m * 60L).atZone(zone)
            // Midnight is where a new day starts: it's named ("Tomorrow", "Thu") instead of "12:00 AM".
            m to if (t.hour == 0 && t.minute == 0) dayName(t.toLocalDate(), short = true) else t.format(TIME)
        }
    }

    /**
     * The day the guide starts on, when it's not today ("Tomorrow", "Thursday"), shown on its own
     * beside the times rather than squeezed in with one (Sep 29). Null for today.
     */
    val dayLabel: String? get() {
        val at = start.atZone(ZoneId.systemDefault())
        // Starting on midnight, the first time is already the day's name: once is enough (Oct 1).
        if (at.hour == 0 && at.minute == 0) return null
        val date = at.toLocalDate()
        return if (date == today) null else dayName(date, short = false)
    }

    /** [dayLabel] short, for a narrow guide (a phone held upright): "Tmrw", "Thu". */
    val dayLabelShort: String? get() {
        dayLabel ?: return null
        val date = start.atZone(ZoneId.systemDefault()).toLocalDate()
        return if (date == today.plusDays(1)) "Tmrw" else date.format(SHORT_WEEKDAY)
    }

    private val today: LocalDate get() = start.plusSeconds(nowMinute * 60L).atZone(ZoneId.systemDefault()).toLocalDate()

    private fun dayName(date: LocalDate, short: Boolean): String = when (date) {
        today -> "Today"
        today.plusDays(1) -> "Tomorrow"
        else -> date.format(if (short) SHORT_WEEKDAY else WEEKDAY)
    }

    /** The same window [minutes] later (earlier if negative); the now line moves the other way. */
    fun shifted(minutes: Int) = copy(start = start.plusSeconds(minutes * 60L), nowMinute = nowMinute - minutes)

    /** Whether the now line falls inside the window. */
    val showsNow: Boolean get() = nowMinute in 0..minutes

    companion object {
        /**
         * The guide at rest: from the half hour at or before now, like a cable box. It never shows
         * earlier than this (Sep 28: live TV, and the provider lists nothing before the
         * programme on now anyway). Always on a half hour, so the time marks sit in the same places;
         * the now line moves across instead.
         */
        fun at(now: Instant): GuideWindow {
            val start = halfHourAtOrBefore(now)
            return GuideWindow(start, nowMinute = Duration.between(start, now).toMinutes().toInt())
        }

        fun halfHourAtOrBefore(t: Instant): Instant {
            val minute = t.atZone(ZoneId.systemDefault()).minute
            return t.truncatedTo(ChronoUnit.MINUTES).minusSeconds((minute % 30) * 60L)
        }
    }
}

/**
 * One programme in a row's guide, whatever part of the day the guide shows: [id] is its start
 * (epoch seconds), and stays the same, so a focused box keeps its focus across refreshes. Where it
 * sits on screen comes from [placeGuide], so scrolling the guide doesn't rebuild the rows (Sep 28:
 * that took 2.3 s on the box, on every press that scrolled).
 */
class GuideCell(
    val id: Long,
    title: () -> String,
    time: () -> String?,
    val description: String? = null,
    /** When it ends (epoch seconds). */
    val endSecond: Long = 0,
    /** Which episode ("S14 E7 · Title"), shown above the description. */
    val episode: String? = null,
) {
    constructor(
        id: Long,
        title: String,
        time: String?,
        description: String? = null,
        endSecond: Long = 0,
        episode: String? = null,
    ) :
        this(id, { title }, { time }, description, endSecond, episode)

    // Worked out when first shown: a day's listings for every channel is ~10,000 boxes, and cleaning
    // up all their titles up front was most of the time a redraw took (Sep 28).
    val title: String by lazy(LazyThreadSafetyMode.PUBLICATION, title)
    val time: String? by lazy(LazyThreadSafetyMode.PUBLICATION, time)
}

/**
 * A guide box placed in the window: from [from] to [to] minutes in, clipped to the window (no width
 * outside it), and whether it's cut off by the window's left or right edge.
 */
data class PlacedCell(
    val cell: GuideCell,
    val from: Int,
    val to: Int,
    val startedEarlier: Boolean,
    val endsLater: Boolean,
) {
    val visible: Boolean get() = to > from
}

/**
 * A row's boxes placed in [window]: each exactly under its programme's times (never stretched, and
 * not before the box ahead of it ends, should listings overlap). With nothing in the window, one box
 * across it saying so comes first, so there's always something to highlight.
 */
internal fun placeGuide(cells: List<GuideCell>, window: GuideWindow): List<PlacedCell> {
    val start = window.start.epochSecond
    val end = window.end.epochSecond
    fun minute(second: Long) = ((second.coerceIn(start, end) - start) / 60).toInt()
    var at = 0
    val placed = cells.map { c ->
        val from = maxOf(minute(c.id), at)
        val to = maxOf(from, minute(c.endSecond))
        at = maxOf(at, to)
        PlacedCell(c, from, to, startedEarlier = c.id < start, endsLater = c.endSecond > end)
    }
    if (placed.any { it.visible }) return placed
    val title = if (cells.isEmpty()) "No guide info" else "Nothing listed now"
    return listOf(PlacedCell(GuideCell(start, title, null, endSecond = end), 0, window.minutes, false, false)) + placed
}

/**
 * A network's guide boxes: its listings from [now] on, in order (a placeholder title shows as an
 * empty box, see [GuideTitles]). Every listing is kept, so scrolling the guide never removes a box
 * from in front of the highlighted one — that rebuilt the row and the highlight fell to the sidebar
 * (Sep 27). Made once per fetched guide and reused (title clean-up is the costly part), only the
 * ended ones dropped each time.
 */
internal fun guideCells(channel: Channel, programmes: List<Programme>, now: Instant): List<GuideCell> {
    val key = channel.id + "\u0000" + channel.name
    val all = GuideCellCache[key]?.takeIf { it.first === programmes }?.second
        ?: programmes.sortedBy { it.start }.map { p ->
            GuideCell(
                id = p.start.epochSecond,
                title = { GuideTitles.informative(p.title, channel.name).orEmpty() },
                time = {
                    "${p.start.atZone(
                        ZoneId.systemDefault(),
                    ).format(TIME)} – ${p.end.atZone(ZoneId.systemDefault()).format(TIME)}"
                },
                description = p.description?.takeIf { it.isNotBlank() },
                endSecond = p.end.epochSecond,
                episode = p.episode,
            )
        }.also { GuideCellCache[key] = programmes to it }
    val nowSecond = now.epochSecond
    // What has already ended isn't shown. A guide kept over an outage held only ended ones.
    return if (all.none { it.endSecond <= nowSecond }) all else all.filter { it.endSecond > nowSecond }
}

/** Each channel's boxes, by the guide listings they were made from. */
private val GuideCellCache = ConcurrentHashMap<String, Pair<List<Programme>, List<GuideCell>>>()

/** The stretches of the window, in minutes, with no box: drawn as dim "No info" blocks. */
internal fun guideGaps(placed: List<PlacedCell>, minutes: Int): List<Pair<Int, Int>> {
    val gaps = ArrayList<Pair<Int, Int>>()
    var at = 0
    for (p in placed) {
        val from = p.from
        val to = p.to
        if (to <= from) continue
        if (from > at) gaps += at to from
        at = maxOf(at, to)
    }
    if (at < minutes) gaps += at to minutes
    return gaps
}

/**
 * The box Up or Down lands on in a row: the one on at [second] (the time the highlight was at), or
 * else the first one after it, or else the last one before it. Only boxes inside the window.
 */
internal fun guideCellAt(placed: List<PlacedCell>, second: Long): GuideCell? {
    val shown = placed.filter { it.visible }.map { it.cell }
    return shown.firstOrNull { it.id <= second && second < it.endSecond }
        ?: shown.firstOrNull { it.id > second }
        ?: shown.lastOrNull()
}
