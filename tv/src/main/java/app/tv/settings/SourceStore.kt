package app.tv.settings

import android.content.Context
import androidx.core.content.edit

/** Settings, HDHomeRun: a tuner, either on the home network itself or through the Media Hub. */
data class Tuner(val url: String, val throughHub: Boolean)

/**
 * The ways of getting channels other than an Xtream Codes login (CredentialStore), each named by
 * its method so the app reads the same for anyone (Oct 12): an HDHomeRun tuner and
 * an M3U playlist link. Also whether the Media Hub gives this device its movies and shows.
 */
class SourceStore(context: Context) {
    private val prefs = context.getSharedPreferences("sources", Context.MODE_PRIVATE)

    var tuner: Tuner?
        get() = prefs.getString(KEY_TUNER, null)?.let { Tuner(it, prefs.getBoolean(KEY_TUNER_HUB, false)) }
        set(value) = prefs.edit {
            if (value == null) {
                remove(KEY_TUNER)
                remove(KEY_TUNER_HUB)
            } else {
                putString(KEY_TUNER, value.url)
                putBoolean(KEY_TUNER_HUB, value.throughHub)
            }
        }

    var playlist: String?
        get() = prefs.getString(KEY_PLAYLIST, null)
        set(value) = prefs.edit { if (value == null) remove(KEY_PLAYLIST) else putString(KEY_PLAYLIST, value) }

    /** Whether the Media Hub gave this device its movies and shows when last asked, so search has them from the start. */
    var onDemand: Boolean
        get() = prefs.getBoolean(KEY_ON_DEMAND, false)
        set(value) = prefs.edit { putBoolean(KEY_ON_DEMAND, value) }

    /**
     * Whether a device from before these settings has been carried over: it had the antenna through
     * the hub without asking, and keeps it (saved here as its tuner) rather than losing its channels.
     */
    var carriedOver: Boolean
        get() = prefs.getBoolean(KEY_CARRIED_OVER, false)
        set(value) = prefs.edit { putBoolean(KEY_CARRIED_OVER, value) }

    private companion object {
        const val KEY_TUNER = "tuner"
        const val KEY_TUNER_HUB = "tuner_through_hub"
        const val KEY_PLAYLIST = "playlist"
        const val KEY_ON_DEMAND = "on_demand"
        const val KEY_CARRIED_OVER = "carried_over"
    }
}
