package app.tv.settings

import android.content.Context
import androidx.core.content.edit
import app.tv.player.SubtitleSize
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** How big On Demand's subtitles are on this device. */
class SubtitleSizeStore(context: Context) {
    private val prefs = context.getSharedPreferences("subtitles", Context.MODE_PRIVATE)

    private val _size = MutableStateFlow(
        SubtitleSize.entries.find { it.name == prefs.getString(KEY_SIZE, null) } ?: SubtitleSize.MEDIUM,
    )
    val size: StateFlow<SubtitleSize> = _size.asStateFlow()

    fun save(size: SubtitleSize) {
        _size.value = size
        prefs.edit { putString(KEY_SIZE, size.name) }
    }

    private companion object {
        const val KEY_SIZE = "size"
    }
}
