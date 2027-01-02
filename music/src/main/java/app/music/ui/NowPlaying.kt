package app.music.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.MarqueeSpacing
import androidx.compose.foundation.background
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DragHandle
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Repeat
import androidx.compose.material.icons.filled.RepeatOne
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import app.hub.ui.Input
import app.hub.ui.LocalInput
import app.hub.ui.MediaRow
import app.hub.ui.mediaRowHeight
import app.hub.ui.moveKeys
import app.hub.ui.remoteRing
import app.music.model.Track
import app.music.player.PlayerConnection
import app.music.repository.LibraryIndex

/** The bar above the tabs while something's loaded: tap it for the full player. */
@Composable
fun MiniPlayer(
    track: Track,
    state: PlayerConnection.State,
    liked: Boolean,
    vm: AppViewModel,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier.padding(
            horizontal = 8.dp,
        ).remoteRing(corner = 6.dp).clip(RoundedCornerShape(6.dp)).background(MusicColors.highlight)
            .clickable { vm.showNowPlaying(true) },
    ) {
        Row(Modifier.padding(6.dp), verticalAlignment = Alignment.CenterVertically) {
            Artwork(track.artUrl, track.title, Modifier.size(42.dp))
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    track.title,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    modifier = Modifier.scrollingTitle(),
                )
                Text(
                    track.artist.ifEmpty { track.album },
                    style = Subtle,
                    maxLines = 1,
                    modifier = Modifier.scrollingTitle(),
                )
            }
            IconButton(onClick = { vm.toggleLiked(track) }, modifier = Modifier.remoteRing(circle = true)) {
                Icon(
                    if (liked) Icons.Filled.Favorite else Icons.Filled.FavoriteBorder,
                    "Like",
                    tint = if (liked) MusicColors.green else MusicColors.text,
                )
            }
            PlayPauseIcon(state, vm::playPause)
        }
        val progress = if (state.durationMs > 0) state.positionMs.toFloat() / state.durationMs else 0f
        LinearProgressIndicator(
            progress = { progress.coerceIn(0f, 1f) },
            modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp).height(2.dp),
            color = MusicColors.text,
            trackColor = MusicColors.faint,
            drawStopIndicator = {},
            gapSize = 0.dp,
        )
    }
}

@Composable
private fun PlayPauseIcon(state: PlayerConnection.State, onClick: () -> Unit) {
    IconButton(onClick = onClick, modifier = Modifier.remoteRing(circle = true)) {
        when {
            state.isBuffering && !state.isPlaying -> CircularProgressIndicator(
                Modifier.size(22.dp),
                strokeWidth = 2.dp,
                color = MusicColors.text,
            )

            state.isPlaying -> Icon(Icons.Filled.Pause, "Pause", modifier = Modifier.size(30.dp))

            else -> Icon(Icons.Filled.PlayArrow, "Play", modifier = Modifier.size(30.dp))
        }
    }
}

/** The full player: cover, title, the bar to move through the song, and every button. */
@Composable
fun NowPlayingScreen(
    d: ScreenData,
    track: Track,
    state: PlayerConnection.State,
    playingFrom: PlayContext?,
    queueOpen: Boolean,
) {
    val vm = d.vm
    BackHandler { vm.back() }
    var dragged by remember { mutableFloatStateOf(0f) }
    Box(
        Modifier.fillMaxSize()
            .background(
                Brush.verticalGradient(listOf(MusicColors.highlight, MusicColors.background, MusicColors.background)),
            )
            // Pulled down far enough, it closes, as a sheet would.
            .pointerInput(Unit) {
                detectVerticalDragGestures(
                    onDragEnd = {
                        if (dragged > 200) vm.showNowPlaying(false)
                        dragged = 0f
                    },
                    onVerticalDrag = { _, amount -> dragged = (dragged + amount).coerceAtLeast(0f) },
                )
            }
            .statusBarsPadding().navigationBarsPadding(),
    ) {
        if (queueOpen) {
            QueueView(d, state)
            return@Box
        }
        val turning = remember { CoverTurn() }
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val sideways = maxWidth > maxHeight && maxWidth > 600.dp
            Column(Modifier.fillMaxSize()) {
                TopBar(playingFrom, onClose = { vm.showNowPlaying(false) }, onQueue = { vm.showQueue(true) })
                if (sideways) {
                    Row(Modifier.fillMaxSize().padding(24.dp), verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.weight(1f).fillMaxHeight(), contentAlignment = Alignment.Center) {
                            CoverPager(d, state, track, Modifier.fillMaxHeight(0.9f), turning)
                        }
                        Spacer(Modifier.width(32.dp))
                        Column(Modifier.weight(1f)) { Controls(d, track, state, turning) }
                    }
                } else {
                    Column(
                        Modifier.fillMaxSize().padding(horizontal = 24.dp),
                        verticalArrangement = Arrangement.SpaceEvenly,
                    ) {
                        Box(
                            Modifier.fillMaxWidth().weight(1f).padding(vertical = 16.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            CoverPager(d, state, track, Modifier.widthIn(max = 480.dp).fillMaxWidth(), turning)
                        }
                        Controls(d, track, state, turning)
                        Spacer(Modifier.height(24.dp))
                    }
                }
            }
        }
    }
}

/**
 * How far the cover cube is turned toward another song (0 facing, 1 all the way): the waveform
 * follows it, its bars growing into the other song's shape as the cube turns.
 */
private class CoverTurn {
    var toward by mutableStateOf<Track?>(null)
    var amount by mutableFloatStateOf(0f)
}

/**
 * The cover, swipeable through the queue as in other music apps: the next and previous songs'
 * covers sit either side; swiping one in plays that song. Changing song any other way (the
 * buttons, the queue, the song ending) slides the covers along to match.
 */
@Composable
private fun CoverPager(
    d: ScreenData,
    state: PlayerConnection.State,
    track: Track,
    modifier: Modifier,
    turning: CoverTurn,
) {
    val queue = state.queue
    if (queue.isEmpty() || state.position !in queue.indices) {
        Artwork(track.artUrl, track.title, modifier, shape = RoundedCornerShape(8.dp))
        return
    }
    val pager = rememberPagerState(initialPage = state.position) { queue.size }
    // The position, read fresh by the effects below (which the pager, not it, restarts).
    val playing = rememberUpdatedState(state.position)
    FollowPlayer(pager, state.position, queue.size)
    PlayOnSwipe(pager, queue, playing, d.vm)
    TrackTurn(pager, queue, playing, d.index, turning)
    val remote = LocalInput.current == Input.REMOTE
    HorizontalPager(
        state = pager,
        // On a remote the cover takes the highlight, and Left/Right go back a song and on a song.
        modifier = modifier.aspectRatio(1f).coverKeys(remote, d.vm::previous, d.vm::next),
        key = { page -> "$page/${queue.getOrNull(page)}" },
    ) { page ->
        CoverSide(page, pager, queue, d.index)
    }
}

/** The player moved on: follow it along. */
@Composable
private fun FollowPlayer(pager: PagerState, position: Int, count: Int) {
    LaunchedEffect(position, count) {
        if (pager.currentPage != position) {
            if (kotlin.math.abs(pager.currentPage - position) == 1) {
                pager.animateScrollToPage(position)
            } else {
                pager.scrollToPage(position)
            }
        }
    }
}

/** The person swiped to another cover: play it. */
@Composable
private fun PlayOnSwipe(pager: PagerState, queue: List<String>, playing: State<Int>, vm: AppViewModel) {
    LaunchedEffect(pager) {
        snapshotFlow { pager.settledPage }.collect { page ->
            if (page != playing.value && page in queue.indices) vm.skipTo(page)
        }
    }
}

/** Tell the waveform how far the cube is turned, and toward which song. */
@Composable
private fun TrackTurn(
    pager: PagerState,
    queue: List<String>,
    playing: State<Int>,
    index: LibraryIndex,
    turning: CoverTurn,
) {
    LaunchedEffect(pager, queue) {
        snapshotFlow { pager.currentPage + pager.currentPageOffsetFraction - playing.value }.collect { raw ->
            val neighbour = if (raw > 0) playing.value + 1 else playing.value - 1
            turning.toward = queue.getOrNull(neighbour)?.let(index::track)
            turning.amount = if (turning.toward == null) 0f else kotlin.math.abs(raw).coerceIn(0f, 1f)
        }
    }
}

/** On a remote the cover takes the highlight: Left back a song, Right on to the next. */
private fun Modifier.coverKeys(remote: Boolean, onPrevious: () -> Unit, onNext: () -> Unit): Modifier = if (!remote) {
    this
} else {
    remoteRing(corner = 8.dp).focusable().onPreviewKeyEvent { e ->
        if (e.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
        when (e.key) {
            Key.DirectionLeft -> {
                onPrevious()
                true
            }

            Key.DirectionRight -> {
                onNext()
                true
            }

            else -> false
        }
    }
}

/** One side of the cube: how far it's turned away, and the cover on it. */
@Composable
private fun CoverSide(page: Int, pager: PagerState, queue: List<String>, index: LibraryIndex) {
    val t = queue.getOrNull(page)?.let(index::track)
    // The covers are the sides of a cube (Oct 13): a swipe turns it on the shared edge.
    // How far this side is turned away: 0 facing, -1 a whole side to the left, 1 to the right.
    val turn = ((page - pager.currentPage) - pager.currentPageOffsetFraction).coerceIn(-1f, 1f)
    // Mid-turn the cube backs off a little, so its corners stay in view.
    val away = 1f - 0.12f * kotlin.math.sin(
        kotlin.math.PI.toFloat() * kotlin.math.abs(pager.currentPageOffsetFraction),
    )
    // The sides meet on a rounded edge, drawn in 3D (CubeFace.kt); the turning side gets less light.
    CubeFace(turn, away, Modifier.fillMaxSize()) {
        Artwork(t?.artUrl, t?.title ?: "", Modifier.fillMaxSize(), shape = RoundedCornerShape(0.dp))
    }
}

@Composable
private fun TopBar(playingFrom: PlayContext?, onClose: () -> Unit, onQueue: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(4.dp), verticalAlignment = Alignment.CenterVertically) {
        IconButton(
            onClick = onClose,
            modifier = Modifier.remoteRing(circle = true),
        ) { Icon(Icons.Filled.KeyboardArrowDown, "Close", modifier = Modifier.size(32.dp)) }
        Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
            if (playingFrom != null) {
                Text("PLAYING FROM", style = MaterialTheme.typography.labelSmall, color = MusicColors.subtext)
                Text(
                    playingFrom.label,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        IconButton(
            onClick = onQueue,
            modifier = Modifier.remoteRing(circle = true),
        ) { Icon(Icons.AutoMirrored.Filled.QueueMusic, "Queue") }
    }
}

@Composable
private fun Controls(d: ScreenData, track: Track, state: PlayerConnection.State, turning: CoverTurn) {
    TitleRow(d, track)
    Spacer(Modifier.height(8.dp))
    WaveformBar(d, track, state, turning)
    Spacer(Modifier.height(8.dp))
    PlayerButtons(d, state)
}

/** The title and the like button; the artist opens its page. */
@Composable
private fun TitleRow(d: ScreenData, track: Track) {
    val vm = d.vm
    val liked = track.id in d.collection.liked
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(
                track.title,
                style = MaterialTheme.typography.headlineSmall,
                maxLines = 1,
                modifier = Modifier.scrollingTitle(),
            )
            val by = track.artist.ifEmpty { track.album }
            if (by.isNotEmpty()) {
                Text(
                    by,
                    style = MaterialTheme.typography.bodyLarge,
                    color = MusicColors.subtext,
                    maxLines = 1,
                    modifier = Modifier.scrollingTitle().clickable(enabled = track.artist.isNotEmpty()) {
                        d.index.artistOf(track)?.let { vm.open(Route.Artist(it.id)) }
                    },
                )
            }
        }
        IconButton(onClick = { vm.toggleLiked(track) }, modifier = Modifier.remoteRing(circle = true)) {
            Icon(
                if (liked) Icons.Filled.Favorite else Icons.Filled.FavoriteBorder,
                "Like",
                tint = if (liked) MusicColors.green else MusicColors.text,
                modifier = Modifier.size(28.dp),
            )
        }
    }
}

/**
 * The waveform and the times either side of it. While the thumb is being dragged it follows the
 * finger; the song moves when it's let go. Both belong to the song: a new song starts with neither
 * (Oct 11: a held spot showed on the next song).
 */
@Composable
private fun WaveformBar(d: ScreenData, track: Track, state: PlayerConnection.State, turning: CoverTurn) {
    val vm = d.vm
    var seeking by remember(track.id) { mutableStateOf<Float?>(null) }
    val duration = state.durationMs.takeIf { it > 0 } ?: track.durationMs
    // Positions from before a seek are filtered out where they come in (PlayerConnection), and a
    // seek sets the position at once, so letting go needs nothing more here.
    val reported = if (duration > 0) state.positionMs.toFloat() / duration else 0f
    val position = seeking ?: reported
    val shapes = remember { mutableStateMapOf<String, ByteArray>() }
    val toward = turning.toward
    LaunchedEffect(
        track.id,
        track.waveUrl,
    ) { if (track.id !in shapes) vm.waveform(track)?.let { shapes[track.id] = it } }
    LaunchedEffect(
        toward?.id,
    ) { if (toward != null && toward.id !in shapes) vm.waveform(toward)?.let { shapes[toward.id] = it } }
    // Until the new song's shape is in (a moment, they're kept on the phone), the last one drawn stays.
    var shown by remember { mutableStateOf<ByteArray?>(null) }
    val current = shapes[track.id] ?: shown
    val bars = blendBars(current, toward?.let { shapes[it.id] }, turning.amount)
    SideEffect { if (shapes[track.id] != null) shown = shapes[track.id] }
    Waveform(
        bars = bars,
        progress = position.coerceIn(0f, 1f),
        onSeeking = { seeking = it },
        onSeekDone = {
            seeking?.let { vm.seekTo((it * duration).toLong()) }
            seeking = null
        },
        onStep = { forward ->
            val to = (state.positionMs + if (forward) 30_000 else -10_000).coerceIn(0, duration.coerceAtLeast(0))
            vm.seekTo(to)
        },
    )
    Row(Modifier.fillMaxWidth()) {
        Text(
            formatDuration((position * duration).toLong()),
            style = MaterialTheme.typography.labelSmall,
            color = MusicColors.subtext,
        )
        Spacer(Modifier.weight(1f))
        Text(formatDuration(duration), style = MaterialTheme.typography.labelSmall, color = MusicColors.subtext)
    }
}

/** Shuffle, back, play/pause, on, repeat: the row under the waveform. */
@Composable
private fun PlayerButtons(d: ScreenData, state: PlayerConnection.State) {
    val vm = d.vm
    Row(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(onClick = vm::toggleShuffle, modifier = Modifier.remoteRing(circle = true)) {
            Icon(Icons.Filled.Shuffle, "Shuffle", tint = if (state.shuffle) MusicColors.green else MusicColors.text)
        }
        IconButton(
            onClick = vm::previous,
            modifier = Modifier.remoteRing(circle = true).size(56.dp),
        ) { Icon(Icons.Filled.SkipPrevious, "Previous", modifier = Modifier.size(40.dp)) }
        PlayButton(state, vm::playPause)
        IconButton(
            onClick = vm::next,
            modifier = Modifier.remoteRing(circle = true).size(56.dp),
        ) { Icon(Icons.Filled.SkipNext, "Next", modifier = Modifier.size(40.dp)) }
        IconButton(onClick = vm::cycleRepeat, modifier = Modifier.remoteRing(circle = true)) {
            Icon(
                if (state.repeat == PlayerConnection.Repeat.ONE) Icons.Filled.RepeatOne else Icons.Filled.Repeat,
                "Repeat",
                tint = if (state.repeat == PlayerConnection.Repeat.OFF) MusicColors.text else MusicColors.green,
            )
        }
    }
}

/** The big play/pause button; on a TV the highlight starts here when the player opens. */
@Composable
private fun PlayButton(state: PlayerConnection.State, onClick: () -> Unit) {
    val focus = remember { FocusRequester() }
    FocusWhenOpened(focus)
    FilledIconButton(
        onClick = onClick,
        modifier = Modifier.focusRequester(focus).remoteRing(circle = true).size(68.dp),
        shape = CircleShape,
        colors = IconButtonDefaults.filledIconButtonColors(
            containerColor = MusicColors.text,
            contentColor = Color.Black,
        ),
    ) {
        when {
            state.isBuffering && !state.isPlaying -> CircularProgressIndicator(
                Modifier.size(28.dp),
                color = Color.Black,
                strokeWidth = 3.dp,
            )

            state.isPlaying -> Icon(Icons.Filled.Pause, "Pause", modifier = Modifier.size(38.dp))

            else -> Icon(Icons.Filled.PlayArrow, "Play", modifier = Modifier.size(38.dp))
        }
    }
}

/** On a remote, the highlight moves to [requester] as soon as it's drawn (tried each frame). */
@Composable
private fun FocusWhenOpened(requester: FocusRequester) {
    if (LocalInput.current != Input.REMOTE) return
    LaunchedEffect(Unit) {
        repeat(60) {
            withFrameNanos { }
            if (runCatching { requester.requestFocus() }.getOrDefault(false)) return@LaunchedEffect
        }
    }
}

/** [from]'s bars grown [amount] of the way toward [to]'s (either may be missing: low even bars). */
private fun blendBars(from: ByteArray?, to: ByteArray?, amount: Float): ByteArray? {
    if (amount <= 0f || to == null) return from
    if (from == null && amount >= 1f) return to
    val count = to.size.takeIf { it > 0 } ?: return from
    return ByteArray(count) { i ->
        val a = from?.let { (it[i * it.size / count].toInt() and 0xFF) / 255f } ?: 0.12f
        val b = (to[i].toInt() and 0xFF) / 255f
        ((a + (b - a) * amount) * 255f).toInt().coerceIn(0, 255).toByte()
    }
}

/**
 * The song's shape as the progress bar: one bar per slice of the song, its height how loud that
 * part is (worked out on the hub, server/src/music/wave.rs). Played bars are white, the rest grey. Tap or
 * drag anywhere on it to move through the song. Until the shape arrives, low even bars stand in.
 */
@Composable
private fun Waveform(
    bars: ByteArray?,
    progress: Float,
    onSeeking: (Float) -> Unit,
    onSeekDone: () -> Unit,
    onStep: (forward: Boolean) -> Unit = {
    },
) {
    // The touch handlers below are set up once; these keep them calling the newest callbacks, which
    // know the current song and its length. (They kept the first song's: letting go snapped the
    // song to a slightly wrong time, Oct 11.)
    val seeking = rememberUpdatedState(onSeeking)
    val done = rememberUpdatedState(onSeekDone)
    val step = rememberUpdatedState(onStep)
    val remote = LocalInput.current == Input.REMOTE
    Canvas(
        Modifier.fillMaxWidth().height(64.dp)
            // On a remote: highlighted like a button, Left back 10 s and Right on 30 s, as in the TV app.
            .waveformKeys(remote, step)
            .waveformGestures(seeking, done),
    ) {
        val count = bars?.size?.takeIf { it > 0 } ?: 80
        val slot = size.width / count
        val width = slot * 0.62f
        val least = 2.dp.toPx()
        for (i in 0 until count) {
            val loudness = bars?.let { (it[i].toInt() and 0xFF) / 255f } ?: 0.12f
            val height = (loudness * size.height).coerceAtLeast(least)
            drawRoundRect(
                color = if ((i + 0.5f) / count <= progress) MusicColors.text else MusicColors.faint,
                topLeft = Offset(i * slot + (slot - width) / 2, (size.height - height) / 2),
                size = Size(width, height),
                cornerRadius = CornerRadius(width / 2),
            )
        }
    }
}

/** On a remote the waveform takes the highlight: Left goes back 10 s, Right on 30 s. */
private fun Modifier.waveformKeys(remote: Boolean, step: State<(Boolean) -> Unit>): Modifier = if (!remote) {
    this
} else {
    remoteRing(corner = 8.dp).focusable().onPreviewKeyEvent { e ->
        if (e.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
        when (e.key) {
            Key.DirectionLeft -> {
                step.value(false)
                true
            }

            Key.DirectionRight -> {
                step.value(true)
                true
            }

            else -> false
        }
    }
}

/** Tap it, or drag along it, to move through the song. */
private fun Modifier.waveformGestures(seeking: State<(Float) -> Unit>, done: State<() -> Unit>): Modifier =
    pointerInput(Unit) {
        detectTapGestures { offset ->
            seeking.value((offset.x / size.width).coerceIn(0f, 1f))
            done.value()
        }
    }.pointerInput(Unit) {
        // A finger rolls back a little as it lifts, which pulled the bar back just as it was let go
        // (Oct 13, a few times): a small move against the way it's going is ignored, only a
        // real change of direction (more than ~12 dp) counts.
        val wobble = 12.dp.toPx()
        var held = 0f
        var way = 0f
        detectHorizontalDragGestures(
            onDragStart = {
                held = it.x
                way = 0f
            },
            onDragEnd = { done.value() },
            onDragCancel = { done.value() },
        ) { change, _ ->
            change.consume()
            val x = change.position.x
            val moved = x - held
            if (moved == 0f) return@detectHorizontalDragGestures
            val towards = kotlin.math.sign(moved)
            if (way == 0f || towards == way || kotlin.math.abs(moved) > wobble) {
                way = towards
                held = x
                seeking.value((held / size.width).coerceIn(0f, 1f))
            }
        }
    }

/**
 * What's playing and what's next, as the kit's rows: tap one to jump to it, ✕ to take it out, and
 * move it by its handle: dragged on a touch screen (app.hub.ui.moveDrag), or with the remote by
 * holding Select for Move mode then Up/Down (app.hub.ui.moveKeys). Both go a place at a time
 * through the same move.
 */
@Composable
private fun QueueView(d: ScreenData, state: PlayerConnection.State) {
    val vm = d.vm
    val drag = remember { MoveDragState() }
    val rowHeightPx = with(LocalDensity.current) { mediaRowHeight(LocalInput.current).toPx() }
    // On the remote: which queue position is being moved (Move mode), if any.
    var movingAt by remember { mutableStateOf<Int?>(null) }
    BackHandler(enabled = movingAt != null) { movingAt = null }
    // What a drag or a key asks about the queue: the newest state, not the one it was set up with.
    val latest = rememberUpdatedState(state)
    Column(Modifier.fillMaxSize()) {
        QueueHeader { vm.showQueue(false) }
        LazyColumn(
            Modifier.fillMaxSize().moveKeys(
                moving = movingAt != null,
                onMove = { down -> movingAt = movingAt?.let { moveStep(it, down, latest.value, vm) ?: it } },
                onDone = { movingAt = null },
            ),
            contentPadding = PaddingValues(bottom = 24.dp),
        ) {
            val current = state.currentId?.let(d.index::track)
            if (current != null) {
                item { SectionTitle("Now playing") }
                item(key = "now") { QueueNowPlaying(current) }
            }
            if (state.upNext.isNotEmpty()) item { SectionTitle("Next up") }
            items(upNextRows(state), key = { it.third }) { (position, id, key) ->
                val t = d.index.track(id) ?: return@items
                QueueRow(d, t, position, key, movingAt, drag, rowHeightPx, latest) { movingAt = it }
            }
        }
    }
}

/** Moves the song at [from] a place up or down; returns where it went, or null at an end. */
private fun moveStep(from: Int, down: Boolean, state: PlayerConnection.State, vm: AppViewModel): Int? {
    val to = if (down) from + 1 else from - 1
    if (to <= state.position || to > state.queue.lastIndex) return null
    vm.moveInQueue(from, to)
    return to
}

/** The queue's title, and the way back to the player. */
@Composable
private fun QueueHeader(onBack: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(4.dp), verticalAlignment = Alignment.CenterVertically) {
        IconButton(
            onClick = onBack,
            modifier = Modifier.remoteRing(circle = true),
        ) { Icon(Icons.Filled.KeyboardArrowDown, "Back to player", modifier = Modifier.size(32.dp)) }
        Text("Queue", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
    }
}

/** The song playing now, at the top of the queue. */
@Composable
private fun QueueNowPlaying(current: Track) {
    MediaRow(
        current.title,
        current.subtitle(),
        onClick = {},
        marked = true,
        leading = { Artwork(current.artUrl, current.title, Modifier.size(48.dp)) },
    )
}

/** One song next up: tap it to jump to it, its handle (or Select held, then Up/Down) to move it. */
@Composable
private fun QueueRow(
    d: ScreenData,
    t: Track,
    position: Int,
    key: String,
    movingAt: Int?,
    drag: MoveDragState,
    rowHeightPx: Float,
    latest: State<PlayerConnection.State>,
    onMoving: (Int?) -> Unit,
) {
    val vm = d.vm
    val at by rememberUpdatedState(position)
    // Where this song is during a drag: steps are sent at once, before the queue catches up.
    var dragAt by remember { mutableStateOf<Int?>(null) }
    val dragging = drag.dragging == key
    MediaRow(
        title = t.title,
        subtitle = t.subtitle(),
        onClick = { vm.skipTo(position) },
        onLongClick = { onMoving(position) },
        moving = movingAt == position || dragging,
        modifier = Modifier
            .zIndex(if (dragging) 1f else 0f)
            .graphicsLayer { translationY = drag.offsetFor(key) }
            .background(if (dragging) MusicColors.highlight else Color.Transparent),
        leading = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier.size(40.dp).moveDrag(
                        state = drag,
                        key = key,
                        rowHeightPx = rowHeightPx,
                        onMove = { down -> dragAt = moveStep(dragAt ?: at, down, latest.value, vm) ?: dragAt },
                        onDone = { dragAt = null },
                    ),
                    contentAlignment = Alignment.Center,
                ) { Icon(Icons.Filled.DragHandle, "Drag to move", tint = MusicColors.subtext) }
                Artwork(t.artUrl, t.title, Modifier.size(48.dp))
            }
        },
        trailing = {
            IconButton(
                onClick = { vm.removeFromQueue(position) },
                modifier = Modifier.remoteRing(circle = true),
            ) { Icon(Icons.Filled.Close, "Remove from queue", tint = MusicColors.subtext) }
        },
    )
}

/** Each song next up, where it is, and a key that stays with it (its id, and which copy it is). */
private fun upNextRows(state: PlayerConnection.State): List<Triple<Int, String, String>> {
    val seen = HashMap<String, Int>()
    return state.upNext.mapIndexed { i, id ->
        Triple(
            state.position + 1 + i,
            id,
            "$id#${seen.merge(id, 1, Int::plus)}",
        )
    }
}

/**
 * A title too long for its line scrolls through, stopping a moment at the start each time round
 * (Oct 13); one that fits stays still. Keyed by nothing: a new song starts it over.
 */
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
private fun Modifier.scrollingTitle(): Modifier = basicMarquee(
    iterations = Int.MAX_VALUE,
    initialDelayMillis = 1_500,
    repeatDelayMillis = 1_500,
    spacing = MarqueeSpacing(40.dp),
    velocity = 40.dp,
)
