package app.tv.ui

import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.os.Bundle
import android.view.Window
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.darkColorScheme
import app.hub.diagnostics.EventLog
import app.hub.ui.Input
import app.hub.ui.LocalInput
import app.hub.ui.LocalTokens
import app.hub.ui.LocalUpright
import app.hub.ui.inputOf
import app.tv.diagnostics.FrameStats
import app.tv.player.PlayerSurface
import app.tv.ui.ondemand.GuideStart
import app.tv.ui.ondemand.OnDemandPage
import app.tv.ui.ondemand.OnDemandPane
import app.tv.ui.ondemand.OnDemandScreen
import app.tv.ui.ondemand.OnDemandState
import app.tv.ui.ondemand.OnDemandViewModel
import app.tv.ui.ondemand.arranged
import app.tv.ui.ondemand.note
import app.tv.ui.ondemand.places

@OptIn(ExperimentalFoundationApi::class)
class MainActivity : ComponentActivity() {
    private val viewModel: AppViewModel by viewModels()
    private val onDemand: OnDemandViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Lets Compose see the keyboard's height, so the login form can move clear of it.
        // White clock and icons whatever the phone's own theme: the app is always dark.
        val bars = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
        enableEdgeToEdge(bars, bars)
        if (savedInstanceState == null) intent.getStringExtra(PLAY_EXTRA)?.let(viewModel::playRequested)
        // One video at a time: the channel stops as a film starts.
        onDemand.beforePlaying = viewModel::stopSmallPicture
        setContent { TvAppRoot(viewModel, onDemand, activity = this) }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        intent.getStringExtra(PLAY_EXTRA)?.let {
            onDemand.close()
            viewModel.playRequested(it)
        }
    }

    override fun onStart() {
        super.onStart()
        onDemand.askAgain()
        EventLog.event("app_foreground")
        FrameStats.attach(this)
        viewModel.onForeground()
    }

    override fun onStop() {
        EventLog.event("app_background")
        FrameStats.detach(this)
        viewModel.onBackground()
        onDemand.onBackground()
        super.onStop()
    }
}

/** Names a channel to play as the app opens, for scripts (AppViewModel.playRequested). */
private const val PLAY_EXTRA = "play"

/** The whole app under the theme: one video window, the screens over it, and a phone's turning. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun TvAppRoot(viewModel: AppViewModel, onDemand: OnDemandViewModel, activity: MainActivity) {
    MaterialTheme(colorScheme = darkColorScheme()) {
        CompositionLocalProvider(LocalBringIntoViewSpec provides QuickScroll) {
            val state by viewModel.state.collectAsStateWithLifecycle()
            // Movies and shows, in place of the guide while open; a film or episode is full screen however it's held.
            val movies by onDemand.state.collectAsStateWithLifecycle()
            val watchingMovie = movies.page == OnDemandPage.WATCHING
            // The one video window, under every screen: full screen while watching; after Back, the
            // small picture at the top right of the guide, search, the pop-ups and Lineup (MiniPlayer).
            val playing by viewModel.player.playing.collectAsStateWithLifecycle()
            // A phone or tablet held upright (Oct 3): the guide upright, the picture across its top
            // (LocalUpright). A channel is only ever full screen sideways.
            val configuration = LocalConfiguration.current
            val touchScreen = configuration.touchscreen != Configuration.TOUCHSCREEN_NOTOUCH
            val upright = touchScreen && configuration.orientation == Configuration.ORIENTATION_PORTRAIT
            val fullScreen = state.screen == Screen.Playing && !upright
            // Upright there's room for the channel above On Demand too, so it carries on there (Dec 23).
            val smallPicture = playing != null && when (state.screen) {
                Screen.Channels -> movies.page == null || (upright && !watchingMovie)
                Screen.Playing -> upright
                else -> false
            }
            if (touchScreen) TurnWithThePhone(activity, upright, playing != null, watchingMovie, state.screen, viewModel)
            CompositionLocalProvider(
                LocalUpright provides upright,
                LocalInput provides inputOf(configuration),
                LocalTokens provides TvTokens,
            ) {
                // On a phone, everything but the video keeps clear of the status bar, which is hidden
                // while watching; the navigation bar (Home, Back) is always hidden. On a TV there are none.
                HideSystemBars(activity.window, fullScreen || watchingMovie)
                AppFrame(state, movies, fullScreen, smallPicture, upright, viewModel, onDemand)
            }
        }
    }
}

/**
 * A phone's turning, while a channel is on (Oct 3): it's turned by how it's held even
 * with rotation locked, so it can always go sideways to watch; otherwise as the lock says.
 */
@Composable
private fun TurnWithThePhone(
    activity: MainActivity,
    upright: Boolean,
    playing: Boolean,
    /** A film or episode of On Demand's. */
    watchingMovie: Boolean,
    screen: Screen,
    viewModel: AppViewModel,
) {
    val turns = playing || watchingMovie
    LaunchedEffect(turns) {
        activity.requestedOrientation =
            if (turns) ActivityInfo.SCREEN_ORIENTATION_FULL_SENSOR else ActivityInfo.SCREEN_ORIENTATION_FULL_USER
    }
    // Turned upright while watching: the guide, with the channel across the top.
    LaunchedEffect(upright, screen == Screen.Playing) {
        if (upright && screen == Screen.Playing) viewModel.closePlayer()
    }
    // Turned sideways on the guide with a channel on: that channel full screen.
    var wasUpright by remember { mutableStateOf(upright) }
    LaunchedEffect(upright) {
        val turnedWithAChannelOn = wasUpright && !upright && viewModel.player.playing.value != null
        if (turnedWithAChannelOn && viewModel.state.value.screen == Screen.Channels) {
            viewModel.showPlayingFullScreen()
        }
        wasUpright = upright
    }
}

/** The status bar while watching, and the navigation bar always: hidden, a swipe from the edge shows it. */
@Composable
private fun HideSystemBars(window: Window, fullScreen: Boolean) {
    LaunchedEffect(fullScreen) {
        WindowCompat.getInsetsController(window, window.decorView).apply {
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            hide(WindowInsetsCompat.Type.navigationBars())
            if (fullScreen) hide(WindowInsetsCompat.Type.statusBars()) else show(WindowInsetsCompat.Type.statusBars())
        }
    }
}

/**
 * The picture (full screen or small, under everything), the screen over it, and the small picture's
 * frame. On a touch screen On Demand is in the guide's place while it's open, except with a channel full
 * screen: a phone turned sideways there. On a TV only what's playing is: its pages are beside the guide's
 * own sidebar (ChannelsScreen).
 */
@Composable
private fun AppFrame(
    state: UiState,
    movies: OnDemandState,
    fullScreen: Boolean,
    smallPicture: Boolean,
    upright: Boolean,
    viewModel: AppViewModel,
    onDemand: OnDemandViewModel,
) {
    val movieOpen = movies.page != null
    val touch = LocalInput.current == Input.TOUCH
    // A title's page has its own picture behind the bars, unless a channel's is above it, and keeps the rest clear of them itself.
    val behindBars = when {
        fullScreen -> true
        movies.page == OnDemandPage.WATCHING -> true
        movies.page == OnDemandPage.TITLE -> touch && !smallPicture
        else -> false
    }
    // On Demand's places in its pages, kept while a channel is full screen over it.
    val places = rememberSaveableStateHolder()
    LaunchedEffect(movieOpen) { if (!movieOpen) places.removeState(ON_DEMAND_PLACES) }
    Box(
        Modifier
            .fillMaxSize()
            .background(Color.Black)
            .steadyWhenHeld(sideways = !fullScreen && movies.page != OnDemandPage.WATCHING)
            .then(if (behindBars) Modifier else Modifier.windowInsetsPadding(ScreenInsets)),
    ) {
        if (fullScreen || smallPicture) {
            PlayerSurface(
                viewModel.player,
                if (fullScreen) Modifier.fillMaxSize() else miniPlayerSpot(),
            )
        }
        if (movieOpen && !fullScreen && (touch || movies.page == OnDemandPage.WATCHING)) {
            Column(Modifier.fillMaxSize()) {
                // The picture is under this screen, in this space.
                if (smallPicture) Spacer(Modifier.fillMaxWidth().aspectRatio(16f / 9f))
                Box(Modifier.weight(1f)) {
                    places.SaveableStateProvider(ON_DEMAND_PLACES) {
                        OnDemandScreen(
                            movies,
                            onDemand,
                            state.rows,
                            state.sections.parts(),
                            state.updateReady,
                            viewModel::installUpdate,
                            channelAbove = smallPicture,
                        )
                    }
                }
            }
        } else {
            AppScreens(state, upright, smallPicture, viewModel, onDemand) { pane ->
                places.SaveableStateProvider(ON_DEMAND_PLACES, pane)
            }
        }
        if (smallPicture) MiniPlayerFrame(viewModel.player)
    }
}

private const val ON_DEMAND_PLACES = "on demand"

/** The open screen: loading, the list, or the player. */
@Composable
private fun AppScreens(
    state: UiState,
    upright: Boolean,
    smallPicture: Boolean,
    viewModel: AppViewModel,
    onDemand: OnDemandViewModel,
    /** Keeps On Demand's places in its pages while a film is over them. */
    keepPlaces: @Composable (@Composable () -> Unit) -> Unit,
) {
    when (state.screen) {
        Screen.Loading -> MessageScreen("Loading channels…")

        Screen.Channels -> ChannelsScreen(state, smallPicture, viewModel, onDemand, keepPlaces)

        Screen.Playing -> if (!upright) {
            PlayerScreen(
                player = viewModel.player,
                row = state.rows.getOrNull(state.currentIndex),
                updateReady = state.updateReady,
                onZap = viewModel::zap,
                onBack = {
                    // Sideways, On Demand has no room for the picture.
                    if (onDemand.state.value.page != null) viewModel.stopSmallPicture()
                    viewModel.closePlayer()
                },
            )
        }
    }
}

/** The guide's list screen, wired to the view model. */
@Composable
private fun ChannelsScreen(
    state: UiState,
    smallPicture: Boolean,
    viewModel: AppViewModel,
    onDemand: OnDemandViewModel,
    keepPlaces: @Composable (@Composable () -> Unit) -> Unit,
) {
    val lineupOpen by viewModel.lineup.open.collectAsStateWithLifecycle()
    val movies by onDemand.state.collectAsStateWithLifecycle()
    val access by onDemand.access.collectAsStateWithLifecycle()
    val upright = LocalUpright.current
    val start = remember { onDemand.guideStart }
    LaunchedEffect(Unit) { onDemand.guideStarted() }
    // A channel found in On Demand's search: the guide opens on it.
    val found = remember { (start as? GuideStart.Channel)?.let { on -> state.rows.indexOfFirst { it.key == on.key } } ?: -1 }
    val opensAt = if (found >= 0) found else state.currentIndex
    // A touch screen has one part of the guide at a time: the one asked for, or the one the channel's in.
    var part by remember {
        mutableStateOf((start as? GuideStart.Part)?.part ?: state.sections.partAt(opensAt) ?: GuidePart.LIVE_TV)
    }
    val touch = LocalInput.current == Input.TOUCH
    val shown = remember(state.rows, state.sections, part, touch) {
        if (touch) guideShown(state.rows, state.sections, part) else GuideShown(null, state.rows, state.sections, 0)
    }
    ChannelListScreen(
        rows = shown.rows,
        window = state.window,
        sections = shown.sections,
        parts = state.sections.parts(),
        part = shown.part,
        onPart = { part = it },
        focusedIndex = shown.indexOf(opensAt),
        onPlay = { viewModel.play(shown.start + it) },
        onShowGuideFrom = viewModel::showGuideFrom,
        onResetGuide = viewModel::resetGuide,
        edits = viewModel.edits,
        sources = viewModel.sources,
        onNotice = viewModel::showNotice,
        notice = viewModel.notices.current.collectAsStateWithLifecycle().value,
        onLineup = { viewModel.lineup.show() },
        onHighlight = { viewModel.onHighlight(shown.start + it) },
        smallPicture = smallPicture,
        onCloseSmallPicture = viewModel::stopSmallPicture,
        onDemandNote = access.note,
        onAskOnDemand = onDemand::askAgain,
        onDemandSections = remember(movies.rows, movies.order) { movies.arranged() },
        // Upright the channel carries on above it; otherwise there's no room for it, and it stops.
        onOnDemand = { searching: Boolean ->
            if (!upright) viewModel.stopSmallPicture()
            onDemand.open(searching)
        },
        onDemand = GuideOnDemand(
            places = remember(movies.order) { movies.places },
            parts = remember(movies.order) { movies.order.parts() },
            place = movies.placeMarked.takeIf { movies.page != null },
            titleFromSearch = movies.titleFromSearch,
            onPlace = {
                viewModel.stopSmallPicture()
                onDemand.showPlace(it)
            },
            onClose = onDemand::close,
            pane = { entry, sidebar, onLeave ->
                keepPlaces { OnDemandPane(movies, onDemand, entry, sidebar, onLeave) }
            },
        ).takeIf { !touch },
        start = start,
        onNewSearch = onDemand::newSearch,
        search = { listenFirst, onPick, onHold ->
            SearchPanel(
                state.rows,
                onDemand,
                onDemandFirst = movies.page != null,
                listenFirst = listenFirst,
                onOpenTitle = {
                    if (!upright) viewModel.stopSmallPicture()
                    onDemand.openTitle(it, fromSearch = true)
                },
                onPick = onPick,
                onHold = onHold,
            )
        },
        noSources = state.noSources,
        loadProblem = state.loadProblem,
        updateReady = state.updateReady,
        onUpdate = viewModel::installUpdate,
        // Settings, Lineup: in the Settings box (ChannelListScreen).
        lineup = when (val lineup = lineupOpen) {
            null -> null

            is Lineup.Groups -> (
                {
                    CategoriesScreen(
                        groups = lineup.groups,
                        focusKey = lineup.focusKey,
                        onOpen = viewModel.lineup::openGroup,
                        onToggleAll = viewModel.lineup::toggleWholeGroup,
                        onDone = viewModel.lineup::close,
                    )
                }
                )

            is Lineup.Channels -> (
                {
                    CategoryChannelsScreen(
                        group = lineup.group,
                        choices = lineup.choices,
                        onToggle = viewModel.lineup::toggleChannel,
                        onAll = viewModel.lineup::setWholeGroup,
                        onDone = viewModel.lineup::closeGroup,
                    )
                }
                )
        },
        onLineupBack = viewModel.lineup::back,
    )
}
