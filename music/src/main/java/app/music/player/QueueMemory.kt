package app.music.player

import android.content.Context

/** The queue and where it was, kept so the app opens where it was left. */
class QueueMemory(context: Context) {
    data class Saved(val trackIds: List<String>, val index: Int, val positionMs: Long, val shuffle: Boolean)

    private val prefs = context.getSharedPreferences("queue", Context.MODE_PRIVATE)

    fun save(saved: Saved) {
        prefs.edit()
            .putString("tracks", saved.trackIds.joinToString("\n"))
            .putInt("index", saved.index)
            .putLong("position", saved.positionMs)
            .putBoolean("shuffle", saved.shuffle)
            .apply()
    }

    fun read(): Saved? {
        val ids = prefs.getString("tracks", null)?.split("\n")?.filter { it.isNotEmpty() }.orEmpty()
        if (ids.isEmpty()) return null
        return Saved(ids, prefs.getInt("index", 0), prefs.getLong("position", 0), prefs.getBoolean("shuffle", false))
    }

    fun clear() {
        prefs.edit().clear().apply()
    }
}
