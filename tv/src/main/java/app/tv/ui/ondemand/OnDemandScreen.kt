package app.tv.ui.ondemand

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.pointer.pointerInput
import app.hub.ui.LocalUpright
import app.tv.ui.ChannelRow
import app.tv.ui.GuidePart
import app.tv.ui.HeaderEnd
import app.tv.ui.HeaderPanel
import app.tv.ui.OnDemandTouchBar
import app.tv.ui.SearchPanel
import app.tv.ui.SidewaysBarPadding
import app.tv.ui.UprightBarPadding

/**
 * On Demand in the guide's place, on a touch screen, and what's playing on either: the page it's at, with
 * the versions list over it when that's open. A TV's other pages are beside the sidebar ([OnDemandPane]).
 */
@Composable
fun OnDemandScreen(
    state: OnDemandState,
    viewModel: OnDemandViewModel,
    /** The guide's channels, for search. */
    channels: List<ChannelRow>,
    /** The guide's parts, on the touch bar's switch. */
    parts: List<GuidePart>,
    /** A downloaded update's version, and its button in the touch bar. */
    updateReady: String?,
    onUpdate: () -> Unit,
    /** Upright with a channel on: its picture is above this. */
    channelAbove: Boolean,
) {
    // Each page finds its place again (how far down, which poster) when Back returns to it.
    val pages = rememberSaveableStateHolder()
    BackHandler(onBack = viewModel::back)
    Box(Modifier.fillMaxSize().background(Color.Black)) {
        val page = state.page ?: return@Box
        // A title's page is a new one each time; the others are the same ones again.
        val key = when (page) {
            OnDemandPage.TITLE -> "title ${state.title?.details?.title?.id}"
            // Search is a box over the home page.
            OnDemandPage.HOME, OnDemandPage.SEARCH -> "home"
            OnDemandPage.WATCHING -> "watching"
        }
        Column(Modifier.fillMaxSize()) {
            // The guide's bar, in the same place; a title's page and the player have the whole screen.
            if (page == OnDemandPage.HOME || page == OnDemandPage.SEARCH) {
                Box(Modifier.padding(if (LocalUpright.current) UprightBarPadding else SidewaysBarPadding)) {
                    OnDemandTouchBar(
                        parts,
                        state.places,
                        state.place,
                        onPlace = viewModel::showPlace,
                        onSettings = viewModel::openSettings,
                        // Pressed again it closes, as in the guide.
                        onSearch = if (page == OnDemandPage.SEARCH) viewModel::back else viewModel::openSearch,
                        onPart = viewModel::toGuide,
                        updateReady,
                        onUpdate,
                    )
                }
            }
            Box(Modifier.weight(1f)) {
                pages.SaveableStateProvider(key) {
                    when (page) {
                        OnDemandPage.HOME, OnDemandPage.SEARCH -> OnDemandHome(
                            state,
                            viewModel,
                            search = if (page == OnDemandPage.HOME) {
                                null
                            } else {
                                { SearchOverlay(channels, viewModel) }
                            },
                        )

                        OnDemandPage.TITLE -> state.title?.let { TitleScreen(it, state.versions != null, channelAbove, viewModel) }
                        OnDemandPage.WATCHING -> state.watching?.let { TitlePlayerScreen(it, state.versions, viewModel) }
                    }
                }
            }
        }
        OpenVersions(state, viewModel)
    }
}

/**
 * On Demand beside a TV's sidebar, in the guide's place: a home page or a title's. The highlight is let out
 * only to the left, to [sidebar], its own place there; [entry] puts it in here.
 */
@Composable
fun OnDemandPane(
    state: OnDemandState,
    viewModel: OnDemandViewModel,
    entry: FocusRequester,
    sidebar: FocusRequester,
    /** Back from a home page: to the guide. */
    onLeave: () -> Unit,
) {
    val pages = rememberSaveableStateHolder()
    // Back from a title, not a place picked in the sidebar: only then does the home page take the highlight.
    var returning by remember { mutableStateOf(false) }
    BackHandler {
        when {
            state.versions != null -> viewModel.closeVersions()

            state.page == OnDemandPage.HOME -> onLeave()

            // Opened from the guide's search, which is still there.
            state.pages.size == 1 -> viewModel.close()

            else -> {
                returning = !state.titleFromSearch
                viewModel.back()
            }
        }
    }
    Box(
        Modifier
            .fillMaxSize()
            // A title's picture is wider than its page.
            .clipToBounds()
            .focusRequester(entry)
            .focusProperties {
                onExit = {
                    when (requestedFocusDirection) {
                        FocusDirection.Left -> sidebar.requestFocus()

                        // Nothing's above or below: the nearest thing there would be a sidebar button.
                        FocusDirection.Up, FocusDirection.Down -> cancelFocusChange()
                    }
                }
            }
            .focusRestorer()
            .focusGroup(),
    ) {
        val page = state.page ?: return@Box
        val title = state.title.takeIf { page == OnDemandPage.TITLE }
        pages.SaveableStateProvider(if (title != null) "title ${title.details.title.id}" else "home") {
            if (title != null) {
                TitleScreen(title, state.versions != null, channelAbove = false, viewModel)
            } else {
                OnDemandHome(
                    state,
                    viewModel,
                    returning = returning,
                    onHighlightLost = { if (!entry.requestFocus()) sidebar.requestFocus() },
                )
                LaunchedEffect(Unit) { returning = false }
            }
        }
        OpenVersions(state, viewModel)
    }
}

@Composable
private fun OpenVersions(state: OnDemandState, viewModel: OnDemandViewModel) {
    val about = state.watching?.title ?: state.title?.details?.title
    val versions = state.versions
    if (versions != null && about != null) {
        VersionsPanel(
            versions,
            on = state.watching?.version?.url,
            onChoose = { viewModel.play(about, versions.episode, it) },
            onClose = viewModel::closeVersions,
        )
    }
}

/** Search on a touch screen, in the box the guide opens it in, over the rows: as tall as what's in it. */
@Composable
private fun BoxScope.SearchOverlay(
    channels: List<ChannelRow>,
    viewModel: OnDemandViewModel,
) {
    // Taps outside the open box close it rather than reach the posters under it.
    Box(Modifier.matchParentSize().pointerInput(Unit) { detectTapGestures { viewModel.back() } })
    val end = if (LocalUpright.current) PageSide else HeaderEnd
    HeaderPanel(
        Modifier
            .fillMaxWidth()
            .padding(start = PageSide, end = end),
        onClose = viewModel::back,
    ) {
        SearchPanel(
            channels,
            viewModel,
            onDemandFirst = true,
            listenFirst = false,
            onOpenTitle = { viewModel.openTitle(it, fromSearch = true) },
            onPick = { viewModel.goToChannel(it.key) },
            // Its pop-up is the guide's: there.
            onHold = { viewModel.goToChannel(it.key) },
        )
    }
}
