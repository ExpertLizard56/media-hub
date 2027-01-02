package app.tv.model

/**
 * The app's own channel shape. Every source translates into this on arrival;
 * nothing downstream ever sees a provider's response type.
 */
data class Channel(
    /** Globally unique: "<sourceId>:<source's own id>". */
    val id: String,
    /** Which [ContentSource] produced this channel, e.g. "xtream". */
    val sourceId: String,
    val name: String,
    /**
     * The channel's number, if it has one: the provider's, or for a broadcast channel (3.1) its
     * major number, for sorting; [numberLabel] then says how it's shown.
     */
    val number: Int?,
    val group: String?,
    val logoUrl: String?,
    /** Playable URL. May embed credentials, so never log it. */
    val streamUrl: String,
    /** Key used to look up guide data for this channel. */
    val guideId: String?,
    /**
     * The network or service the channel belongs to, when the provider's category lumps several
     * together ("Peacock & Paramount" → "Peacock"). Shown instead of the category; null otherwise.
     */
    val network: String? = null,
    /**
     * The country the provider marks the channel as from, as an ISO code ("US", "CA", "GB"), or
     * null if it doesn't say. Drives the per-country switches on the Categories screen.
     */
    val country: String? = null,
    /** A name given to the channel on this box; shown instead of the provider's, which rules still read. */
    val customName: String? = null,
    /**
     * The number as shown when it isn't a whole number: a broadcast channel's "3.1". Such numbers
     * are the station's own, so they're never renumbered or swapped on this box.
     */
    val numberLabel: String? = null,
) {
    /** The minor part of a broadcast number (the 1 of 3.1), for sorting; 0 otherwise. */
    val minorNumber: Int get() = numberLabel?.substringAfter('.', "")?.toIntOrNull() ?: 0
}
