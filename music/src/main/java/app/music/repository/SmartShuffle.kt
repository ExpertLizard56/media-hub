package app.music.repository

import app.music.settings.ListeningHistory
import kotlin.math.pow
import kotlin.random.Random

/**
 * The smart shuffle: still random, but leaning towards what's liked and played through, away from
 * what keeps being skipped and what was just heard, and now and then bringing back something not
 * heard in a while. Each song gets a weight ([weight]); the order is a weighted random draw
 * (each song's key is u^(1/weight) for a random u, highest first), so a heavier song tends to come
 * sooner without ever being certain to. Then no two songs by the same artist in a row where it can
 * be helped.
 */
object SmartShuffle {
    private const val HOUR = 3_600_000L
    private const val DAY = 24 * HOUR

    fun weight(entry: ListeningHistory.Entry?, liked: Boolean, now: Long): Double {
        var w = 1.0
        if (liked) w *= 2.5
        if (entry != null) {
            // Played through vs skipped: 1 for a song with no history, up to ~2 for one always
            // finished, down towards 0.2 for one always skipped.
            val finishing = (1.0 + entry.plays) / (1.0 + entry.plays + 2.0 * entry.skips)
            w *= (0.2 + 1.8 * finishing).coerceIn(0.2, 2.0)
            val since = now - entry.lastHeard
            w *= when {
                entry.lastHeard == 0L -> 1.0

                since < 2 * HOUR -> 0.15

                // just heard
                since < DAY -> 0.5

                since > 14 * DAY -> 1.4

                // not heard in a while: bring it back
                else -> 1.0
            }
        }
        return w.coerceAtLeast(0.01)
    }

    /**
     * The order to play [ids] in (indices into it), starting with [first] if given (the song
     * already playing). [artistOf] keeps one artist's songs apart; [liked] and [history] decide
     * the weights.
     */
    fun order(
        ids: List<String>,
        first: Int?,
        history: (String) -> ListeningHistory.Entry?,
        liked: (String) -> Boolean,
        artistOf: (String) -> String,
        now: Long = System.currentTimeMillis(),
        random: Random = Random.Default,
    ): List<Int> {
        val drawn = ids.indices
            .filter { it != first }
            .map { i -> i to random.nextDouble().pow(1.0 / weight(history(ids[i]), liked(ids[i]), now)) }
            .sortedByDescending { it.second }
            .map { it.first }
            .toMutableList()
        val order = ArrayList<Int>(ids.size)
        first?.let { order += it }
        // Spread artists: when the next one is by the artist just played, take the first later one
        // that isn't (looking only a little ahead, so the weights still mostly decide).
        while (drawn.isNotEmpty()) {
            val lastArtist = order.lastOrNull()?.let { artistOf(ids[it]) }.orEmpty()
            val pick = drawn.take(LOOK_AHEAD).indexOfFirst { lastArtist.isEmpty() || artistOf(ids[it]) != lastArtist }
            order += drawn.removeAt(if (pick >= 0) pick else 0)
        }
        return order
    }

    /** Which song a smart shuffle starts with. */
    fun first(
        ids: List<String>,
        history: (String) -> ListeningHistory.Entry?,
        liked: (String) -> Boolean,
        now: Long = System.currentTimeMillis(),
        random: Random = Random.Default,
    ): Int = order(ids, null, history, liked, { "" }, now, random).firstOrNull() ?: 0

    private const val LOOK_AHEAD = 6
}
