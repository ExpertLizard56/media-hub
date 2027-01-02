package app.tv.repository

import app.tv.model.Channel
import app.tv.model.ContentSource
import app.tv.model.Programme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.Instant
import java.util.concurrent.ConcurrentHashMap

/**
 * The guide's listings, by channel: what each channel's guide has said, when it was last asked,
 * and when a channel with none is worth asking again. [ChannelRepository] keeps one and asks it
 * what's on.
 */
internal class ChannelGuides(private val sources: () -> List<ContentSource>) {
    /** Each channel's guide listings, in start order, by channel id: the next day's, for the channels shown. */
    private val guide = ConcurrentHashMap<String, List<Programme>>()

    /** Channels the source had no guide for, and when to ask again (hourly, not every minute). */
    private val noGuideUntil = ConcurrentHashMap<String, Instant>()

    /** When each channel's guide was last fetched. */
    private val guideAskedAt = ConcurrentHashMap<String, Instant>()

    /** The listings the saved list's guide gave [id], shown at once while the provider is asked. */
    fun cached(id: String, programmes: List<Programme>) {
        guide.putIfAbsent(id, programmes.sortedBy { it.start })
    }

    /**
     * Makes sure [channels] have a day of guide listings ahead: fetches those never asked, with
     * nothing still to come, or reaching less than [GUIDE_REFILL_HOURS] ahead (those at most every
     * [GUIDE_REASK_HOURS], so a provider that lists less than a day isn't asked every minute).
     * Returns true if anything new arrived.
     */
    suspend fun refresh(channels: List<Channel>): Boolean = withContext(Dispatchers.IO) {
        val now = Instant.now()
        val stale = channels.filter { needsFetch(it, now) }
        if (stale.isEmpty()) return@withContext false
        val bySource = sources().associateBy { it.sourceId }
        var changed = false
        for ((sourceId, group) in stale.groupBy { it.sourceId }) {
            val source = bySource[sourceId] ?: continue
            val fetched = source.guide(group)
            for (ch in group) keep(ch, fetched[ch.id], now)
            changed = changed || fetched.isNotEmpty()
        }
        changed
    }

    /**
     * Whether [channel]'s guide should be asked for now: never asked, nothing still to come, or
     * reaching less than [GUIDE_REFILL_HOURS] ahead (those at most every [GUIDE_REASK_HOURS], so a
     * provider that lists less than a day isn't asked every minute).
     */
    private fun needsFetch(channel: Channel, now: Instant): Boolean {
        if (noGuideUntil[channel.id]?.isAfter(now) == true) return false
        val listed = guide[channel.id] ?: return true
        val reach = listed.maxOfOrNull { it.end } ?: return true
        if (!reach.isAfter(now)) return true
        return reach.isBefore(now.plusSeconds(GUIDE_REFILL_HOURS * 3600)) &&
            guideAskedAt[channel.id]?.isAfter(now.minusSeconds(GUIDE_REASK_HOURS * 3600)) != true
    }

    /**
     * Keeps what a source answered for [channel], asked at [now]. [programmes] null means the channel
     * wasn't in the answer: the request failed (no network, say), so ask again next refresh. It used
     * to count as "no guide" for an hour, which left the guide blank for an hour after an outage
     * (Sep 28). No programmes at all means the source has none: asked again in an hour.
     */
    private fun keep(channel: Channel, programmes: List<Programme>?, now: Instant) {
        if (programmes == null) return
        guideAskedAt[channel.id] = now
        if (programmes.isEmpty()) {
            noGuideUntil[channel.id] = now.plusSeconds(NO_GUIDE_RETRY_HOURS * 3600)
        } else {
            guide[channel.id] = programmes.sortedBy { it.start }
        }
    }

    /**
     * Whether [channel]'s guide has a real programme on right now. Not yet asked: trust its guide id.
     * Asked and empty, nothing current, or only a placeholder ("NBA League Pass" on League Pass
     * between games, see [GuideTitles]): no — so in an event category it lists as an event feed until
     * a real programme comes on.
     */
    fun hasRealProgrammeNow(channel: Channel, now: Instant): Boolean {
        if (channel.guideId.isNullOrBlank()) return false
        if (noGuideUntil.containsKey(channel.id)) return false
        val programmes = guide[channel.id] ?: return true
        val current = programmes.firstOrNull { it.isOnAt(now) } ?: return false
        return GuideTitles.informative(current.title, channel.name) != null
    }

    /** The next programme on [channel] when nothing is listed as on right now. */
    fun nextUp(channel: Channel, now: Instant = Instant.now()): Programme? =
        guide[channel.id]?.firstOrNull { it.start.isAfter(now) }

    /** Every listing cached for [channel], for the guide. */
    fun programmes(channel: Channel): List<Programme> = guide[channel.id].orEmpty()

    /** The programme on [channel] right now, if its guide says. */
    fun nowPlaying(channel: Channel, now: Instant = Instant.now()): Programme? =
        guide[channel.id]?.firstOrNull { it.isOnAt(now) }

    private companion object {
        /** A channel's guide is topped up once it reaches less than this many hours ahead. */
        const val GUIDE_REFILL_HOURS = 20L

        /** But no more often than this, per channel. */
        const val GUIDE_REASK_HOURS = 2L

        /** A channel the source has no guide for is asked again after this long. */
        const val NO_GUIDE_RETRY_HOURS = 1L
    }
}
