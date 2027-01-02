package app.tv.settings

import android.content.Context
import androidx.core.content.edit
import app.tv.repository.ListPart
import app.tv.repository.SectionOrder
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** This device's own [SectionOrder] (Settings, Arrange sections; Oct 3). Empty: the built-in order. */
class SectionOrderStore(context: Context) {
    private val prefs = context.getSharedPreferences("section_order", Context.MODE_PRIVATE)
    private val _order = MutableStateFlow(SectionOrder(saved()))
    val order: StateFlow<SectionOrder> = _order.asStateFlow()

    fun save(arranged: List<String>) {
        val order = _order.value.with(arranged)
        prefs.edit {
            putString(KEY_SECTIONS, order.keys.joinToString("\n"))
            remove(KEY_SPORTS_FIRST)
        }
        _order.value = order
    }

    private fun saved(): List<String> {
        val keys = prefs.getString(KEY_SECTIONS, null)?.split('\n')?.filter { it.isNotEmpty() }.orEmpty()
        // Before the parts were kept with the rest (Dec 24), only this said how they went.
        val sportsFirst = prefs.getBoolean(KEY_SPORTS_FIRST, false)
        return if (sportsFirst) listOf(ListPart.SPORTS.key, ListPart.LIVE_TV.key) + keys else keys
    }

    private companion object {
        const val KEY_SPORTS_FIRST = "sports_first"
        const val KEY_SECTIONS = "sections"
    }
}
