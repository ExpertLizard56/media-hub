package app.tv.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.tv.repository.Arranged

/** Settings, and the pages it opens in the same box, one at a time. Lineup has a box of its own. */
enum class SettingsPage { MENU, ARRANGE, CATEGORIES, SOURCES, XTREAM, PLAYLIST, TUNER, HUB, FROM_DEVICE }

/** The [page] of Settings that's open. Back or Left ([onClose]) closes Settings from any of them. */
@Composable
fun SettingsBox(
    page: SettingsPage,
    onPage: (SettingsPage) -> Unit,
    sources: SourceSettings,
    edits: ChannelEdits,
    onLineup: () -> Unit,
    onShareLogin: () -> Unit,
    onNewCategory: () -> Unit,
    /** What the Media Hub's page says about On Demand here. */
    onDemandNote: String?,
    /** Asks the hub again whether this device has On Demand. */
    onAskOnDemand: () -> Unit,
    /** Its part of Arrange sections. */
    onDemandSections: Arranged,
    /** The channels are about to load again: Settings makes way for them. */
    onChangingChannels: () -> Unit,
    onClose: () -> Unit,
) {
    when (page) {
        SettingsPage.MENU -> SettingsPanel(
            onLineup = onLineup,
            onSources = { onPage(SettingsPage.SOURCES) },
            onShareLogin = onShareLogin,
            onArrange = { onPage(SettingsPage.ARRANGE) },
            onCategories = { onPage(SettingsPage.CATEGORIES) },
            onClose = onClose,
        )

        SettingsPage.ARRANGE -> {
            // Afresh only when On Demand's rows come in: after that the panel keeps its own.
            val initial = remember(onDemandSections.keys().toSet()) { edits.sectionArrangement(onDemandSections) }
            ArrangeSectionsPanel(initial, onChange = edits::arrangeSections, onClose = onClose)
        }

        SettingsPage.CATEGORIES -> {
            val categories by edits.categories.collectAsStateWithLifecycle()
            CategoriesPanel(
                categories.map { it.name to it.ids.size },
                onCreate = onNewCategory,
                onDelete = edits::deleteCategory,
                onClose = onClose,
            )
        }

        SettingsPage.SOURCES -> SourcesPanel(
            xtream = sources.currentLogin() != null,
            playlist = sources.currentPlaylist() != null,
            tuner = sources.currentTuner() != null,
            hub = sources.currentHub() != null,
            onXtream = { onPage(SettingsPage.XTREAM) },
            onPlaylist = { onPage(SettingsPage.PLAYLIST) },
            onTuner = { onPage(SettingsPage.TUNER) },
            onHub = { onPage(SettingsPage.HUB) },
            onFromDevice = { onPage(SettingsPage.FROM_DEVICE) },
            onClose = onClose,
        )

        SettingsPage.XTREAM -> ProviderPanel(
            sources.currentLogin(),
            onSubmit = { server, username, password ->
                onChangingChannels()
                sources.submitLogin(server, username, password)
            },
            onClose = onClose,
        )

        SettingsPage.PLAYLIST -> PlaylistPanel(
            sources.currentPlaylist(),
            onAdd = {
                onChangingChannels()
                sources.addPlaylist(it)
            },
            onRemove = {
                onChangingChannels()
                sources.removePlaylist()
            },
            onClose = onClose,
        )

        SettingsPage.TUNER -> TunerPanel(
            sources.currentTuner(),
            onAdd = {
                onChangingChannels()
                sources.addTuner(it)
            },
            onRemove = {
                onChangingChannels()
                sources.removeTuner()
            },
            onClose = onClose,
        )

        SettingsPage.HUB -> {
            LaunchedEffect(Unit) { onAskOnDemand() }
            HubPanel(sources.currentHub(), onDemandNote, sources::connectHub, onForget = sources::forgetHub, onClose = onClose)
        }

        SettingsPage.FROM_DEVICE -> FromDevicePanel(
            hubConnected = sources.currentHub() != null,
            onTake = { code -> sources.takeLogin(code).also { problem -> if (problem == null) onChangingChannels() } },
            onClose = onClose,
        )
    }
}
