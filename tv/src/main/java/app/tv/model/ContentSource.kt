package app.tv.model

/**
 * A place channels come from. Add a source by implementing this — never by adding
 * a branch to existing code. See CONVENTIONS.md, Adding a source.
 */
interface ContentSource {
    /** Short stable id, used as the prefix of [Channel.id] and in logs. */
    val sourceId: String

    /**
     * Categories this source brings are switched on the first time they appear, even on a box
     * already curated in Lineup (where new categories otherwise start off). For sources this box
     * set up itself (the antenna), not a provider's churning list.
     */
    val showNewGroups: Boolean get() = false

    /** What the source is called on screen, by its method as Settings names it ("Xtream Codes"). */
    val name: String

    /** Fetches the source's channels. Throws on failure; the repository decides what to do. */
    suspend fun channels(): List<Channel>

    /**
     * What's on for each of [channels] (all from this source) from now through the next
     * [GUIDE_HOURS] hours, keyed by [Channel.id]: an empty list when the source answered that it
     * has nothing for a channel, and no entry when it couldn't be asked (a failed request), so it's
     * asked again later. Sources with no guide return nothing.
     */
    suspend fun guide(channels: List<Channel>): Map<String, List<Programme>> = emptyMap()
}

/** How far ahead the guide always has listings (Sep 28). */
const val GUIDE_HOURS = 24L
