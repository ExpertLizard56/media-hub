package app.music.player

import android.os.SystemClock
import androidx.annotation.OptIn
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.HttpDataSource
import androidx.media3.exoplayer.DecoderReuseEvaluation
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.analytics.AnalyticsListener.EventTime
import androidx.media3.exoplayer.source.LoadEventInfo
import androidx.media3.exoplayer.source.MediaLoadData
import app.hub.diagnostics.EventLog
import app.hub.player.PlaybackLog
import java.io.IOException
import java.util.concurrent.atomic.AtomicLong

/**
 * The music side of the event log. What every app logs the same way (stalls as buffer_underrun,
 * audio_underrun, audio_sink_error, the decoder, playback_health each minute while playing) is the
 * shared [PlaybackLog] (platform-player), under "track"; this adds the song's own events:
 *
 * - track_playing: a song started making sound, and how long that took (ms) from being asked for
 * - track_session: when a song ends, everything about it: where it played from (the phone's copy,
 *   the hub at home or away, the small copy), how long it played, how it ended (finished,
 *   skipped, replaced, error, stopped), seeks, stalls and their total length, sound running dry,
 *   errors, the decoder and the file's format, and the data rate
 * - load_error: a song (or part of one) couldn't be fetched: the HTTP code or the error
 * - paused / resumed / suppressed: who paused it (the person, a call, headphones unplugged…)
 * - seek: from where to where
 *
 * The health line carries the source, then (after the data rate) what's buffered ahead, stalls and
 * underruns since the last one, and where the song is, so "it keeps cutting out" can be matched to
 * what the phone saw. [remoteHost] is the hub's internet name: a song fetched from it was played
 * away from home.
 */
@OptIn(UnstableApi::class)
class PlaybackDiagnostics(
    private val player: ExoPlayer,
    private val remoteHost: String?,
    /** Every byte the player fetches (the data source's [app.hub.player.ByteCounter]). */
    private val bytesReceived: AtomicLong,
    /** Each song as it ends: id, ms heard, length (ms, 0 if unknown), how it ended. For the listening history. */
    private val onEnded: (trackId: String, playedMs: Long, durationMs: Long, how: String) -> Unit = { _, _, _, _ -> },
) : AnalyticsListener {
    private class Session(val trackId: String, val title: String?, val source: String, val askedAt: Long) {
        var started = false
        var playedMs = 0L
        var playingSince: Long? = null
        var seeks = 0
        var errors = 0

        // Where it was when it ended, and its length: kept as it plays, since by the time the
        // session ends the player is already on the next song.
        var positionMs = 0L
        var durationMs = 0L
        var format: String? = null

        // Stalls and underruns at the last health line, for the counts since then.
        var healthStalls = 0
        var healthUnderruns = 0
    }

    private var session: Session? = null

    private val log = PlaybackLog(
        player,
        bytesReceived,
        subjectKey = "track",
        healthFields = { listOf("source" to it.source) },
        healthFieldsAfter = { c ->
            val s = session
            s?.positionMs = player.currentPosition
            listOf(
                "buffered_ms" to player.totalBufferedDuration,
                "stalls" to c.stalls - (s?.healthStalls ?: 0),
                "audio_underruns" to c.audioUnderruns - (s?.healthUnderruns ?: 0),
                "position_s" to player.currentPosition / 1000,
            ).also {
                s?.healthStalls = c.stalls
                s?.healthUnderruns = c.audioUnderruns
            }
        },
    )

    init {
        player.addAnalyticsListener(this)
    }

    // --- songs starting and ending ---

    override fun onMediaItemTransition(eventTime: EventTime, mediaItem: MediaItem?, reason: Int) {
        endSession(
            when (reason) {
                Player.MEDIA_ITEM_TRANSITION_REASON_AUTO -> "finished"
                Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT -> "finished_repeat"
                Player.MEDIA_ITEM_TRANSITION_REASON_SEEK -> "skipped"
                else -> "replaced"
            },
        )
        mediaItem?.let(::startSession)
    }

    private fun startSession(item: MediaItem) {
        val uri = item.localConfiguration?.uri
        val source = when {
            uri == null -> "unknown"

            uri.scheme == "file" -> "phone"

            else -> (if (uri.host == remoteHost) "hub_away" else "hub_home") + if (uri.getQueryParameter(
                    "quality",
                ) == "mobile"
            ) {
                "_small"
            } else {
                ""
            }
        }
        session = Session(item.mediaId, item.mediaMetadata.title?.toString(), source, SystemClock.elapsedRealtime())
        log.begin(item.mediaId, source)
        log.holdHealth() // health lines only while it plays
    }

    /** Sums up the song that was on. */
    private fun endSession(how: String) {
        val s = session ?: return
        session = null
        val c = log.end() ?: return
        s.playingSince?.let { s.playedMs += SystemClock.elapsedRealtime() - it }
        onEnded(s.trackId, s.playedMs, s.durationMs, how)
        val seconds = (s.playedMs / 1000.0).coerceAtLeast(1.0)
        EventLog.event(
            "track_session",
            "track" to s.trackId,
            "title" to s.title,
            "source" to s.source,
            "ended" to how,
            "started" to s.started,
            "played_s" to s.playedMs / 1000,
            "position_s" to s.positionMs / 1000,
            "duration_s" to s.durationMs.takeIf { it > 0 }?.div(1000),
            "seeks" to s.seeks,
            "stalls" to c.stalls,
            "stall_ms" to c.stallMs,
            "audio_underruns" to c.audioUnderruns,
            "errors" to s.errors,
            // Over the time it played, and only once there's enough to measure: a song skipped at
            // once fetched its start in a burst.
            "kbps" to
                ((bytesReceived.get() - c.bytesAtStart) * 8 / 1000 / seconds).toInt().takeIf { s.playedMs >= 5_000 },
            "format" to s.format,
            "decoder" to (c.audioDecoder ?: "none"), // none: PCM straight from the file (WAV)
        )
    }

    /** The service is going: the song that was on ends here. */
    fun release() {
        endSession("stopped")
        log.release()
        player.removeAnalyticsListener(this)
    }

    // --- playing, stalling ---

    override fun onIsPlayingChanged(eventTime: EventTime, isPlaying: Boolean) {
        val s = session ?: return
        val now = SystemClock.elapsedRealtime()
        if (isPlaying) {
            s.playingSince = now
            if (!s.started) {
                s.started = true
                EventLog.event("track_playing", "track" to s.trackId, "source" to s.source, "ms" to now - s.askedAt)
            }
            log.resumeHealth()
        } else {
            s.playingSince?.let { s.playedMs += now - it }
            s.playingSince = null
            log.holdHealth()
        }
    }

    override fun onPlaybackStateChanged(eventTime: EventTime, state: Int) {
        val s = session ?: return
        when (state) {
            // Waiting for data in the middle of a song that was playing: a stall.
            Player.STATE_BUFFERING -> if (s.started && player.playWhenReady) log.stallStarted()

            Player.STATE_READY -> {
                player.duration.takeIf { it > 0 }?.let { s.durationMs = it }
                s.positionMs = player.currentPosition
                log.stallEnded()
            }

            Player.STATE_ENDED -> {
                s.positionMs = s.durationMs
                endSession("finished")
            }

            else -> {}
        }
    }

    override fun onPlayWhenReadyChanged(eventTime: EventTime, playWhenReady: Boolean, reason: Int) {
        val by = when (reason) {
            Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST -> "person"
            Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_FOCUS_LOSS -> "other_app_or_call"
            Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_BECOMING_NOISY -> "headphones_unplugged"
            Player.PLAY_WHEN_READY_CHANGE_REASON_REMOTE -> "remote"
            Player.PLAY_WHEN_READY_CHANGE_REASON_END_OF_MEDIA_ITEM -> "end_of_queue"
            Player.PLAY_WHEN_READY_CHANGE_REASON_SUPPRESSED_TOO_LONG -> "suppressed_too_long"
            else -> "reason_$reason"
        }
        EventLog.event(if (playWhenReady) "resumed" else "paused", "track" to session?.trackId, "by" to by)
    }

    /** Held back without pausing: a call, or (Wear) no headphones. */
    override fun onPlaybackSuppressionReasonChanged(eventTime: EventTime, playbackSuppressionReason: Int) {
        EventLog.event("suppressed", "track" to session?.trackId, "reason" to playbackSuppressionReason)
    }

    override fun onPositionDiscontinuity(
        eventTime: EventTime,
        oldPosition: Player.PositionInfo,
        newPosition: Player.PositionInfo,
        reason: Int,
    ) {
        // Comes just before a change of song: where the old one got to.
        session?.positionMs = oldPosition.positionMs
        if (reason != Player.DISCONTINUITY_REASON_SEEK ||
            oldPosition.mediaItemIndex != newPosition.mediaItemIndex
        ) {
            return
        }
        session?.let { it.seeks++ }
        EventLog.event(
            "seek",
            "track" to session?.trackId,
            "from_s" to oldPosition.positionMs / 1000,
            "to_s" to newPosition.positionMs / 1000,
        )
    }

    // --- what was fetched, and what went wrong ---

    override fun onLoadError(
        eventTime: EventTime,
        loadEventInfo: LoadEventInfo,
        mediaLoadData: MediaLoadData,
        error: IOException,
        wasCanceled: Boolean,
    ) {
        session?.let { it.errors++ }
        EventLog.event(
            "load_error",
            "track" to session?.trackId,
            "source" to session?.source,
            "http" to (error as? HttpDataSource.InvalidResponseCodeException)?.responseCode,
            "error" to "${error::class.simpleName}: ${error.message}",
            "cause" to error.cause?.let { "${it::class.simpleName}: ${it.message}" },
            "canceled" to wasCanceled,
            "bytes_so_far" to loadEventInfo.bytesLoaded,
        )
    }

    override fun onPlayerError(eventTime: EventTime, error: PlaybackException) {
        session?.let { it.errors++ }
        endSession("error")
    }

    override fun onAudioInputFormatChanged(
        eventTime: EventTime,
        format: Format,
        decoderReuseEvaluation: DecoderReuseEvaluation?,
    ) {
        session?.format = listOfNotNull(
            format.sampleMimeType?.substringAfter('/'),
            format.sampleRate.takeIf { it > 0 }?.let { "${it}Hz" },
            format.channelCount.takeIf { it > 0 }?.let { "${it}ch" },
            format.bitrate.takeIf { it > 0 }?.let { "${it / 1000}kbps" },
        ).joinToString("/")
    }
}
