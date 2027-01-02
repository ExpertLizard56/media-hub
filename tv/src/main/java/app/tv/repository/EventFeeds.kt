package app.tv.repository

import app.tv.model.Channel

/**
 * Tells round-the-clock networks from event feeds: channels that aren't event slots by name, but
 * only carry something while an event is on (the MotoGP on-board and helicopter feeds, "Netflix
 * … Events Only", NBA League Pass feeds).
 *
 * The signal is the data, not the name: an event category is one where most channels are event
 * slots, worked out on every load so new or reshuffled categories are handled. A non-slot channel
 * in an event category is an event feed unless the provider gives it guide data. Channels in any
 * other category count as 24/7 — including guide-less loop channels like "24x7 Basic Mix".
 */
object EventFeeds {

    /** Categories where more than half the channels are event slots. */
    fun eventCategories(channels: List<Channel>): Set<String> = channels.groupBy { it.group }
        .filter { (group, list) ->
            group != null && list.count {
                EventSchedule.isEventSlot(
                    it.name,
                )
            } * 2 > list.size
        }
        .keys.filterNotNull().toSet()

    /**
     * [hasGuide]: whether the channel has real guide data — by default, whether it has a guide id;
     * the repository passes whether a real programme is on now (League Pass lists only
     * "NBA League Pass" between games, see [GuideTitles]).
     */
    fun isEventFeed(
        channel: Channel,
        eventCategories: Set<String>,
        hasGuide: Boolean = !channel.guideId.isNullOrBlank(),
    ): Boolean = !EventSchedule.isEventSlot(channel.name) && !hasGuide && channel.group in eventCategories
}
