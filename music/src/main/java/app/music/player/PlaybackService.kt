package app.music.player

import android.app.PendingIntent
import android.content.Intent
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.ShuffleOrder.DefaultShuffleOrder
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import app.hub.diagnostics.EventLog
import app.hub.player.ByteCounter
import app.music.MusicApp
import app.music.repository.SmartShuffle
import app.music.ui.MainActivity

/**
 * Plays the music, in the background as well as in front: Android keeps this service (and its
 * notification) while music plays, and its media session is what the lock screen, headphones,
 * Bluetooth and car controls talk to. The app's screens talk to it through [PlayerConnection].
 */
@OptIn(UnstableApi::class)
class PlaybackService : MediaSessionService() {
    private var session: MediaSession? = null
    private var diagnostics: PlaybackDiagnostics? = null

    override fun onCreate() {
        super.onCreate()
        val container = (application as MusicApp).container
        // Every byte the player reads, for the log's data rates (PlaybackDiagnostics). Files too: a
        // downloaded song is read from the phone, and its rate still belongs in the log.
        val bytesReceived = java.util.concurrent.atomic.AtomicLong()
        val counter = ByteCounter(bytesReceived, networkOnly = false)
        val http = container.http
        val player = ExoPlayer.Builder(this)
            // Downloaded songs from the phone's own files; everything else over the app's HTTP client,
            // which knows the hub away from home (key and certificate).
            .setMediaSourceFactory(
                DefaultMediaSourceFactory(
                    DefaultDataSource.Factory(this, OkHttpDataSource.Factory(http)).setTransferListener(counter),
                ),
            )
            // Music: pauses for calls and other apps, ducks for navigation prompts.
            .setAudioAttributes(
                AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build(),
                true,
            )
            // Headphones unplugged or Bluetooth gone: pause rather than play out loud.
            .setHandleAudioBecomingNoisy(true)
            // Keeps the phone's Wi-Fi awake while streaming with the screen off.
            .setWakeMode(C.WAKE_MODE_NETWORK)
            .build()
        player.addListener(object : Player.Listener {
            override fun onPlayerError(error: PlaybackException) {
                EventLog.error(
                    "playback_error",
                    error,
                    "code" to error.errorCodeName,
                    "track" to player.currentMediaItem?.mediaId,
                )
            }
        })
        // Every song's start, end, stalls and errors, and a health line each minute (PlaybackDiagnostics).
        diagnostics = PlaybackDiagnostics(
            player,
            android.net.Uri.parse(container.hubSettings.remoteUrl).host,
            bytesReceived,
        ) { id, played, length, how ->
            container.history.record(id, played, length, how)
        }
        // Shuffle is the smart shuffle (repository/SmartShuffle): whenever it's on and the queue
        // changes, the order is worked out from likes and listening, the playing song first.
        player.addListener(object : Player.Listener {
            // The queue the order was made for. Setting an order is itself reported as the queue
            // changing, so without this it reshuffled itself over and over (seen in the log, Oct 12).
            private var orderedFor: List<String>? = null

            fun apply(force: Boolean) {
                if (!player.shuffleModeEnabled || player.mediaItemCount < 2) return
                val ids = (0 until player.mediaItemCount).map { player.getMediaItemAt(it).mediaId }
                if (!force && ids == orderedFor) return
                orderedFor = ids
                run {
                    val liked = container.collection.state.value.liked.toHashSet()
                    val order = SmartShuffle.order(
                        ids,
                        first = player.currentMediaItemIndex.takeIf { it in ids.indices },
                        history = container.history::entry,
                        liked = { it in liked },
                        artistOf = { container.library.track(it)?.artist.orEmpty() },
                    )
                    player.setShuffleOrder(DefaultShuffleOrder(order.toIntArray(), System.nanoTime()))
                    EventLog.event("smart_shuffle", "tracks" to ids.size)
                }
            }

            override fun onShuffleModeEnabledChanged(shuffleModeEnabled: Boolean) = apply(force = shuffleModeEnabled)

            override fun onTimelineChanged(timeline: androidx.media3.common.Timeline, reason: Int) {
                if (reason == Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED) apply(force = false)
            }
        })
        val open = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        session = MediaSession.Builder(this, player).setSessionActivity(open).build()
        EventLog.event("playback_service_started")
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = session

    /** Swiped away from recents: keep playing if it's playing, otherwise go. */
    override fun onTaskRemoved(rootIntent: Intent?) {
        val player = session?.player ?: return stopSelf()
        val nothingToPlay = !player.playWhenReady || player.mediaItemCount == 0
        if (nothingToPlay || player.playbackState == Player.STATE_ENDED) stopSelf()
    }

    override fun onDestroy() {
        diagnostics?.release()
        diagnostics = null
        session?.run {
            player.release()
            release()
        }
        session = null
        EventLog.event("playback_service_stopped")
        super.onDestroy()
    }
}
