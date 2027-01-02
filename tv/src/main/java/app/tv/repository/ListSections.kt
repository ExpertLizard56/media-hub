package app.tv.repository

import app.tv.model.Channel

/**
 * The runs the channel list is split into, in display (and zapping) order: television —
 * entertainment, news and local stations — first, then everything sports together at the bottom
 * ([isSports]).
 */
enum class SectionKind(val title: String, val isNetwork: Boolean, val isSports: Boolean = false) {
    /** Copies of the channels marked as favourites, at the top; each also stays in its own section. */
    FAVORITES("Favorites", false),

    /** One section per category made on this device (Settings, Categories), titled with its name: copies, like Favorites. */
    CUSTOM("Category", true),

    /** The same, made to be listed under Sports. */
    CUSTOM_SPORTS("Category", true, isSports = true),
    ENTERTAINMENT_NETWORKS("Entertainment", true),

    /** One section per show split out of its category ([Shows]), titled with the show's name. */
    SHOW_FEEDS("Shows", true),
    NEWS_NETWORKS("News", true),

    /** Local broadcast stations ([Locals]). */
    LOCALS("Locals", true),
    SPORTS_NETWORKS("Sports Networks", true, isSports = true),
    LIVE_EVENTS("Live Events", false, isSports = true),
    UPCOMING_EVENTS("Upcoming Events", false, isSports = true),
    EVENT_FEEDS("Event Feeds", false, isSports = true),
    ;

    /** A category made on this device (Television or Sports). */
    val isCustom: Boolean get() = this == CUSTOM || this == CUSTOM_SPORTS
}

/** One run of the list: [size] channels from [start], labelled [title] in the sidebar. */
data class Section(val kind: SectionKind, val start: Int, val size: Int, val title: String = kind.title) {
    val end get() = start + size
}

/**
 * Sorts an always-on network into sports, entertainment or news, from the provider's own
 * category (and, for sports, whether the category is event-driven or the channel is in a league).
 */
object NetworkKinds {
    fun kindOf(channel: Channel, eventCategories: Set<String>, localCategories: Set<String> = emptySet()): SectionKind {
        val category = channel.group.orEmpty()
        return when {
            // First: a local station is local even when its name mentions a team or league.
            category in localCategories -> SectionKind.LOCALS

            category.contains("News", ignoreCase = true) -> SectionKind.NEWS_NETWORKS

            category.contains("Sport", ignoreCase = true) ||
                category in eventCategories ||
                SportsGrouping.classify(channel) != null -> SectionKind.SPORTS_NETWORKS

            else -> SectionKind.ENTERTAINMENT_NETWORKS
        }
    }
}
