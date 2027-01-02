package app.tv.player

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Tracks
import androidx.media3.common.util.TimestampAdjuster
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DecoderReuseEvaluation
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.analytics.AnalyticsListener.EventTime
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.extractor.ExtractorsFactory
import androidx.media3.extractor.text.SubtitleParser
import androidx.media3.extractor.ts.DefaultTsPayloadReaderFactory
import androidx.media3.extractor.ts.TsExtractor
import app.hub.diagnostics.EventLog
import app.hub.player.ByteCounter
import app.hub.player.PlaybackLog
import app.tv.model.Channel
import app.tv.player.mpeg2.Mpeg2Decoder
import app.tv.player.timeshift.TimeshiftDataSource
import app.tv.player.timeshift.TimeshiftExtractor
import app.tv.player.timeshift.TimeshiftRecording
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import okhttp3.OkHttpClient
import java.io.File
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

/**
 * Plays channels. Owns one ExoPlayer for the app's lifetime and
 * logs every switch, first frame, decoder choice, underrun and error.
 */
@OptIn(UnstableApi::class)
class LivePlayer(context: Context, http: OkHttpClient) {

    private val handler = Handler(Looper.getMainLooper())
    private val _status = MutableStateFlow<PlayerStatus>(PlayerStatus.Idle)
    val status: StateFlow<PlayerStatus> = _status.asStateFlow()

    /**
     * Bytes of stream received since the app started, only ever growing: each measurement (the
     * bitrate check, the health line, the session) takes the difference. Before [exoPlayer], which counts into it.
     */
    private val bytesReceived = AtomicLong()

    // Streams go over the app's OkHttp client (sharing its connection pool with the provider API),
    // so a channel change can reuse an open connection to the provider instead of opening one.
    private val streamHttp = http.newBuilder()
        .connectTimeout(8, TimeUnit.SECONDS)
        // A stream that stops sending counts as failed after this, and reconnects (was 15 s).
        .readTimeout(8, TimeUnit.SECONDS)
        .followSslRedirects(true)
        .build()

    /** Where channels are recorded while they're watched; anything left from last time is cleared. */
    private val recordings = File(context.filesDir, "timeshift").apply { deleteRecursively() }
    private var recordingNumber = 0

    /** The channel on now, being recorded so it can be paused and skipped through; null for a stream that can't be. */
    private var recording: TimeshiftRecording? = null

    internal val exoPlayer: ExoPlayer = run {
        val dataSource = OkHttpDataSource.Factory(
            streamHttp,
        ).setUserAgent(USER_AGENT).setTransferListener(ByteCounter(bytesReceived))
        // IPTV TS streams often start mid-GOP; allowing non-IDR keyframes starts video sooner.
        val extractors = DefaultExtractorsFactory()
            .setTsExtractorFlags(DefaultTsPayloadReaderFactory.FLAG_ALLOW_NON_IDR_KEYFRAMES)
        val renderers = DecodedAudioRenderersFactory(context).setEnableDecoderFallback(true)
        // Buffering stays at Media3's defaults: starting at 1 s in hand instead of 2.5 s made no
        // difference to channel changes on the Onn box (Sep 28: playing after ~0.8 s either way,
        // 9 channels x 3 runs each) — a live stream's first burst covers 2.5 s at once.
        ExoPlayer.Builder(context, renderers)
            .setMediaSourceFactory(
                DefaultMediaSourceFactory(DefaultDataSource.Factory(context, dataSource), extractors),
            )
            .setAudioAttributes(
                AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(),
                /* handleAudioFocus = */ true,
            )
            .build()
            .also { it.addAnalyticsListener(Analytics()) }
    }

    /**
     * The shared part of the playback log (app.hub.player): stalls, the sound running dry, dropped
     * frames, decoders and the health line, under "channel", as this log always had them.
     */
    private val log = PlaybackLog(
        exoPlayer,
        bytesReceived,
        subjectKey = "channel",
        healthEveryMs = HEALTH_EVERY_MS,
        healthFields = { listOf("state" to stateName(exoPlayer.playbackState)) },
        healthFieldsAfter = ::healthFields,
    )

    private val _playing = MutableStateFlow<Channel?>(null)

    /** The channel on now, full screen or in the small picture; null when nothing is. */
    val playing: StateFlow<Channel?> = _playing.asStateFlow()

    /**
     * Goes up when the video needs a new surface (PlayerSurface makes one). The app's own MPEG-2
     * decoder draws with the CPU, which claims the surface for good: the next channel's hardware
     * decoder then couldn't use it ("already connected") and every channel after an antenna one
     * failed to start, on the phone and tablet (Oct 4).
     */
    private val _surfaceGeneration = MutableStateFlow(0)
    val surfaceGeneration: StateFlow<Int> = _surfaceGeneration.asStateFlow()

    /** The app's MPEG-2 decoder has drawn on the current surface. */
    private var surfaceDrawnByCpu = false

    private var channel: Channel? = null
    private var videoSize: String? = null
    private var switchStartedAt = 0L
    private var firstFrameSeen = false
    private var playingSeen = false
    private var videoDecoder: String? = null
    private var audioDecoder: String? = null
    private var retries = 0
    private var lastErrorAt = 0L
    private var recovering = false

    /** The channel being watched, for its summary when it ends ([endSession]); null between channels. */
    private var session: Session? = null

    /** What happened while one channel was on beyond the shared log's counts, summed up as channel_session when it ends. */
    private class Session(val channel: Channel, startedAt: Long) {
        var errors = 0

        // Where the last health line left off.
        var healthAt = startedAt
        var healthRendered = 0
        var healthDropped = 0
        var healthUnderruns = 0
    }

    fun play(target: Channel) {
        handler.removeCallbacksAndMessages(null)
        endSession("switched")
        channel = target
        _playing.value = target
        switchStartedAt = SystemClock.elapsedRealtime()
        firstFrameSeen = false
        playingSeen = false
        retries = 0
        lastErrorAt = 0L
        recovering = false
        videoSize = null
        videoDecoder = null
        audioDecoder = null
        _status.value = PlayerStatus.Starting
        EventLog.event("channel_switch", "channel" to target.id, "name" to target.name, "source" to target.sourceId)
        session = Session(target, switchStartedAt)
        log.begin(target.id, target.sourceId)
        handler.postDelayed(noPictureCheck, NO_PICTURE_AFTER_MS)
        // Each channel gets fresh decoders. Kept from the channel before, this box's MPEG-2 decoder
        // never showed a picture after going from an HD antenna channel to an SD one (3.1 to
        // Bounce 3.2, Sep 29): it decoded nothing until the stream was stopped.
        exoPlayer.stop()
        if (surfaceDrawnByCpu) {
            surfaceDrawnByCpu = false
            // Off the old surface now, so no decoder starts on it before the new one is up.
            exoPlayer.clearVideoSurface()
            _surfaceGeneration.value++
        }
        recording?.stop()
        recording = null
        atLive = true
        if (canRecord(target.streamUrl)) {
            val rec = TimeshiftRecording(
                File(recordings, "${++recordingNumber}"),
                target.streamUrl,
                streamHttp,
                USER_AGENT,
                bytesReceived,
            )
            recording = rec
            exoPlayer.setMediaSource(
                ProgressiveMediaSource.Factory(
                    DataSource.Factory { TimeshiftDataSource(rec) },
                    ExtractorsFactory { arrayOf(TimeshiftExtractor(tsExtractor(), rec)) },
                )
                    .createMediaSource(MediaItem.fromUri(target.streamUrl)),
            )
        } else {
            exoPlayer.setMediaItem(MediaItem.fromUri(target.streamUrl))
        }
        exoPlayer.prepare()
        exoPlayer.playWhenReady = true
    }

    fun stop() {
        handler.removeCallbacksAndMessages(null)
        if (_status.value == PlayerStatus.Idle) return
        channel?.let { EventLog.event("playback_stop", "channel" to it.id) }
        endSession("stopped")
        exoPlayer.stop()
        recording?.stop()
        recording = null
        _playing.value = null
        _status.value = PlayerStatus.Idle
    }

    fun release() {
        handler.removeCallbacksAndMessages(null)
        log.release()
        exoPlayer.release()
        recording?.stop()
        recording = null
    }

    // --- Pause, skip, live (the channel's recording, see TimeshiftRecording) ---

    /** Whether this channel is being recorded, and so can be paused and skipped through. */
    val canPause: Boolean get() = recording != null

    /** At the live edge (so "behind live" is 0), rather than paused or skipped back. */
    private var atLive = true

    /**
     * How far behind the newest recorded moment live playback runs (the player's own buffer):
     * measured the moment playback leaves live, when it's by definition 0 behind.
     */
    private var liveLagUs = -1L

    /** A skip is under way: its buffering isn't the stream's fault, so it isn't logged as an underrun. */
    private var skipping = false

    /** Where playback is in the recording; null if this channel can't be paused (or hasn't started). */
    fun timeshift(): TimeshiftStatus? {
        val rec = recording ?: return null
        if (!playingSeen) return null
        val live = rec.liveUs
        val position = exoPlayer.currentPosition * 1000
        val behind = if (atLive) 0 else (live - position - liveLagUs.coerceAtLeast(0)).coerceAtLeast(0)
        return TimeshiftStatus(
            paused = !exoPlayer.playWhenReady,
            behindMs = behind / 1000,
            recordedMs = (live - rec.earliestUs) / 1000,
        )
    }

    fun togglePause() {
        val rec = recording ?: return
        if (exoPlayer.playWhenReady) {
            leaveLive(rec)
            exoPlayer.playWhenReady = false
            EventLog.event("timeshift_pause", "channel" to channel?.id)
        } else {
            // Paused past the hour: what was paused on is gone, so carry on from the oldest still kept.
            if (exoPlayer.currentPosition * 1000 < rec.earliestUs) seekTo(rec.earliestUs / 1000)
            exoPlayer.playWhenReady = true
            EventLog.event("timeshift_resume", "channel" to channel?.id, "behind_s" to timeshift()?.behindMs?.div(1000))
        }
    }

    /** Back (negative) or forward through the recording; forward as far as live and no further. */
    fun skip(deltaMs: Long) {
        val rec = recording ?: return
        if (!playingSeen) return
        val target = exoPlayer.currentPosition + deltaMs
        val liveTarget = (rec.liveUs - liveLagUs.coerceAtLeast(MIN_LIVE_LAG_US)) / 1000
        if (deltaMs > 0 && target >= liveTarget - AT_LIVE_MARGIN_MS) return jumpToLive()
        leaveLive(rec)
        seekTo(target.coerceAtLeast(rec.earliestUs / 1000))
        EventLog.event("timeshift_skip", "channel" to channel?.id, "by_s" to deltaMs / 1000)
    }

    fun jumpToLive() {
        val rec = recording ?: return
        if (!playingSeen) return
        if (!atLive) seekTo((rec.liveUs - liveLagUs.coerceAtLeast(MIN_LIVE_LAG_US)) / 1000)
        atLive = true
        exoPlayer.playWhenReady = true
        EventLog.event("timeshift_live", "channel" to channel?.id)
    }

    private fun leaveLive(rec: TimeshiftRecording) {
        if (!atLive) return
        atLive = false
        liveLagUs = (rec.liveUs - exoPlayer.currentPosition * 1000).coerceAtLeast(0)
    }

    private fun seekTo(positionMs: Long) {
        skipping = true
        exoPlayer.seekTo(positionMs.coerceAtLeast(0))
    }

    private fun canRecord(url: String) = !url.contains(".m3u8", ignoreCase = true)

    /** Media3's TS reader, as the rest of the app's streams get it. */
    private fun tsExtractor() = TsExtractor(
        TsExtractor.MODE_SINGLE_PMT,
        /* extractorFlags = */ 0,
        SubtitleParser.Factory.UNSUPPORTED,
        TimestampAdjuster(0),
        DefaultTsPayloadReaderFactory(DefaultTsPayloadReaderFactory.FLAG_ALLOW_NON_IDR_KEYFRAMES),
        TsExtractor.DEFAULT_TIMESTAMP_SEARCH_BYTES,
    )

    private fun sinceSwitch() = SystemClock.elapsedRealtime() - switchStartedAt

    private var bitrateFrom = 0L
    private var bitrateBytesFrom = 0L

    /** Starts measuring once the first burst (the buffer filling faster than real time) is over. */
    private val bitrateStart = Runnable {
        bitrateBytesFrom = bytesReceived.get()
        bitrateFrom = SystemClock.elapsedRealtime()
        handler.postDelayed(bitrateCheck, BITRATE_WINDOW_MS)
    }

    /**
     * What the channel actually carries, measured over [BITRATE_WINDOW_MS] once it's settled: live
     * streams then arrive at the rate they play, so bytes over time is the stream's bitrate. Picture quality is the provider's
     * (resolution and bitrate); this says which channels are sent thin.
     */
    private val bitrateCheck = Runnable {
        val current = channel ?: return@Runnable
        val seconds = (SystemClock.elapsedRealtime() - bitrateFrom) / 1000.0
        EventLog.event(
            "stream_bitrate",
            "channel" to current.id,
            "name" to current.name,
            "size" to videoSize,
            "kbps" to ((bytesReceived.get() - bitrateBytesFrom) * 8 / 1000 / seconds).toInt(),
        )
    }

    /**
     * The health line's fields after the data rate (every [HEALTH_EVERY_MS] while a channel is on,
     * logged by [log]): how much is buffered ahead, frames shown and dropped, and sound running dry,
     * so a complaint about a channel ("choppy", "stutters") can be matched to what the box saw.
     */
    private fun healthFields(c: PlaybackLog.Counts): List<Pair<String, Any?>> {
        val s = session ?: return emptyList()
        val now = SystemClock.elapsedRealtime()
        val seconds = ((now - s.healthAt) / 1000.0).coerceAtLeast(1.0)
        val video = exoPlayer.videoDecoderCounters?.also { it.ensureUpdated() }
        val rendered = video?.renderedOutputBufferCount ?: 0
        val fields = listOf(
            "buffered_ms" to exoPlayer.totalBufferedDuration,
            "fps" to "%.1f".format((rendered - s.healthRendered) / seconds),
            "dropped" to c.droppedFrames - s.healthDropped,
            "audio_underruns" to c.audioUnderruns - s.healthUnderruns,
            "size" to videoSize,
        )
        s.healthAt = now
        s.healthRendered = rendered
        s.healthDropped = c.droppedFrames
        s.healthUnderruns = c.audioUnderruns
        return fields
    }

    /** Sums up the channel that was on: how long, how smoothly, how much it sent. */
    private fun endSession(reason: String) {
        val s = session ?: return
        session = null
        val c = log.end() ?: return
        val seconds = ((SystemClock.elapsedRealtime() - c.startedAt) / 1000.0).coerceAtLeast(1.0)
        EventLog.event(
            "channel_session",
            "channel" to s.channel.id,
            "name" to s.channel.name,
            "source" to s.channel.sourceId,
            "watched_s" to seconds.toInt(),
            "ended" to reason,
            "started" to firstFrameSeen,
            "kbps" to c.kbps(bytesReceived.get()),
            "rebuffers" to c.stalls,
            "rebuffer_ms" to c.stallMs,
            "errors" to s.errors,
            "dropped_frames" to c.droppedFrames,
            "audio_underruns" to c.audioUnderruns,
            "size" to videoSize,
            "video_decoder" to videoDecoder,
            "audio_decoder" to audioDecoder,
        )
    }

    /**
     * Some streams connect and then send nothing (NBA League Pass between games): no error ever
     * comes, so without this the screen would say "Tuning…" forever. Audio-only streams reach
     * READY without a video frame and are left alone.
     */
    private val noPictureCheck = Runnable {
        val current = channel ?: return@Runnable
        if (firstFrameSeen || exoPlayer.playbackState == Player.STATE_READY) return@Runnable
        EventLog.event(
            "stream_no_picture",
            "channel" to current.id,
            "source" to current.sourceId,
            "waited_ms" to sinceSwitch(),
        )
        exoPlayer.stop()
        _status.value = PlayerStatus.Failed("No picture from this channel — it may be off air right now.")
    }

    private fun onError(error: PlaybackException) {
        val current = channel ?: return
        // A new run of trouble after a good stretch starts counting afresh. Before, the count lasted
        // as long as the channel was on, so an evening's third blip ended it with "Playback failed".
        val now = SystemClock.elapsedRealtime()
        if (now - lastErrorAt > STEADY_AFTER_MS) retries = 0
        lastErrorAt = now
        session?.let { it.errors++ }
        val willRetry = retries < MAX_RETRIES
        EventLog.error(
            "stream_error",
            error,
            "channel" to current.id,
            "source" to current.sourceId,
            "code" to error.errorCodeName,
            "attempt" to retries + 1,
            "will_retry" to willRetry,
        )
        if (!willRetry) {
            recovering = false
            EventLog.event("stream_recovery_failed", "channel" to current.id, "source" to current.sourceId)
            _status.value = PlayerStatus.Failed(describe(error))
            return
        }
        retries++
        recovering = true
        _status.value = PlayerStatus.Buffering
        handler.postDelayed({
            if (error.errorCode == PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW) exoPlayer.seekToDefaultPosition()
            exoPlayer.prepare()
        }, (RETRY_DELAY_MS * retries).coerceAtMost(MAX_RETRY_DELAY_MS))
    }

    private inner class Analytics : AnalyticsListener {
        override fun onRenderedFirstFrame(eventTime: EventTime, output: Any, renderTimeMs: Long) {
            val current = channel ?: return
            if (!firstFrameSeen) {
                firstFrameSeen = true
                EventLog.event(
                    "channel_first_frame",
                    "channel" to current.id,
                    "source" to current.sourceId,
                    "ttff_ms" to sinceSwitch(),
                    "video_decoder" to videoDecoder,
                    "audio_decoder" to audioDecoder,
                )
            }
        }

        override fun onPlaybackStateChanged(eventTime: EventTime, state: Int) {
            val current = channel ?: return
            when (state) {
                Player.STATE_BUFFERING -> if (firstFrameSeen && !log.stalling) {
                    log.stallStarted()
                    _status.value = PlayerStatus.Buffering
                }

                Player.STATE_READY -> {
                    // When picture and sound actually start moving: what a channel change feels like.
                    if (!playingSeen) {
                        playingSeen = true
                        EventLog.event(
                            "channel_playing",
                            "channel" to current.id,
                            "source" to current.sourceId,
                            "ms" to sinceSwitch(),
                        )
                        handler.postDelayed(bitrateStart, BITRATE_SETTLE_MS)
                    }
                    if (skipping) {
                        skipping = false
                        log.stallCancelled()
                    }
                    log.stallEnded()
                    if (recovering) {
                        recovering = false
                        EventLog.event(
                            "stream_recovered",
                            "channel" to current.id,
                            "source" to current.sourceId,
                            "attempts" to retries,
                        )
                    }
                    _status.value = PlayerStatus.Playing
                }
            }
        }

        override fun onPlayerError(eventTime: EventTime, error: PlaybackException) = onError(error)

        override fun onVideoDecoderInitialized(
            eventTime: EventTime,
            decoderName: String,
            initializedTimestampMs: Long,
            initializationDurationMs: Long,
        ) {
            videoDecoder = decoderName
            if (decoderName == Mpeg2Decoder.NAME) surfaceDrawnByCpu = true
        }

        override fun onAudioDecoderInitialized(
            eventTime: EventTime,
            decoderName: String,
            initializedTimestampMs: Long,
            initializationDurationMs: Long,
        ) {
            audioDecoder = decoderName
        }

        override fun onVideoInputFormatChanged(
            eventTime: EventTime,
            format: Format,
            decoderReuseEvaluation: DecoderReuseEvaluation?,
        ) {
            videoSize = "${format.width}x${format.height}"
            EventLog.event(
                "video_format",
                "channel" to channel?.id,
                "mime" to format.sampleMimeType,
                "codecs" to format.codecs,
                "size" to "${format.width}x${format.height}",
                "fps" to format.frameRate,
            )
        }

        override fun onAudioInputFormatChanged(
            eventTime: EventTime,
            format: Format,
            decoderReuseEvaluation: DecoderReuseEvaluation?,
        ) {
            EventLog.event(
                "audio_format",
                "channel" to channel?.id,
                "mime" to format.sampleMimeType,
                "channels" to format.channelCount,
                "sample_rate" to format.sampleRate,
            )
        }

        override fun onTracksChanged(eventTime: EventTime, tracks: Tracks) {
            for (group in tracks.groups) {
                for (i in 0 until group.length) {
                    val format = group.getTrackFormat(i)
                    // An unsupported track here is how a missing MPEG-2 or AC-3 decoder shows up.
                    EventLog.event(
                        "track",
                        "channel" to channel?.id,
                        "mime" to format.sampleMimeType,
                        "size" to if (format.width > 0) "${format.width}x${format.height}" else null,
                        "kbps" to if (format.bitrate > 0) format.bitrate / 1000 else null,
                        "supported" to group.isTrackSupported(i),
                        "selected" to group.isTrackSelected(i),
                    )
                }
            }
        }
    }

    private companion object {
        const val USER_AGENT = "TV/0.1"

        /** Reconnects in one run of trouble before giving up (waits grow: 1.5, 3, 4.5, 6, 6 s). */
        const val MAX_RETRIES = 5
        const val RETRY_DELAY_MS = 1_500L
        const val MAX_RETRY_DELAY_MS = 6_000L

        /** Playing this long without an error ends a run of trouble. */
        const val STEADY_AFTER_MS = 60_000L
        const val NO_PICTURE_AFTER_MS = 15_000L

        /** A channel's bitrate is measured from this long after it starts playing... */
        const val BITRATE_SETTLE_MS = 10_000L

        /** ...for this long. */
        const val BITRATE_WINDOW_MS = 20_000L

        /** Going back to live lands at least this far behind the newest recorded moment, so it starts at once. */
        const val MIN_LIVE_LAG_US = 3_000_000L

        /** A skip forward that would land this close to live goes to live. */
        const val AT_LIVE_MARGIN_MS = 2_000L

        /** How often a health line is logged while watching. */
        const val HEALTH_EVERY_MS = 60_000L
    }
}
