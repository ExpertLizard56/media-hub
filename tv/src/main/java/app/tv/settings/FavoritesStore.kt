package app.tv.settings

import android.content.Context
import androidx.core.content.edit

/** The channels marked as favourites on this box, by channel id, in the order they're listed. */
class FavoritesStore(context: Context) {
    private val prefs = context.getSharedPreferences("favorites", Context.MODE_PRIVATE)

    fun load(): List<String> = prefs.getString(KEY_ORDER, null)?.split('\n')?.filter { it.isNotEmpty() }
        // The first build kept them as an unordered set.
        ?: prefs.getStringSet(LEGACY_KEY, null)?.sorted().orEmpty()

    fun save(ids: List<String>) {
        prefs.edit {
            putString(KEY_ORDER, ids.joinToString("\n"))
            remove(LEGACY_KEY)
        }
    }

    private companion object {
        const val KEY_ORDER = "order"
        const val LEGACY_KEY = "channel_ids"
    }
}
