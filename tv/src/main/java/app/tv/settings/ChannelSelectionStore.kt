package app.tv.settings

import android.content.Context
import androidx.core.content.edit

/**
 * Which groups and channels this box shows, stored on the device as three id sets.
 * The rules for combining them live in the repository's ChannelSelection.
 */
class ChannelSelectionStore(context: Context) {
    private val prefs = context.getSharedPreferences("channel_selection", Context.MODE_PRIVATE)

    data class Saved(
        /** Group keys ("cat:…", "league:…") switched on. null = never curated: everything shows. */
        val visibleGroups: Set<String>?,
        val hiddenChannels: Set<String>,
        val shownChannels: Set<String>,
    )

    fun load() = Saved(
        visibleGroups = prefs.getStringSet(KEY_VISIBLE_GROUPS, null)?.toSet()
            // Builds before Sep 27 stored bare category names.
            ?: prefs.getStringSet(LEGACY_KEY_VISIBLE_CATEGORIES, null)?.mapTo(HashSet()) { "cat:$it" },
        hiddenChannels = prefs.getStringSet(KEY_HIDDEN_CHANNELS, null)?.toSet().orEmpty(),
        shownChannels = prefs.getStringSet(KEY_SHOWN_CHANNELS, null)?.toSet().orEmpty(),
    )

    /** Groups switched on once, automatically, when their source's channels first appeared. */
    fun autoShownGroups(): Set<String> = prefs.getStringSet(KEY_AUTO_SHOWN, null)?.toSet().orEmpty()

    fun addAutoShownGroups(keys: Set<String>) {
        prefs.edit { putStringSet(KEY_AUTO_SHOWN, autoShownGroups() + keys) }
    }

    fun save(saved: Saved) {
        prefs.edit {
            remove(LEGACY_KEY_VISIBLE_CATEGORIES)
            if (saved.visibleGroups == null) {
                remove(KEY_VISIBLE_GROUPS)
            } else {
                putStringSet(KEY_VISIBLE_GROUPS, saved.visibleGroups.toSet())
            }
            putStringSet(KEY_HIDDEN_CHANNELS, saved.hiddenChannels.toSet())
            putStringSet(KEY_SHOWN_CHANNELS, saved.shownChannels.toSet())
            // The first build kept switched-off countries instead (Sep 27, never shipped past this box).
            remove(LEGACY_KEY_BLOCKED_COUNTRIES)
            // Country switches are gone (Oct 3).
            remove(KEY_ENABLED_COUNTRIES)
        }
    }

    private companion object {
        const val KEY_VISIBLE_GROUPS = "visible_groups"
        const val LEGACY_KEY_VISIBLE_CATEGORIES = "visible_categories"
        const val KEY_HIDDEN_CHANNELS = "hidden_channels"
        const val KEY_SHOWN_CHANNELS = "shown_channels"
        const val KEY_ENABLED_COUNTRIES = "enabled_countries"
        const val KEY_AUTO_SHOWN = "auto_shown_groups"
        const val LEGACY_KEY_BLOCKED_COUNTRIES = "blocked_countries"
    }
}
