package app.tv.ui.ondemand

import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.Forward30
import androidx.compose.material.icons.filled.Layers
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Replay
import androidx.compose.material.icons.filled.Replay10
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.Subtitles
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.hub.ui.requestFocusWhenReady
import app.tv.player.PlayerStatus
import app.tv.player.SubtitleSize
import app.tv.player.TitlePlayer
import app.tv.player.TitleSurface
import app.tv.player.TitleTrack
import app.tv.ui.BannerBackground
import app.tv.ui.LiveRed
import app.tv.ui.MessageScreen
import app.tv.ui.clock
import kotlinx.coroutines.delay

private const val CONTROLS_MS = 5_000L
private const val CLOCK_MS = 500L
private const val SKIP_BACK_MS = -10_000L
private const val SKIP_FORWARD_MS = 30_000L

/** One press of Show sooner or Show later. */
private const val SUBTITLE_STEP_MS = 250L

private enum class TrackMenu { SOUND, SUBTITLES, SUBTITLE_SIZE, SUBTITLE_TIMING }

/** A movie or episode playing, or what's stopping it. */
@Composable
internal fun TitlePlayerScreen(on: Watching, versions: VersionList?, viewModel: OnDemandViewModel) {
    val player by viewModel.player.collectAsStateWithLifecycle()
    val name = listOfNotNull(on.title.name, on.episode?.code, on.episode?.name).joinToString("  ·  ")
    val playing = player
    Box(Modifier.fillMaxSize().background(Color.Black)) {
        when {
            on.problem != null -> MessageScreen(
                "$name\n${on.problem}",
                listOf("Try again" to viewModel::tryAgain, "Back" to viewModel::back),
            )

            on.version == null || playing == null -> Centered("$name\nLooking for a version to play…")

            else -> Player(playing, on, name, versions != null, viewModel)
        }
    }
}

@Composable
private fun Player(player: TitlePlayer, on: Watching, name: String, versionsOpen: Boolean, viewModel: OnDemandViewModel) {
    val status by player.status.collectAsStateWithLifecycle()
    val paused by player.paused.collectAsStateWithLifecycle()
    val subtitleSize by viewModel.subtitleSize.collectAsStateWithLifecycle()
    val note by player.note.collectAsStateWithLifecycle()
    val keys = remember { FocusRequester() }
    val buttons = remember { FocusRequester() }
    var controls by remember { mutableStateOf(true) }
    // Bumped by every press, so the controls stay for a few seconds after the last one.
    var pressed by remember { mutableIntStateOf(0) }
    var menu by remember { mutableStateOf<TrackMenu?>(null) }
    var onPicture by remember { mutableStateOf(false) }
    // Bumped by Down: the highlight goes to the buttons, once they're on screen.
    var toButtons by remember { mutableIntStateOf(0) }
    val covered = menu != null || versionsOpen
    fun show() {
        controls = true
        pressed++
    }

    LaunchedEffect(on.videoId, on.version) { show() }
    LaunchedEffect(controls, pressed, paused, covered) {
        if (!controls || paused || covered) return@LaunchedEffect
        delay(CONTROLS_MS)
        // The highlight first, or it would be lost with the button it's on.
        keys.requestFocus()
        controls = false
    }

    LaunchedEffect(toButtons) { if (toButtons > 0) buttons.requestFocusWhenReady() }

    TitleSurface(player, paused, raised = controls, subtitleSize, Modifier.fillMaxSize())
    val failed = status as? PlayerStatus.Failed
    if (failed != null) {
        MessageScreen(
            "$name\n${failed.message}",
            listOf(
                "Versions" to { viewModel.showVersions(on.title, on.episode) },
                "Try again" to viewModel::tryAgain,
                "Back" to viewModel::back,
            ),
        )
        return
    }
    Box(
        Modifier
            .fillMaxSize()
            .onPreviewKeyEvent {
                if (it.type == KeyEventType.KeyDown) {
                    viewModel.attended()
                    pressed++
                }
                false
            }
            .focusRequester(keys)
            .onFocusChanged { onPicture = it.isFocused }
            .onKeyEvent {
                if (it.type != KeyEventType.KeyDown || covered) return@onKeyEvent false
                val media = when (it.key) {
                    Key.MediaPlayPause -> player.togglePause()
                    Key.MediaPlay -> player.setPaused(false)
                    Key.MediaPause -> player.setPaused(true)
                    Key.MediaRewind -> player.skip(SKIP_BACK_MS)
                    Key.MediaFastForward -> player.skip(SKIP_FORWARD_MS)
                    Key.MediaNext -> viewModel.playNext()
                    else -> null
                }
                // With the highlight on a button, the arrows and Select are the buttons' own.
                if (media == null && !onPicture) return@onKeyEvent false
                if (media == null) when (it.key) {
                    Key.DirectionCenter, Key.Enter, Key.NumPadEnter, Key.Spacebar -> player.togglePause()
                    Key.DirectionLeft -> player.skip(SKIP_BACK_MS)
                    Key.DirectionRight -> player.skip(SKIP_FORWARD_MS)
                    Key.DirectionUp -> Unit
                    Key.DirectionDown -> toButtons++
                    else -> return@onKeyEvent false
                }
                show()
                true
            }
            .focusable()
            .pointerInput(Unit) { detectTapGestures { if (controls) controls = false else show() } },
    ) {
        if (status == PlayerStatus.Starting) Centered("$name\nStarting…")
        if (status == PlayerStatus.Buffering && !controls) Centered("Loading…")
        if (controls) {
            Controls(
                player,
                name,
                listOfNotNull(note, "Loading…".takeIf { status == PlayerStatus.Buffering }).joinToString("  ·  "),
                paused,
                buttons,
                viewModel,
                onUp = { keys.requestFocus() },
                onPressed = ::show,
                onMenu = { menu = it },
                onVersions = { viewModel.showVersions(on.title, on.episode) },
                modifier = Modifier.align(Alignment.BottomStart),
            )
        }
    }
    menu?.let {
        // Each a list of its own, with its own highlight.
        key(it) { TrackPanel(it, player, viewModel, onMenu = { next -> menu = next }) { menu = null } }
    }
    // Starts on the picture, where Left and Right skip; back from a list over it, to the button
    // that opened it if it's still there.
    var wasCovered by remember { mutableStateOf(false) }
    LaunchedEffect(covered) {
        if (!covered && (!wasCovered || !controls || buttons.requestFocusWhenReady(maxFrames = 2) < 0)) {
            keys.requestFocusWhenReady()
        }
        wasCovered = covered
    }
}

/** The name, how far in, and the buttons, along the bottom. */
@Composable
private fun Controls(
    player: TitlePlayer,
    name: String,
    note: String,
    paused: Boolean,
    buttons: FocusRequester,
    viewModel: OnDemandViewModel,
    onUp: () -> Unit,
    onPressed: () -> Unit,
    onMenu: (TrackMenu) -> Unit,
    onVersions: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val tracks by player.tracks.collectAsStateWithLifecycle()
    val next = viewModel.next()
    Column(
        modifier
            .fillMaxWidth()
            .background(Brush.verticalGradient(listOf(Color.Transparent, Color(0xE6000000))))
            // A tap between the buttons isn't one on the picture.
            .pointerInput(Unit) { detectTapGestures { onPressed() } }
            .padding(start = 40.dp, end = 40.dp, top = 40.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        BasicText(
            name,
            style = TextStyle(fontSize = 20.sp, fontWeight = FontWeight.Medium, color = Color.White),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (note.isNotEmpty()) BasicText(note, style = SmallStyle)
        Progress(player, onPressed)
        LazyRow(
            Modifier
                .onPreviewKeyEvent {
                    val up = it.type == KeyEventType.KeyDown && it.key == Key.DirectionUp
                    if (up) onUp()
                    up
                }
                .focusRestorer(buttons),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            item("pause") {
                PillButton(
                    if (paused) "Play" else "Pause",
                    onClick = {
                        player.togglePause()
                        onPressed()
                    },
                    modifier = Modifier.focusRequester(buttons),
                    icon = if (paused) Icons.Filled.PlayArrow else Icons.Filled.Pause,
                )
            }
            fun button(label: String, icon: ImageVector, onClick: () -> Unit) = item(label) {
                PillButton(
                    label,
                    onClick = {
                        onPressed()
                        onClick()
                    },
                    icon = icon,
                )
            }
            button("Back 10", Icons.Filled.Replay10) { player.skip(SKIP_BACK_MS) }
            button("On 30", Icons.Filled.Forward30) { player.skip(SKIP_FORWARD_MS) }
            if (tracks.audio.size > 1) button("Sound", Icons.AutoMirrored.Filled.VolumeUp) { onMenu(TrackMenu.SOUND) }
            if (tracks.subtitles.isNotEmpty()) button("Subtitles", Icons.Filled.Subtitles) { onMenu(TrackMenu.SUBTITLES) }
            button("Versions", Icons.Filled.Layers, onVersions)
            if (next != null) button("Next: ${next.code}", Icons.Filled.SkipNext, viewModel::playNext)
            button("Start over", Icons.Filled.Replay) { player.seekTo(0) }
        }
    }
}

/** How far in, what's loaded ahead, and the times; on a touch screen, a tap or a drag goes there. */
@Composable
private fun Progress(player: TitlePlayer, onPressed: () -> Unit) {
    var position by remember(player) { mutableLongStateOf(player.positionMs) }
    var buffered by remember(player) { mutableLongStateOf(player.bufferedMs) }
    var duration by remember(player) { mutableLongStateOf(player.durationMs) }
    // Where a finger has it, until it lets go.
    var dragged by remember { mutableStateOf<Float?>(null) }
    LaunchedEffect(player) {
        while (true) {
            position = player.positionMs
            buffered = player.bufferedMs
            duration = player.durationMs
            delay(CLOCK_MS)
        }
    }
    fun part(ms: Long) = if (duration > 0) (ms.toFloat() / duration).coerceIn(0f, 1f) else 0f
    val at = dragged?.let { (it * duration).toLong() } ?: position
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        BasicText(clock(at), style = SmallStyle)
        Box(
            Modifier
                .weight(1f)
                .height(24.dp)
                .pointerInput(player) {
                    detectTapGestures {
                        if (duration > 0) player.seekTo((it.x / size.width * duration).toLong())
                        onPressed()
                    }
                }
                .pointerInput(player) {
                    detectHorizontalDragGestures(
                        onDragEnd = {
                            dragged?.let { if (duration > 0) player.seekTo((it * duration).toLong()) }
                            dragged = null
                        },
                        onDragCancel = { dragged = null },
                    ) { change, _ ->
                        dragged = (change.position.x / size.width).coerceIn(0f, 1f)
                        onPressed()
                    }
                },
            contentAlignment = Alignment.CenterStart,
        ) {
            val bar = Modifier.height(5.dp)
            val shape = RoundedCornerShape(3.dp)
            Spacer(bar.fillMaxWidth().background(Color(0x40FFFFFF), shape))
            Spacer(bar.fillMaxWidth(part(buffered)).background(Color(0x59FFFFFF), shape))
            Spacer(bar.fillMaxWidth(part(at)).background(LiveRed, shape))
        }
        BasicText(if (duration > 0) clock(duration) else "", style = SmallStyle)
    }
}

@Composable
private fun TrackPanel(
    menu: TrackMenu,
    player: TitlePlayer,
    viewModel: OnDemandViewModel,
    onMenu: (TrackMenu) -> Unit,
    onClose: () -> Unit,
) {
    val tracks by player.tracks.collectAsStateWithLifecycle()
    fun choice(track: TitleTrack, onChoose: () -> Unit) = Choice(
        track.name,
        "This device can't play it".takeIf { !track.playable },
        track.selected,
    ) {
        if (track.playable) onChoose()
        onClose()
    }
    val size by viewModel.subtitleSize.collectAsStateWithLifecycle()
    val laterMs by player.subtitlesLaterMs.collectAsStateWithLifecycle()
    val on = tracks.subtitles.any { it.selected }
    when (menu) {
        TrackMenu.SOUND -> ChoicePanel(
            "Sound",
            tracks.audio.map { choice(it) { player.chooseAudio(it.id) } },
            note = null,
            onClose = onClose,
        )

        TrackMenu.SUBTITLES -> ChoicePanel(
            "Subtitles",
            listOf(
                Choice("Off", null, chosen = !on) {
                    player.chooseSubtitles(null)
                    onClose()
                },
            ) + tracks.subtitles.map { choice(it) { player.chooseSubtitles(it.id) } } + if (!on) {
                emptyList()
            } else {
                listOf(
                    Choice("Size", size.label, chosen = false) { onMenu(TrackMenu.SUBTITLE_SIZE) },
                    Choice("Timing", timing(laterMs), chosen = false) { onMenu(TrackMenu.SUBTITLE_TIMING) },
                )
            },
            note = null,
            onClose = onClose,
        )

        TrackMenu.SUBTITLE_SIZE -> ChoicePanel(
            "Subtitle size",
            SubtitleSize.entries.map { Choice(it.label, null, chosen = it == size) { viewModel.setSubtitleSize(it) } },
            note = "Subtitles that are pictures (PGS, from discs) stay the size they are.",
            onClose = { onMenu(TrackMenu.SUBTITLES) },
        )

        TrackMenu.SUBTITLE_TIMING -> ChoicePanel(
            "Subtitle timing",
            listOf(
                Choice("Show sooner", "If they come after the voices", chosen = false) { player.shiftSubtitles(-SUBTITLE_STEP_MS) },
                Choice("Show later", "If they come before the voices", chosen = false) { player.shiftSubtitles(SUBTITLE_STEP_MS) },
                Choice("As the file has them", null, chosen = laterMs == 0L) { player.shiftSubtitles(-laterMs) },
            ),
            note = "Now: ${timing(laterMs)}. For this film only.",
            onClose = { onMenu(TrackMenu.SUBTITLES) },
        )
    }
}

/** "0.25 s later". */
private fun timing(laterMs: Long): String = when {
    laterMs == 0L -> "as the file has them"
    laterMs > 0 -> "${laterMs / 1000.0} s later"
    else -> "${-laterMs / 1000.0} s sooner"
}

@Composable
private fun Centered(text: String) = Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
    BasicText(
        text,
        Modifier.background(BannerBackground, RoundedCornerShape(10.dp)).padding(horizontal = 20.dp, vertical = 12.dp),
        style = TextStyle(
            fontSize = 18.sp,
            lineHeight = 26.sp,
            color = Color.White,
            textAlign = TextAlign.Center,
        ),
    )
}
