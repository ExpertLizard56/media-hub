package app.music.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsTopHeight
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.LibraryMusic
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.hub.HubSettings
import app.hub.diagnostics.EventLog
import app.hub.ui.Input
import app.hub.ui.LocalInput
import app.hub.ui.NoticeBar
import app.hub.ui.Rail
import app.hub.ui.RailItem
import app.hub.ui.TouchStyle
import app.hub.ui.requestFocusWhenReady
import app.music.MusicApp
import app.music.model.Track
import app.music.player.PlayerConnection
import kotlinx.coroutines.launch
import androidx.compose.material.icons.outlined.LibraryMusic as LibraryMusicOutlined

class MainActivity : ComponentActivity() {
    private val vm: AppViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Light icons on the status and navigation bars: the app is dark everywhere.
        enableEdgeToEdge(
            SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
        )
        if (savedInstanceState == null) intent.getStringExtra(PLAY_EXTRA)?.let(vm::playRequested)
        val hubSettings = (application as MusicApp).container.hubSettings
        setContent {
            MusicTheme {
                if (hubSettings.connected) {
                    MusicScreens(vm, onLeave = { moveTaskToBack(true) })
                } else {
                    // No hub yet (the public build has none built in): connect first; the app starts again with it.
                    ConnectHubScreen { address, code ->
                        val container = (application as MusicApp).container
                        hubSettings.pair(
                            container.http,
                            address,
                            code,
                            container.diagnostics.boxId,
                            container.diagnostics.boxName,
                        )
                            .also { if (it == null) HubSettings.relaunch(this) }
                    }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        intent.getStringExtra(PLAY_EXTRA)?.let(vm::playRequested)
    }

    override fun onStart() {
        super.onStart()
        EventLog.event("app_foreground")
        vm.onForeground()
    }

    override fun onStop() {
        super.onStop()
        EventLog.event("app_background")
        vm.onBackground()
    }
}

private val tabs = listOf(Tab.HOME, Tab.SEARCH, Tab.LIBRARY)

private val tabItems = listOf(
    RailItem("Home", icon = Icons.Outlined.Home, selectedIcon = Icons.Filled.Home),
    RailItem("Search", icon = Icons.Outlined.Search, selectedIcon = Icons.Filled.Search),
    RailItem("Your Library", icon = Icons.Outlined.LibraryMusicOutlined, selectedIcon = Icons.Filled.LibraryMusic),
)

/** The whole app: the open screen, the mini player and the tabs (a side rail on a tablet), and the full player over them. */
@Composable
fun MusicScreens(vm: AppViewModel, onLeave: () -> Unit) {
    val library by vm.library.collectAsStateWithLifecycle()
    val collection by vm.collection.collectAsStateWithLifecycle()
    val playback by vm.playback.collectAsStateWithLifecycle()
    val downloads by vm.downloads.collectAsStateWithLifecycle()
    val navigation by vm.navigation.collectAsStateWithLifecycle()
    val playingFrom by vm.playingFrom.collectAsStateWithLifecycle()
    val updateReady by vm.updateReady.collectAsStateWithLifecycle()
    val wide = LocalConfiguration.current.screenWidthDp >= 600
    // Tabs down the side on a wide screen and on a TV; along the bottom on a phone.
    val side = wide || LocalInput.current == Input.REMOTE

    var addingToPlaylist by remember { mutableStateOf<List<Track>?>(null) }
    addingToPlaylist?.let { tracks ->
        AddToPlaylistDialog(
            collection.playlists,
            onDismiss = { addingToPlaylist = null },
            onPick = { vm.addToPlaylist(it.id, tracks) },
            onNew = { vm.createPlaylist(it, tracks) },
        )
    }
    val removal by vm.removal.collectAsStateWithLifecycle()
    removal?.let { RemoveDialog(it, onDismiss = vm::cancelRemoval, onConfirm = vm::confirmRemoval) }
    val index = library.index
    val actions = remember(vm, index, collection, downloads) {
        TrackActions(
            onLike = vm::toggleLiked,
            isLiked = { it.id in collection.liked },
            onPlayNext = vm::playNext,
            onAddToQueue = { vm.addToQueue(listOf(it)) },
            onAddToPlaylist = { addingToPlaylist = listOf(it) },
            onGoToAlbum = { t -> index.albumOf(t)?.let { vm.open(Route.Album(it.id)) } },
            onGoToArtist = { t -> index.artistOf(t)?.let { vm.open(Route.Artist(it.id)) } },
            isDownloaded = { it.id in downloads.downloaded },
            onDownload = { vm.toggleDownload(listOf(it)) },
            onRemoveFromLibrary = { vm.askToRemove(it) },
        )
    }
    val data = ScreenData(library, downloads, collection, playback.currentId, actions, vm, wide)

    BackHandler { if (!vm.back()) onLeave() }

    NotificationPermission(asked = playback.currentId != null)

    val notice by vm.notices.current.collectAsStateWithLifecycle()
    LaunchedEffect(playback.error) {
        playback.error?.let {
            vm.say(it)
            vm.clearPlaybackError()
        }
    }

    val remoteInput = LocalInput.current == Input.REMOTE
    vm.openPlayerOnPlay = remoteInput
    val miniFocus = remember { FocusRequester() }
    RemoteHighlight(navigation, remoteInput, miniFocus)
    val current = playback.currentId?.let(index::track)
    // A Surface, so text and icons everywhere default to the theme's light colour.
    Surface(color = MusicColors.background, contentColor = MusicColors.text) {
        Box(Modifier.fillMaxSize()) {
            Row(Modifier.fillMaxSize()) {
                // Tabs down the side on a tablet, and the rail on a TV (Music on the Onn boxes): the kit's Rail.
                if (side) TabRail(navigation.tab, vm, touchStyle = TouchStyle.SIDE)
                Column(Modifier.weight(1f).fillMaxSize()) {
                    Box(Modifier.weight(1f).fillMaxWidth()) {
                        CurrentScreen(data, navigation.current)
                        StatusBarCover()
                        NoticeBar(
                            notice,
                            Modifier.align(Alignment.BottomCenter).padding(bottom = 12.dp),
                            onDismiss = vm.notices::dismiss,
                        )
                    }
                    PlayerBar(
                        current,
                        current != null && current.id in collection.liked,
                        playback,
                        side,
                        updateReady,
                        miniFocus,
                        vm,
                    )
                    if (!side) TabRail(navigation.tab, vm, touchStyle = TouchStyle.BOTTOM_BAR)
                }
            }
            PlayerOver(data, playback, playingFrom, navigation, current)
        }
    }
}

/** Everything above the tabs: the note that a new version is ready, and the small player. */
@Composable
private fun PlayerBar(
    current: Track?,
    liked: Boolean,
    playback: PlayerConnection.State,
    side: Boolean,
    updateReady: String?,
    miniFocus: FocusRequester,
    vm: AppViewModel,
) {
    updateReady?.let { UpdateBanner(it, vm::installUpdate) }
    if (current == null) return
    MiniPlayer(
        current,
        playback,
        liked,
        vm,
        Modifier.focusRequester(miniFocus).padding(bottom = 4.dp)
            .let { if (side) it.navigationBarsPadding() else it },
    )
}

/** The full player, sliding up over everything while it's open. */
@Composable
private fun PlayerOver(
    d: ScreenData,
    playback: PlayerConnection.State,
    playingFrom: PlayContext?,
    navigation: AppViewModel.Navigation,
    current: Track?,
) {
    AnimatedVisibility(
        visible = navigation.nowPlaying && current != null,
        enter = slideInVertically { it },
        exit = slideOutVertically { it },
    ) {
        if (current != null) NowPlayingScreen(d, current, playback, playingFrom, navigation.queueOpen)
    }
}

/** The screen the app is on: the tabs' own screens, and the ones opened over them. */
@Composable
private fun CurrentScreen(d: ScreenData, route: Route) {
    when (route) {
        Route.Home -> HomeScreen(d)
        Route.Search -> SearchScreen(d)
        Route.Library -> LibraryScreen(d)
        is Route.Album -> AlbumScreen(d, route.id)
        is Route.Artist -> ArtistScreen(d, route.id)
        is Route.Playlist -> PlaylistScreen(d, route.id)
        Route.Liked -> LikedScreen(d)
        Route.AllSongs -> AllSongsScreen(d)
        is Route.GetMusic -> GetMusicScreen(d, route.query)
        is Route.OnlineAlbum -> OnlineAlbumScreen(d, route.id)
    }
}

/** Behind the status bar: the list scrolls under it, and the clock sat on top of songs without
 * this (Oct 11). */
@Composable
private fun StatusBarCover() {
    Spacer(
        Modifier.fillMaxWidth().windowInsetsTopHeight(WindowInsets.statusBars)
            .background(MusicColors.background.copy(alpha = 0.94f)),
    )
}

/**
 * On a remote the highlight follows the screens. Opening one from a tile or row (an album, a
 * playlist, All songs) puts it on that screen's first item; closing the player leaves it on the
 * small player bar (Select opens it again, Up goes into the list), without which it fell back to
 * Home on the rail (Oct 13). Tried each frame until it's drawn: the first frames still show the
 * screen before.
 */
@Composable
private fun RemoteHighlight(navigation: AppViewModel.Navigation, remoteInput: Boolean, miniFocus: FocusRequester) {
    val entryFocus = LocalEntryFocus.current
    var playerWasOpen by remember { mutableStateOf(false) }
    LaunchedEffect(navigation.nowPlaying) {
        if (navigation.nowPlaying) {
            playerWasOpen = true
        } else if (remoteInput && playerWasOpen) {
            playerWasOpen = false
            focusOn(miniFocus, frames = 60)
        }
    }
    LaunchedEffect(navigation.current, navigation.tab) {
        if (!remoteInput || navigation.current == navigation.tab.root) return@LaunchedEffect
        focusOn(entryFocus, frames = 120)
    }
}

/** Asks for the focus, a frame at a time, until it's there or [frames] have gone by. */
private suspend fun focusOn(requester: FocusRequester, frames: Int) {
    repeat(frames) {
        withFrameNanos { }
        if (runCatching { requester.requestFocus() }.getOrDefault(false)) return
    }
}

/** The three tabs, as the kit's [Rail]: tapped on a touch screen, highlighted and entered on a remote. */
@Composable
private fun TabRail(current: Tab, vm: AppViewModel, touchStyle: TouchStyle) {
    val focus = remember { List(tabs.size) { FocusRequester() } }
    val remote = LocalInput.current == Input.REMOTE
    val focusManager = LocalFocusManager.current
    val entry = LocalEntryFocus.current
    val scope = rememberCoroutineScope()
    // On a remote the highlight starts on the tab that's showing.
    if (remote) LaunchedEffect(Unit) { focus[tabs.indexOf(current)].requestFocusWhenReady() }
    Rail(
        actions = emptyList(),
        items = tabItems,
        current = tabs.indexOf(current),
        focusRequesters = focus,
        onFocusAction = {},
        onFocusItem = {},
        onEnterItem = {
            vm.selectTab(tabs[it])
            // On a remote, entering a tab moves the highlight to its first item once the tab is drawn:
            // tried each frame, since the first frames still show the old tab (whose item isn't there,
            // and a push to the right then landed on the old tab, which vanished and left the highlight
            // on Home; seen on the Onn, Oct 13).
            if (remote) {
                scope.launch {
                    repeat(120) {
                        withFrameNanos { }
                        if (runCatching { entry.requestFocus() }.getOrDefault(false)) return@launch
                    }
                }
            }
        },
        modifier = if (LocalInput.current == Input.REMOTE) {
            Modifier.width(
                180.dp,
            ).fillMaxHeight().padding(8.dp)
        } else {
            Modifier
        },
        touchStyle = touchStyle,
    )
}

/** Android 13+ asks before an app shows notifications; the playing-now one needs it. Asked on the first play. */
@Composable
private fun NotificationPermission(asked: Boolean) {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
    val context = LocalContext.current
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
    LaunchedEffect(asked) {
        if (asked && ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS,
            ) != PackageManager.PERMISSION_GRANTED
        ) {
            launcher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }
}

/** Names songs to play as the app opens, for scripts (AppViewModel.playRequested). */
private const val PLAY_EXTRA = "play"
