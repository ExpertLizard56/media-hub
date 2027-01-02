package app.tv.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.hub.ui.LocalUpright
import app.tv.model.Channel

/** Which of a channel's pop-ups are open, and for what. */
class ChannelDialogsState {
    /** The channel whose menu is open (Select held on it). */
    var menuFor by mutableStateOf<ChannelRow?>(null)

    /** A number or name being typed for a channel. */
    var editing by mutableStateOf<Pair<ChannelRow, ChannelEdit>?>(null)

    /** The menu's Add to category: for which channel. */
    var pickingFor by mutableStateOf<ChannelRow?>(null)

    /** A new category's name being typed. */
    var naming by mutableStateOf<NewCategory?>(null)
}

/** A category being made; [first] goes straight in it, if it was asked for from a channel's menu. */
class NewCategory(val first: Channel?)

/** What opens over the list about a channel: its menu, its number or name, and the categories it's in. */
@Composable
fun ChannelDialogs(
    state: ChannelDialogsState,
    edits: ChannelEdits,
    smallPicture: Boolean,
    touchScreen: Boolean,
    onReorder: (ChannelRow) -> Unit,
    onNotice: (String) -> Unit,
    /** The list is about to change under this row: the highlight goes back on it after. */
    onBackOn: (ChannelRow) -> Unit,
) {
    state.pickingFor?.let { row ->
        val categories by edits.categories.collectAsStateWithLifecycle()
        CategoryPickerDialog(
            row,
            categories.map { it.name to (row.channel.id in it.ids) },
            onToggle = { name ->
                edits.setInCategory(name, row.channel, row.channel.id !in categories.first { it.name == name }.ids)
            },
            onNew = {
                state.pickingFor = null
                state.naming = NewCategory(row.channel)
            },
            smallPicture = smallPicture,
        ) { state.pickingFor = null }
    }
    state.naming?.let { new ->
        CategoryNameDialog(
            smallPicture,
            onDone = { name, sports ->
                state.naming = null
                edits.createCategory(name, sports, new.first)
            },
            onDismiss = { state.naming = null },
        )
    }
    state.menuFor?.let { row ->
        fun close() {
            state.menuFor = null
        }
        ChannelMenu(
            row,
            onToggleFavorite = {
                if (row.favorite && row.key != row.channel.id) onBackOn(row)
                edits.toggleFavorite(row.channel)
                close()
            },
            onReorder = {
                close()
                // Favorites have their own order; elsewhere only numbered channels move (events go by time).
                if (row.key != row.channel.id || (row.isNetwork && row.channel.number != null)) {
                    onReorder(row)
                } else {
                    onNotice("Events are listed by start time, so they can't be moved")
                }
            },
            onEditNumber = {
                close()
                when {
                    row.channel.numberLabel != null -> onNotice("Antenna channels keep their broadcast numbers")
                    row.isNetwork && row.channel.number != null -> state.editing = row to ChannelEdit.NUMBER
                    else -> onNotice("Event streams don't have channel numbers")
                }
            },
            onEditName = {
                close()
                state.editing = row to ChannelEdit.NAME
            },
            onHide = {
                close()
                onBackOn(row)
                edits.hideChannel(row.channel)
            },
            onAddToCategory = {
                close()
                state.pickingFor = row
            },
            dropFromInfo = !touchScreen,
            details = if (touchScreen) {
                { GuideDetails(row.details, row.channel, if (LocalUpright.current) MiniPlayerHeight else DetailsHeight) }
            } else {
                null
            },
            smallPicture = smallPicture,
            onClose = ::close,
        )
    }
    state.editing?.let { (row, kind) ->
        ChannelEditDialog(
            row,
            kind,
            onDone = { text ->
                state.editing = null
                onBackOn(row)
                when (kind) {
                    ChannelEdit.NUMBER -> text.trim().toIntOrNull()?.takeIf { it in 1..99_999 }
                        ?.let { edits.setChannelNumber(row.channel, it) }
                        ?: onNotice("Channel numbers are 1 to 99999")

                    ChannelEdit.NAME -> edits.renameChannel(row.channel, text)
                }
            },
            onDismiss = { state.editing = null },
            smallPicture = smallPicture,
        )
    }
}
