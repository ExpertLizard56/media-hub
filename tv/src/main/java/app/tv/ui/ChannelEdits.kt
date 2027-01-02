package app.tv.ui

import app.tv.model.Channel
import app.tv.repository.Arranged
import app.tv.repository.ChannelRepository
import app.tv.repository.Section
import app.tv.repository.SectionKind
import app.tv.settings.CustomCategory
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * What can be changed about the channels listed: favourites, order, numbers, names, categories made
 * here and the sections' order. [relist] redraws the list with the change; [notice] says it along the
 * bottom of the screen.
 */
class ChannelEdits(
    private val repository: ChannelRepository,
    private val state: () -> UiState,
    private val relist: () -> Unit,
    private val notice: (String) -> Unit,
) {
    private val _categories = MutableStateFlow(repository.customCategories())

    /** Categories made on this device (Settings, Categories), each with its channel ids. */
    val categories: StateFlow<List<CustomCategory>> = _categories.asStateFlow()

    /** Changes to channels wait for the provider's list: the saved one isn't the repository's yet. */
    private fun stillLoading() = notice("One moment — still loading the channel list")

    /**
     * Reorder: the row [key] trades places with its neighbour above ([down] false) or below, within
     * its own section. In Favorites that's the favourites' own order; elsewhere the two channels
     * trade numbers, since the list is sorted by number. Returns false at a section's edge.
     */
    fun moveChannel(key: String, down: Boolean): Boolean {
        if (!repository.isLoaded) return stillLoading().let { false }
        val state = state()
        val index = state.rows.indexOfFirst { it.key == key }
        val section = state.sections.firstOrNull { index >= it.start && index < it.end } ?: return false
        val neighbour = if (down) index + 1 else index - 1
        if (neighbour < section.start || neighbour >= section.end) return false
        if (!swapNeighbours(section, state.channels[index], state.channels[neighbour])) return false
        relist()
        return true
    }

    /** Trades [a] and [b]'s places the way [section] keeps its order; false if that section doesn't reorder. */
    private fun swapNeighbours(section: Section, a: Channel, b: Channel): Boolean {
        when {
            section.kind == SectionKind.FAVORITES -> repository.swapFavorites(a, b)

            section.kind.isCustom -> repository.swapInCategory(section.title, a, b)

            // Broadcast numbers (3.1) are the station's own: those channels keep their place.
            section.kind.isNetwork && a.number != null && b.number != null && a.numberLabel == null &&
                b.numberLabel == null ->
                repository.swapNumbers(a, b)

            else -> return false
        }
        return true
    }

    /** From the channel pop-up: a new number, swapping with whichever channel had it. */
    fun setChannelNumber(channel: Channel, number: Int) {
        if (!repository.isLoaded) return stillLoading()
        val oldNumber = state().channels.firstOrNull { it.id == channel.id }?.number
        val swapped = repository.setNumber(channel, number)
        relist()
        notice(
            if (swapped != null && oldNumber != null) {
                "${displayName(
                    channel,
                )} is now channel ${channelNumberLabel(
                    number,
                )} · ${displayName(swapped)} moved to ${channelNumberLabel(oldNumber)}"
            } else {
                "${displayName(channel)} is now channel ${channelNumberLabel(number)}"
            },
        )
    }

    /** From the channel pop-up: a name for this box; blank goes back to the provider's. */
    fun renameChannel(channel: Channel, name: String) {
        if (!repository.isLoaded) return stillLoading()
        repository.setName(channel, name)
        relist()
        notice(if (name.isBlank()) "Back to the original name" else "Renamed to ${name.trim()}")
    }

    /** The channel menu's Hide: switched off in the lineup, where it can be ticked again. */
    fun hideChannel(channel: Channel) {
        if (!repository.isLoaded) return stillLoading()
        repository.setChannelVisible(channel, false)
        relist()
        notice("${displayName(channel)} is hidden · Settings, Lineup brings it back")
    }

    /** A new category by [name], under Sports or Television; [first], if given, put in it straight away (from the channel menu). */
    fun createCategory(name: String, sports: Boolean, first: Channel? = null) {
        val clean = name.trim().replace(Regex("[\\t\\n,]"), " ")
        if (clean.isEmpty()) return notice("A category needs a name")
        if (!repository.createCategory(clean, sports)) return notice("There's a category called $clean already")
        _categories.value = repository.customCategories()
        if (first != null) {
            if (!repository.isLoaded) return stillLoading()
            repository.setInCategory(clean, first, true)
            _categories.value = repository.customCategories()
            relist()
            notice("${displayName(first)} is in $clean")
        } else {
            notice("$clean made · hold a channel and choose Add to category")
        }
    }

    fun deleteCategory(name: String) {
        repository.deleteCategory(name)
        _categories.value = repository.customCategories()
        relist()
        notice("$name deleted · its channels are still in their own sections")
    }

    fun setInCategory(name: String, channel: Channel, inIt: Boolean) {
        if (!repository.isLoaded) return stillLoading()
        repository.setInCategory(name, channel, inIt)
        _categories.value = repository.customCategories()
        relist()
    }

    /** Settings, Arrange sections: the order now. */
    fun sectionArrangement(onDemand: Arranged) = repository.sectionArrangement(state().sections, onDemand)

    fun arrangeSections(arrangement: List<Arranged>) {
        repository.saveSectionArrangement(arrangement)
        relist()
    }

    /** From the channel pop-up: favourite on or off, and the list redrawn with it. */
    fun toggleFavorite(channel: Channel) {
        if (!repository.isLoaded) return stillLoading()
        repository.setFavorite(channel, !repository.isFavorite(channel))
        relist()
    }
}
