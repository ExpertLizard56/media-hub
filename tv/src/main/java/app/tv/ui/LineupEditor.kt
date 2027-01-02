package app.tv.ui

import app.tv.repository.ChannelRepository
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Settings, Lineup: which groups and channels this device shows. [done]: closed, so the list is redrawn. */
class LineupEditor(private val repository: ChannelRepository, private val done: () -> Unit) {
    private val _open = MutableStateFlow<Lineup?>(null)

    /** What's open of it; null while it's closed. */
    val open: StateFlow<Lineup?> = _open.asStateFlow()

    /** Asked for before the channels were in. */
    private var waiting = false

    /** The channels are in: opens now if it was asked for before. */
    fun channelsLoaded() {
        if (!waiting) return
        waiting = false
        show()
    }

    fun show(focusKey: String? = null) {
        if (!repository.isLoaded) {
            waiting = true
            return
        }
        _open.value = Lineup.Groups(repository.groups(), focusKey)
    }

    /**
     * Long-press on a group: everything in it on, or everything off if it was all on.
     */
    fun toggleWholeGroup(group: ChannelRepository.Group) {
        repository.setGroupVisible(group.key, visible = group.visibleCount < group.channelCount)
        show(focusKey = group.key)
    }

    fun openGroup(group: ChannelRepository.Group) {
        _open.value = Lineup.Channels(group, repository.channelsIn(group.key))
    }

    fun toggleChannel(choice: ChannelRepository.ChannelChoice) {
        val lineup = _open.value as? Lineup.Channels ?: return
        repository.setChannelVisible(choice.channel, !choice.visible)
        _open.value = lineup.copy(choices = repository.channelsIn(lineup.group.key))
    }

    fun setWholeGroup(visible: Boolean) {
        val lineup = _open.value as? Lineup.Channels ?: return
        repository.setGroupVisible(lineup.group.key, visible)
        _open.value = lineup.copy(choices = repository.channelsIn(lineup.group.key))
    }

    fun closeGroup() {
        val lineup = _open.value as? Lineup.Channels ?: return
        show(focusKey = lineup.group.key)
    }

    fun close() {
        repository.logSelection()
        _open.value = null
        done()
    }

    /** Back in Lineup: out of a group, or out of Lineup. */
    fun back() = if (_open.value is Lineup.Channels) closeGroup() else close()
}
