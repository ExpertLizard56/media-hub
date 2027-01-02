package app.tv.settings

import android.content.Context
import androidx.core.content.edit

/** A category made on this device: its name, channel ids in order, and whether it's under Sports. */
data class CustomCategory(val name: String, val ids: List<String>, val sports: Boolean = false)

/**
 * Categories made on this device (Settings, Categories; Oct 3): each a name and its
 * channels, by channel id, in the order they're listed, and its half. Kept one per line,
 * "name<TAB>id,id,…<TAB>sports" (the last missing: Television).
 */
class CustomCategoriesStore(context: Context) {
    private val prefs = context.getSharedPreferences("custom_categories", Context.MODE_PRIVATE)

    fun load(): List<CustomCategory> =
        prefs.getString(KEY, null).orEmpty().lines().filter { it.isNotBlank() }.map { line ->
            val parts = line.split('\t')
            CustomCategory(
                parts[0],
                parts.getOrElse(1) { "" }.split(',').filter { it.isNotEmpty() },
                parts.getOrNull(2) == SPORTS,
            )
        }

    fun save(categories: List<CustomCategory>) {
        prefs.edit {
            putString(
                KEY,
                categories.joinToString(
                    "\n",
                ) { c -> c.name + "\t" + c.ids.joinToString(",") + if (c.sports) "\t" + SPORTS else "" },
            )
        }
    }

    private companion object {
        const val KEY = "categories"
        const val SPORTS = "sports"
    }
}
