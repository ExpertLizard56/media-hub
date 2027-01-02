package app.tv.model

/** What On Demand has: movies and shows. */
enum class TitleKind { MOVIE, SERIES }

/** A movie or show as a poster row shows it. [id] is the Media Hub's ("movie:603"). */
data class Title(
    val id: String,
    val kind: TitleKind,
    val name: String,
    val poster: String? = null,
    val background: String? = null,
    val description: String? = null,
    val genres: List<String> = emptyList(),
    /** Out of ten, as it came ("8.3"). */
    val rating: String? = null,
    /** "1995", or a show's years ("2008–2013"). */
    val year: String? = null,
)

/** One episode of a show. [id] is what versions are asked for by ("show:1396:1:2"). */
data class Episode(
    val id: String,
    val season: Int,
    val number: Int,
    val name: String?,
    val overview: String? = null,
    val still: String? = null,
    /** When it came out, in epoch ms; null if it isn't known. */
    val released: Long? = null,
) {
    val code: String get() = "S$season E$number"

    fun isOut(now: Long): Boolean = released == null || released <= now
}

/** A title's own page: [title] with whatever its page adds, and a show's episodes in order. */
data class TitleDetails(
    val title: Title,
    val runtime: String? = null,
    val cast: List<String> = emptyList(),
    val episodes: List<Episode> = emptyList(),
    /** Its trailer's address on YouTube. */
    val trailer: String? = null,
) {
    val seasons: List<Int> get() = episodes.map { it.season }.distinct()

    /** The episode after [episode] that's out; specials (season 0) don't lead into the show. */
    fun after(episode: Episode, now: Long): Episode? {
        val at = episodes.indexOfFirst { it.id == episode.id }
        if (at < 0) return null
        return episodes.getOrNull(at + 1)
            ?.takeIf { it.isOut(now) && (it.season == 0) == (episode.season == 0) }
    }
}

/** One file a movie or episode can be played from, as the hub describes it. */
data class Version(
    val name: String,
    val details: String,
    val url: String,
    /** The same for the same kind of file of each episode: the next episode carries on with it. */
    val group: String? = null,
)

/** A row of posters; [key] is the hub's id for it. Its titles are fetched as it's shown. */
data class CatalogRow(
    val key: String,
    val name: String,
    val kind: TitleKind,
)

/** What's part way through: a movie, or a show at one of its episodes. */
data class WatchPoint(
    val title: Title,
    val episode: Episode?,
    val positionMs: Long,
    val durationMs: Long,
    /** When it was last watched, epoch ms. */
    val at: Long,
    /** The kind of file it was on ([Version.group]), so it carries on with it. */
    val group: String? = null,
) {
    /** How far in, 0 to 1. */
    val fraction: Float get() = if (durationMs > 0) (positionMs.toFloat() / durationMs).coerceIn(0f, 1f) else 0f
}
