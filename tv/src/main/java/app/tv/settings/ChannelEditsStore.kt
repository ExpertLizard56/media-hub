package app.tv.settings

import android.content.Context
import androidx.core.content.edit

/** Channel numbers and names changed on this box, by channel id. */
class ChannelEditsStore(context: Context) {
    private val prefs = context.getSharedPreferences("channel_edits", Context.MODE_PRIVATE)

    data class Edits(val numbers: Map<String, Int> = emptyMap(), val names: Map<String, String> = emptyMap())

    fun load() = Edits(
        numbers = read(KEY_NUMBERS).mapNotNull { (id, value) -> value.toIntOrNull()?.let { id to it } }.toMap(),
        names = read(KEY_NAMES).toMap(),
    )

    fun save(edits: Edits) {
        prefs.edit {
            putStringSet(KEY_NUMBERS, edits.numbers.map { (id, n) -> id + SEP + n }.toSet())
            putStringSet(KEY_NAMES, edits.names.map { (id, name) -> id + SEP + name }.toSet())
        }
    }

    /**
     * The hash of the numbers file last applied on this box (`repository/ChannelNumbersFile`): a file
     * whose contents still hash to this isn't applied again, so numbers set by hand afterwards stay.
     */
    fun appliedNumbersFile(): String? = prefs.getString(KEY_NUMBERS_FILE, null)

    fun saveAppliedNumbersFile(hash: String) = prefs.edit { putString(KEY_NUMBERS_FILE, hash) }

    private fun read(key: String): List<Pair<String, String>> =
        prefs.getStringSet(key, null).orEmpty().mapNotNull { entry ->
            val i = entry.indexOf(SEP)
            if (i <= 0) null else entry.substring(0, i) to entry.substring(i + 1)
        }

    private companion object {
        const val KEY_NUMBERS = "numbers"
        const val KEY_NAMES = "names"

        /** The numbers file last applied on this box, by its hash. */
        const val KEY_NUMBERS_FILE = "numbers_file"

        /** Unit separator: can't be typed into a channel name. */
        const val SEP = '\u001F'
    }
}
