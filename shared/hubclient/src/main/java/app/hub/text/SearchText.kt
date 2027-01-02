package app.hub.text

import java.text.Normalizer
import java.util.Locale

/**
 * How names are compared for search and sorting, the same in every app: lower case, accents off,
 * punctuation as spaces ("Beyoncé" finds "beyonce", "Mr. Brightside" finds "mr brightside",
 * "A&E" is "a e"), except a dot between digits, which stays: channel numbers ("3.1") must still
 * match. A leading "The " is ignored for sorting ("The Killers" under K).
 */
object SearchText {
    fun fold(text: String): String = Normalizer.normalize(text, Normalizer.Form.NFD)
        .replace(MARKS, "")
        .lowercase(Locale.ROOT)
        .replace(NOT_WORD, " ")
        .trim()

    fun sortKey(text: String): String = fold(text).removePrefix("the ")

    /** The words of a search, folded: every one must be found for something to match. */
    fun words(query: String): List<String> = fold(query).split(' ').filter { it.isNotEmpty() }

    /**
     * True if every one of [words] starts a word in [folded] (already [fold]ed): "brig" finds
     * "Mr. Brightside", but single letters don't match anywhere inside a name ("b y o" is B.Y.O.B.,
     * not "Bad Company", which just contains a b, a y and an o: Oct 11).
     */
    fun matches(folded: String, words: List<String>): Boolean {
        val padded = " $folded"
        return words.all { padded.contains(" $it") }
    }

    private val MARKS = Regex("\\p{M}+")

    // A run of anything but letters and digits; a single dot between two digits isn't one.
    private val NOT_WORD = Regex("(?!(?<=\\p{N})\\.(?=\\p{N}))[^\\p{L}\\p{N}]+")
}
