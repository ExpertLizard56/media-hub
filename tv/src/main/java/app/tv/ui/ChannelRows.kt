package app.tv.ui

import app.tv.model.Channel
import app.tv.model.Programme
import app.tv.repository.EventSchedule
import app.tv.repository.GuideTitles
import app.tv.repository.Section
import app.tv.repository.SectionKind
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/** Event timing for a channel as the person sees it, or null for an ordinary channel. */
fun eventLabel(channel: Channel): String? = eventLabel(EventSchedule.classify(channel, ZonedDateTime.now()))

/**
 * Why an event slot is or isn't in the channel list. Times are shown in the box's own time zone.
 * "Starts …" matters: before kickoff a slot shows its TV station's regular programming
 * (local news, Meet the Press), which otherwise looks like the wrong channel.
 */
fun eventLabel(event: EventSchedule.Event): String? {
    val start = event.start?.withZoneSameInstant(ZoneId.systemDefault())
    val now = ZonedDateTime.now()
    fun time() = start!!.format(if (start.toLocalDate() == now.toLocalDate()) TIME else DAY_TIME)
    return when (event.status) {
        EventSchedule.Status.NOT_EVENT -> null
        EventSchedule.Status.EMPTY -> "Empty slot · hidden"
        EventSchedule.Status.ENDED -> "Finished ${time()} · hidden"
        EventSchedule.Status.LATER -> "Starts ${time()} · hidden until nearer the time"
        EventSchedule.Status.CURRENT -> if (start!!.isAfter(now)) "Starts ${time()}" else "On now · started ${time()}"
        EventSchedule.Status.TIME_UNKNOWN -> "Time unknown"
    }
}

/** True when a listed event hasn't started yet: the slot may show its station's regular programming, or nothing. */
fun notStartedYet(channel: Channel): Boolean = upcomingStart(channel) != null

/** When a listed event that hasn't started yet starts, or null if it isn't one. */
fun upcomingStart(channel: Channel): ZonedDateTime? {
    val now = ZonedDateTime.now()
    val event = EventSchedule.classify(channel, now)
    return event.start?.takeIf { event.status == EventSchedule.Status.CURRENT && it.isAfter(now) }
}

internal val TIME = DateTimeFormatter.ofPattern("h:mm a", Locale.US)

private val DAY_TIME = DateTimeFormatter.ofPattern("EEE MMM d, h:mm a", Locale.US)

/** The channel name as shown on screen: without slot labels ("(ESPN+ 006) | ") or date/time text, which are shown as a logo and a label instead. */
fun displayName(channel: Channel): String = channel.customName ?: cleanNames.getOrPut(channel.name) {
    EventSchedule.withoutRepeatedBracket(EventSchedule.withoutSlotLabel(EventSchedule.withoutTime(channel.name)))
}

/** Provider names cleaned up for display, by name: a few patterns each, and every row asks on every redraw. */
private val cleanNames = ConcurrentHashMap<String, String>()

/** The channel number as shown on screen; hidden for event slots, whose numbers mean nothing. */
fun displayNumber(channel: Channel): String? =
    channelNumberLabel(channel).takeUnless { EventSchedule.isEventSlot(channel.name) }

/** A channel number as shown anywhere on screen: "#149", so it reads as a channel number (Sep 28). */
fun channelNumberLabel(number: Int): String = "#$number"

/** [channel]'s number as shown ("#149", or a broadcast channel's "#3.1"), or null if it has none. */
fun channelNumberLabel(channel: Channel): String? =
    channel.numberLabel?.let { "#$it" } ?: channel.number?.let(::channelNumberLabel)

internal val WEEKDAY = DateTimeFormatter.ofPattern("EEEE", Locale.US)
internal val SHORT_WEEKDAY = DateTimeFormatter.ofPattern("EEE", Locale.US)

/** A guide title worth showing, or null for a placeholder (see [GuideTitles]). */
private fun guideTitle(programme: Programme, channel: Channel): String? = GuideTitles.informative(
    programme.title,
    channel.name,
)

/**
 * One channel-list row, worked out once when the list is built. Rows used to re-run the
 * event-name parsing on every recomposition, which made scrolling choppy (Sep 27: 15 → 70 ms
 * a frame on the Onn box), so the composable only draws these strings.
 */
data class ChannelRow(
    val channel: Channel,
    val title: String,
    /** Channel number, or an upcoming event's start time. */
    val leftTop: String,
    /** "Today" / weekday under an upcoming event's start time. */
    val leftBottom: String?,
    val subtitle: String?,
    /** The row's guide cells, left to right, within the list's [GuideWindow]. */
    val guide: List<GuideCell> = emptyList(),
    /** An always-on network, whose now-playing line is in the guide next to it. */
    val isNetwork: Boolean = false,
    /** For events and event feeds, what's shown beside the channel instead of a guide. */
    val event: EventCard? = null,
    /** Shown above the guide while the channel itself is highlighted, and on the playing banner: what's on it now. */
    val details: GuideCell? = null,
    /** What follows the programme on now ("Next: … at 8:34 PM"), for the playing banner. */
    val upNext: String? = null,
    /** Marked as a favourite: drawn with a heart. */
    val favorite: Boolean = false,
    /** Unique in the list: a channel appears twice when it's a favourite (Favorites, and its own section). */
    val key: String = channel.id,
) {
    /** The channel column's second line: networks leave theirs to the guide. */
    val subtitleInList: String? get() = subtitle.takeUnless { isNetwork && guide.isNotEmpty() }
}

fun channelRows(
    channels: List<Channel>,
    /** The list's runs; decides which rows are networks, upcoming events or event feeds. */
    sections: List<Section> = emptyList(),
    /** What an ordinary channel is showing now, from the guide, if known. */
    nowPlaying: (Channel) -> Programme? = { null },
    /** The next programme, for networks with nothing listed right now. */
    nextUp: (Channel) -> Programme? = { null },
    /** Every listing the guide has for a channel. */
    programmes: (Channel) -> List<Programme> = { emptyList() },
    isFavorite: (Channel) -> Boolean = { false },
): List<ChannelRow> {
    val now = ZonedDateTime.now()
    val nowInstant = now.toInstant()
    val today = now.toLocalDate()
    val zone = ZoneId.systemDefault()
    // A copy in Favorites looks like the channel does in its own section (guide, or event card).
    val ownKind = ownKinds(channels, sections)
    val listedIn = listedKinds(channels, sections)
    val customTitle = customTitles(channels, sections)
    return channels.mapIndexed { index, channel ->
        val inFavorites = listedIn[index] == SectionKind.FAVORITES
        val inCustom = listedIn[index]?.isCustom == true
        val kind = if (inFavorites || inCustom) ownKind[channel.id] else listedIn[index]
        val event = EventSchedule.classify(channel, now)
        val start = event.start?.withZoneSameInstant(zone)
        // An upcoming event's start, which is also what its number column shows.
        val upcomingStart = start.takeIf { kind == SectionKind.UPCOMING_EVENTS }
        val isSlot = event.status != EventSchedule.Status.NOT_EVENT
        val name = displayName(channel)
        // An event (or event feed) gets a card; a network gets its guide and what's on it.
        val card = eventCard(kind, event, now)
        val current = if (card == null) nowPlaying(channel) else null
        val next = if (card == null && current == null) nextUp(channel) else null
        val listings = if (card == null) programmes(channel) else emptyList()
        ChannelRow(
            channel = channel,
            title = name,
            leftTop = upcomingStart?.format(TIME) ?: channelNumberLabel(channel)?.takeUnless { isSlot }.orEmpty(),
            leftBottom = upcomingStart?.let { if (it.toLocalDate() == today) "Today" else it.format(WEEKDAY) },
            subtitle = subtitle(channel, card, current, next, zone),
            guide = if (card == null) guideCells(channel, listings, nowInstant) else emptyList(),
            event = card,
            details = channelDetails(channel, name, card, current, next),
            upNext = nextAfter(current, listings, channel, zone),
            isNetwork = kind?.isNetwork == true || (kind == null && !isSlot),
            favorite = isFavorite(channel),
            key = rowKey(channel, inFavorites, inCustom, customTitle[index]),
        )
    }
}

/** Each channel's kind in its own section (not a Favorites or custom-category copy), by channel id. */
private fun ownKinds(channels: List<Channel>, sections: List<Section>): Map<String, SectionKind> {
    val ownKind = HashMap<String, SectionKind>()
    for (section in sections) {
        if (section.kind == SectionKind.FAVORITES || section.kind.isCustom) continue
        for (i in section.start until section.end) ownKind.putIfAbsent(channels[i].id, section.kind)
    }
    return ownKind
}

/** Which section each row is in, by index (sections are consecutive runs of the list). */
private fun listedKinds(channels: List<Channel>, sections: List<Section>): Array<SectionKind?> {
    val listedIn = arrayOfNulls<SectionKind>(channels.size)
    for (section in sections) for (i in section.start until section.end) listedIn[i] = section.kind
    return listedIn
}

/** A category made on this device, by name, for its rows' keys. */
private fun customTitles(channels: List<Channel>, sections: List<Section>): Array<String?> {
    val customTitle = arrayOfNulls<String>(channels.size)
    for (section in sections) {
        if (!section.kind.isCustom) continue
        for (i in section.start until section.end) customTitle[i] = section.title
    }
    return customTitle
}

/**
 * The channel column's second line: an event's where it's from, a network's what's on now (or
 * next), or null.
 */
private fun subtitle(channel: Channel, card: EventCard?, current: Programme?, next: Programme?, zone: ZoneId): String? =
    when {
        // Events: where it's from; when it's on is on the event card beside it.
        card != null -> sourceLabel(channel)

        // Networks: what's on now, or next — only when the guide says something useful; else blank.
        // "Next" only when nothing is scheduled now: a scheduled but uninformative programme
        // ("Week 3") means blank, not a jump to whatever filler follows it.
        current != null -> guideTitle(current, channel)?.let { "$it · until ${current.end.atZone(zone).format(TIME)}" }

        next != null -> guideTitle(next, channel)?.let { "Next: $it at ${next.start.atZone(zone).format(TIME)}" }

        else -> null
    }

/** What follows what's on now ("Next: … at 8:34 PM"), for the playing banner: the first listing after its end. */
private fun nextAfter(current: Programme?, listings: List<Programme>, channel: Channel, zone: ZoneId): String? {
    val after = current?.let { c -> listings.firstOrNull { !it.start.isBefore(c.end) } } ?: return null
    return guideTitle(after, channel)?.let { "Next: $it at ${after.start.atZone(zone).format(TIME)}" }
}

/** A row's key, unique in the list: a Favorites or custom-category copy has its own, so both can be shown. */
private fun rowKey(channel: Channel, inFavorites: Boolean, inCustom: Boolean, customTitle: String?): String = when {
    inFavorites -> "fav:${channel.id}"
    inCustom -> "custom:$customTitle:${channel.id}"
    else -> channel.id
}

/**
 * What's on [channel] now, for the details area: the programme on now (title, time, description);
 * or, for an event, its name, when, and where it's from; or what's next, or that there's no guide.
 * A placeholder title ("NFL RedZone : Week 3") shows the channel's name instead.
 */
internal fun channelDetails(
    channel: Channel,
    name: String,
    card: EventCard?,
    current: Programme?,
    next: Programme?,
): GuideCell {
    fun time(t: Instant) = t.atZone(ZoneId.systemDefault()).format(TIME)
    return when {
        card != null -> GuideCell(
            0,
            name,
            listOfNotNull(card.line1, card.line2).joinToString(" · "),
            sourceLabel(channel),
        )

        current != null -> GuideCell(
            current.start.epochSecond,
            guideTitle(current, channel) ?: name,
            "${time(current.start)} – ${time(current.end)}",
            current.description?.takeIf { it.isNotBlank() },
            endSecond = current.end.epochSecond,
            episode = current.episode,
        )

        next != null -> GuideCell(0, name, guideTitle(next, channel)?.let { "Next: $it at ${time(next.start)}" })

        else -> GuideCell(0, name, "No guide info")
    }
}

/** An event row's card: a status badge and when it's on, instead of a guide timeline. */
data class EventCard(val badge: String, val badgeKind: BadgeKind, val line1: String, val line2: String? = null)

enum class BadgeKind { LIVE, SOON, LATER, FEED }

/** Upcoming events count as starting soon inside this. */
private val SOON = Duration.ofMinutes(30)

internal fun eventCard(kind: SectionKind?, event: EventSchedule.Event, now: ZonedDateTime): EventCard? {
    if (kind == SectionKind.EVENT_FEEDS) return EventCard("FEED", BadgeKind.FEED, "Only live during events")
    if (event.status == EventSchedule.Status.NOT_EVENT) return null
    val start = event.start?.withZoneSameInstant(ZoneId.systemDefault())
        ?: return EventCard("LIVE", BadgeKind.LIVE, "Start time not listed")
    val time = start.format(TIME)
    return if (!start.isAfter(now)) {
        EventCard("LIVE", BadgeKind.LIVE, "Started $time", "${duration(Duration.between(start, now))} ago")
    } else {
        val until = Duration.between(now, start)
        val day = if (start.toLocalDate() == now.toLocalDate()) "Today" else start.format(WEEKDAY)
        EventCard(
            "IN ${duration(until).uppercase()}",
            if (until <= SOON) BadgeKind.SOON else BadgeKind.LATER,
            "$day at $time",
        )
    }
}

/** "45 min", "2 h", "2 h 15 min". */
internal fun duration(d: Duration): String {
    val minutes = d.toMinutes().coerceAtLeast(1)
    val h = minutes / 60
    val m = minutes % 60
    return when {
        h == 0L -> "$m min"
        m == 0L -> "$h h"
        else -> "$h h $m min"
    }
}
