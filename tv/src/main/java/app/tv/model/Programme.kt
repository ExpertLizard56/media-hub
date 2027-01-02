package app.tv.model

import java.time.Instant

/** One guide entry: what a channel is showing between [start] and [end]. */
data class Programme(
    /** [Channel.id] of the channel it airs on. */
    val channelId: String,
    val title: String,
    val start: Instant,
    val end: Instant,
    val description: String?,
    /** Which episode, when the guide says: "S14 E7 · Hailee Steinfeld; Daniel Kaluuya" (see [episodeLabel]). */
    val episode: String? = null,
) {
    fun isOnAt(time: Instant) = !time.isBefore(start) && time.isBefore(end)
}

/**
 * An episode as every source gives it: "S14 E7 · Title", "S14 E7", or the episode's title alone;
 * null if there's nothing to say.
 */
fun episodeLabel(season: Int?, number: Int?, title: String?): String? {
    val code = if (season != null && number != null) "S$season E$number" else null
    return listOfNotNull(code, title?.trim()?.ifEmpty { null }).joinToString(" · ").ifEmpty { null }
}
