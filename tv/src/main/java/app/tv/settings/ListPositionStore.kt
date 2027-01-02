package app.tv.settings

import android.content.Context
import androidx.core.content.edit

/** The channel-list row highlighted when the app was last left, by row key, so it opens there again. */
class ListPositionStore(context: Context) {
    private val prefs = context.getSharedPreferences("list_position", Context.MODE_PRIVATE)

    fun load(): String? = prefs.getString(KEY_ROW, null)

    fun save(rowKey: String) {
        // Written through now: an update installed as the app is left closes it straight after.
        prefs.edit(commit = true) { putString(KEY_ROW, rowKey) }
    }

    private companion object {
        const val KEY_ROW = "row"
    }
}
