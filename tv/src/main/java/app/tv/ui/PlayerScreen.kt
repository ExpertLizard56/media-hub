package app.tv.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Text
import app.tv.player.LivePlayer
import app.tv.player.PlayerStatus
import app.tv.player.TimeshiftStatus
import kotlinx.coroutines.delay
import java.time.Duration
import java.time.ZonedDateTime

@Composable
fun PlayerScreen(
    player: LivePlayer,
    /** The channel playing, as its list row: name, logo, and what's on (for the banner). */
    row: ChannelRow?,
    /** A downloaded update's version: a small note in the corner, never over what's on (UpdateNote). */
    updateReady: String?,
    onZap: (Int) -> Unit,
    onBack: () -> Unit,
) {
    val channel = row?.channel
    val status by player.status.collectAsState()
    val focus = remember { FocusRequester() }
    val showBanner = remember { mutableStateOf(true) }
    // Bumped to bring the banner up for another few seconds (a pause, a skip).
    val bannerShown = remember { mutableIntStateOf(0) }

    // The banner comes up on every channel start and change, and on each pause or skip.
    LaunchedEffect(channel?.id, bannerShown.intValue) {
        showBanner.value = true
        delay(BANNER_MS)
        showBanner.value = false
    }

    // Where playback is in the channel's recording: paused, how far behind live.
    val timeshift by produceState<TimeshiftStatus?>(null, player) {
        while (true) {
            value = player.timeshift()
            delay(TIMESHIFT_POLL_MS)
        }
    }
    // The remote's keys, cable-box style. Kept across redraws, so a held Right stays held.
    val keys = remember(player, onZap) {
        PlayerKeys(
            player = player,
            onZap = onZap,
            onBanner = { bannerShown.intValue++ },
            onToggleBanner = { showBanner.value = !showBanner.value },
            isPaused = { timeshift?.paused == true },
        )
    }

    // "Starts 1:00 PM — until then…" stays up until the event starts, not just for the banner's 4 s.
    var waitingForStart by remember(channel?.id) { mutableStateOf(channel?.let(::notStartedYet) == true) }
    LaunchedEffect(channel?.id) {
        val start = channel?.let(::upcomingStart) ?: return@LaunchedEffect
        delay(Duration.between(ZonedDateTime.now(), start).toMillis().coerceAtLeast(0))
        waitingForStart = false
    }

    Box(
        Modifier
            .fillMaxSize()
            .focusRequester(focus)
            .onKeyEvent { event -> keys.key(event) }
            .focusable(),
    ) {
        // The picture itself is the app's one video window, under this screen (MainActivity).
        PlayerOverlays(row, updateReady, timeshift, status, showBanner.value, waitingForStart)
    }
    BackHandler(onBack = onBack)
    LaunchedEffect(Unit) { focus.requestFocus() }
}

/**
 * The player's keys, cable-box style (Sep 30): Select pauses and plays, Left goes
 * back 10 s, Right forward 30 s, Right held goes to live. The remote's media keys too.
 */
private class PlayerKeys(
    private val player: LivePlayer,
    private val onZap: (Int) -> Unit,
    /** Bring the banner up for another few seconds. */
    private val onBanner: () -> Unit,
    /** Select on a stream that can't be paused: the banner up or down. */
    private val onToggleBanner: () -> Unit,
    /** Whether playback is paused now. */
    private val isPaused: () -> Boolean,
) {
    // Right held: gone to live, so letting go doesn't also skip forward.
    private var rightHeld = false

    /** One key: true when it was the player's. */
    fun key(event: KeyEvent): Boolean {
        if (event.key == Key.DirectionRight) return rightKey(event)
        if (event.type != KeyEventType.KeyDown) return false
        return press(event.key)
    }

    /** Right in any form: held, it goes to live once; released after a press, it skips forward. */
    private fun rightKey(event: KeyEvent): Boolean {
        // Held: repeats (or, through Button Mapper, one ACTION_MULTIPLE) go to live, once.
        val repeat =
            event.type == KeyEventType.Unknown ||
                (event.type == KeyEventType.KeyDown && event.nativeKeyEvent.repeatCount > 0)
        if (repeat && !rightHeld) {
            rightHeld = true
            player.jumpToLive()
            onBanner()
        }
        if (event.type == KeyEventType.KeyUp) {
            if (!rightHeld) {
                player.skip(SKIP_FORWARD_MS)
                onBanner()
            }
            rightHeld = false
        }
        return true
    }

    /** A pressed key, by what it does: zapping, pausing and playing, skipping. */
    private fun press(key: Key): Boolean = when (key) {
        // TiVimate's direction: CH+ goes to the previous (lower)
        // channel in the list, CH- to the next. D-pad Up/Down are kept free for an
        // on-screen channel list / guide later.
        Key.ChannelUp -> {
            onZap(-1)
            true
        }

        Key.ChannelDown -> {
            onZap(1)
            true
        }

        Key.DirectionCenter, Key.Enter, Key.MediaPlayPause -> {
            // A stream that can't be paused: Select just brings the banner up or down.
            if (player.canPause) {
                player.togglePause()
                onBanner()
            } else {
                onToggleBanner()
            }
            true
        }

        Key.MediaPlay -> {
            if (isPaused()) player.togglePause()
            onBanner()
            true
        }

        Key.MediaPause -> {
            if (!isPaused()) player.togglePause()
            onBanner()
            true
        }

        Key.DirectionLeft, Key.MediaRewind, Key.MediaSkipBackward -> {
            player.skip(-SKIP_BACK_MS)
            onBanner()
            true
        }

        Key.MediaFastForward, Key.MediaSkipForward -> {
            player.skip(SKIP_FORWARD_MS)
            onBanner()
            true
        }

        else -> false
    }
}

/** Everything over the picture: the channel banner, the update note, and the behind-live reminder. */
@Composable
private fun BoxScope.PlayerOverlays(
    row: ChannelRow?,
    updateReady: String?,
    shift: TimeshiftStatus?,
    status: PlayerStatus?,
    showBanner: Boolean,
    waitingForStart: Boolean,
) {
    val behind = behindLive(shift)
    val trouble = troubleText(status)
    val paused = shift?.paused == true
    // One box along the bottom for everything about the channel: what's on (while the banner is
    // up, and all the while it's paused), an event's "may not be on until it starts" (until it
    // starts), and tuning or trouble.
    val bannerUp = showBanner || paused
    val bannerSays = bannerUp || waitingForStart || trouble != null
    if (row != null && bannerSays) {
        ChannelBanner(
            row,
            bannerUp,
            waitingForStart,
            statusLine(trouble, paused, behind),
            Modifier.align(Alignment.BottomCenter),
        )
    }
    // A new version waiting while watching: a small note in the corner (the remote's keys are the
    // player's, so there's nothing to press here: Back shows the guide, with the bar above the
    // list). Only while the banner is up (a zap or a key press), so it never sits on the picture for
    // the hours an update can wait.
    if (bannerUp) updateReady?.let { UpdateNote(it, Modifier.align(Alignment.TopStart).padding(40.dp)) }
    // Behind live with the banner down: a reminder in the corner that this isn't live.
    if (behind != null && !bannerUp) BehindLiveNote(behind)
}

/** "12:05 behind live" in the corner, while the banner is down. */
@Composable
private fun BoxScope.BehindLiveNote(behind: String) {
    Text(
        behind,
        color = Color.White,
        style = BannerLineStyle,
        modifier = Modifier
            .align(Alignment.TopEnd)
            .padding(40.dp)
            .background(BannerBackground, RoundedCornerShape(8.dp))
            .padding(horizontal = 14.dp, vertical = 8.dp),
    )
}

/** Far enough behind live to say so ("12:05 behind live"), else null. */
private fun behindLive(shift: TimeshiftStatus?): String? =
    shift?.behindMs?.takeIf { it >= BEHIND_SHOWN_MS }?.let { "${clock(it)} behind live" }

/** Tuning, buffering, or what went wrong: what the banner says instead of the channel's details. */
private fun troubleText(status: PlayerStatus?): String? = when (status) {
    PlayerStatus.Starting -> "Tuning…"
    PlayerStatus.Buffering -> "Buffering…"
    is PlayerStatus.Failed -> status.message
    else -> null
}

/** Paused, or watching behind live: said at the end of the name's line, like tuning. */
private fun statusLine(trouble: String?, paused: Boolean, behind: String?): String? =
    trouble ?: if (paused) listOfNotNull("Paused", behind).joinToString(" · ") else behind

/** How long the banner stays up on a channel start or change. */
private const val BANNER_MS = 5_000L
private const val SKIP_BACK_MS = 10_000L
private const val SKIP_FORWARD_MS = 30_000L

/** How often the screen asks where playback is in the recording. */
private const val TIMESHIFT_POLL_MS = 500L

/** Less behind live than this counts as live (the player's own buffer wobbles). */
private const val BEHIND_SHOWN_MS = 3_000L

/** "2:05", or "1:02:05" past an hour. */
internal fun clock(ms: Long): String {
    val seconds = ms / 1000
    return if (seconds >= 3600) {
        "%d:%02d:%02d".format(seconds / 3600, seconds / 60 % 60, seconds % 60)
    } else {
        "%d:%02d".format(seconds / 60, seconds % 60)
    }
}
