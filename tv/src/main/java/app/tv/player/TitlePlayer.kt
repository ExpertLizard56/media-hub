package app.tv.player

import android.app.ActivityManager
import android.content.Context
import android.media.AudioFormat
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DecoderReuseEvaluation
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.SeekParameters
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.analytics.AnalyticsListener.EventTime
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import app.hub.diagnostics.EventLog
import app.hub.player.ByteCounter
import app.hub.player.PlaybackLog
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import okhttp3.OkHttpClient
import java.util.Locale
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

/**
 * Plays On Demand's movies and episodes: files with a length, that are resumed, skipped through and
 * have tracks to choose from, where [LivePlayer] plays channels. Made for the first play and
 * [release]d when On Demand's player closes, so the box's decoders are never held by both.
 * Main thread only.
 */
@OptIn(UnstableApi::class)
class TitlePlayer(
    private val context: Context,
    http: OkHttpClient,
    /** The first picture of what's at this address is on the screen. */
    private val onStarted: (url: String) -> Unit,
    private val onEnded: () -> Unit,
) {
    private val handler = Handler(Looper.getMainLooper())
    private val bytesReceived = AtomicLong()

    private val _status = MutableStateFlow<PlayerStatus>(PlayerStatus.Idle)
    val status: StateFlow<PlayerStatus> = _status.asStateFlow()

    private val _tracks = MutableStateFlow(TitleTracks())
    val tracks: StateFlow<TitleTracks> = _tracks.asStateFlow()

    private val _paused = MutableStateFlow(false)
    val paused: StateFlow<Boolean> = _paused.asStateFlow()

    /** Something to say about what's playing: a sound track that couldn't be used. */
    private val _note = MutableStateFlow<String?>(null)
    val note: StateFlow<String?> = _note.asStateFlow()

    /** How much later than the file says its subtitles are shown; negative is sooner. */
    private val _subtitlesLaterMs = MutableStateFlow(0L)
    val subtitlesLaterMs: StateFlow<Long> = _subtitlesLaterMs.asStateFlow()

    private val frameRate = FrameRateMatch(context, handler, onSettled = ::start)

    internal val exoPlayer: ExoPlayer = run {
        val dataSource = OkHttpDataSource.Factory(
            http.newBuilder()
                .connectTimeout(10, TimeUnit.SECONDS)
                // The hub's link can take a while to answer: it may be waiting for the file's address.
                .readTimeout(30, TimeUnit.SECONDS)
                .build(),
        ).setUserAgent("TV/0.1").setTransferListener(ByteCounter(bytesReceived))
        // Media3 would keep up to 140 MB of film ahead, more than this app may use on a small box.
        val memoryMb = context.getSystemService(ActivityManager::class.java).memoryClass
        val renderers = DecodedAudioRenderersFactory(
            context,
            ownSoundDecoders = true,
            passThrough = trueHdPassThrough(context),
            felVideo = Fel.available,
            subtitlesLaterUs = { _subtitlesLaterMs.value * 1_000 },
        ).setEnableDecoderFallback(true)
        val extractors = TitleExtractors(
            context,
            onStart = frameRate::reading,
            onRate = frameRate::known,
            onPictureTime = frameRate::pictureTime,
        )
        ExoPlayer.Builder(context, renderers)
            .setMediaSourceFactory(DefaultMediaSourceFactory(DefaultDataSource.Factory(context, dataSource), extractors))
            .setLoadControl(
                DefaultLoadControl.Builder()
                    .setTargetBufferBytes((memoryMb / 3).coerceIn(32, 128) * 1024 * 1024)
                    .build(),
            )
            .setAudioAttributes(
                AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(),
                /* handleAudioFocus = */ true,
            )
            .setHandleAudioBecomingNoisy(true)
            // Skips land on a whole picture near by if there is one: at once, rather than decoding up to it.
            .setSeekParameters(SeekParameters(SKIP_OFF_BY_US, SKIP_OFF_BY_US))
            // The screen's rate is asked for by FrameRateMatch.
            .setVideoChangeFrameRateStrategy(C.VIDEO_CHANGE_FRAME_RATE_STRATEGY_OFF)
            .build()
    }

    private val log = PlaybackLog(
        exoPlayer,
        bytesReceived,
        subjectKey = "title",
        healthFields = {
            listOf(
                "state" to stateName(exoPlayer.playbackState),
                "buffered_ms" to exoPlayer.totalBufferedDuration,
                "dropped" to it.droppedFrames,
            )
        },
    )

    private var subject = ""
    private var address = ""
    private var startedAt = 0L
    private var firstFrameSeen = false
    private var size: String? = null

    /** The picture's: sdr, hdr10, hlg, dolby_vision, or unknown when the file doesn't say. */
    private var range = "unknown"
    private var retries = 0
    private var lastErrorAt = 0L

    /** Loading, but not started yet: the screen may be about to change to the film's frame rate. */
    private var holding = false

    /** A skip is under way: its wait isn't the stream's fault. */
    private var skipping = false

    init {
        exoPlayer.addAnalyticsListener(Events())
        exoPlayer.trackSelectionParameters = exoPlayer.trackSelectionParameters.buildUpon()
            .setPreferredAudioLanguage(Locale.getDefault().language)
            // Subtitles are off unless turned on; only a film's forced ones (a line in another
            // language) come up by themselves.
            .setIgnoredTextSelectionFlags(C.SELECTION_FLAG_DEFAULT)
            .build()
    }

    /** [id]: for the log. Sound and subtitle languages chosen stay chosen for the next episode. */
    fun play(id: String, url: String, startMs: Long) {
        handler.removeCallbacksAndMessages(null)
        endSession("switched")
        subject = id
        address = url
        startedAt = SystemClock.elapsedRealtime()
        firstFrameSeen = false
        size = null
        range = "unknown"
        retries = 0
        _note.value = null
        _paused.value = false
        _subtitlesLaterMs.value = 0
        _tracks.value = TitleTracks()
        _status.value = PlayerStatus.Starting
        frameRate.reset()
        EventLog.event("on_demand_play", "title" to id, "from_s" to startMs / 1000)
        log.begin(id)
        exoPlayer.stop()
        exoPlayer.trackSelectionParameters = exoPlayer.trackSelectionParameters.buildUpon().clearOverrides().build()
        exoPlayer.setMediaItem(MediaItem.fromUri(url), startMs)
        holding = true
        exoPlayer.playWhenReady = false
        exoPlayer.prepare()
    }

    /** The screen is ready for the film, or it's waited long enough: it plays, unless paused meanwhile. */
    private fun start() {
        if (!holding) return
        holding = false
        handler.removeCallbacks(startAnyway)
        exoPlayer.playWhenReady = !_paused.value
        if (exoPlayer.playbackState == Player.STATE_READY) _status.value = PlayerStatus.Playing
    }

    /** The film is ready, and its frame rate still isn't known. */
    private val startAnyway = Runnable {
        if (!frameRate.waiting) start()
    }

    fun release() {
        handler.removeCallbacksAndMessages(null)
        val exit = if (firstFrameSeen) PictureExit(context, subject, frameRate.view) else null
        exit?.begin(range, ended = exoPlayer.playbackState == Player.STATE_ENDED)
        endSession("closed")
        holding = false
        frameRate.release()
        log.release()
        exoPlayer.release()
        exit?.step("player_released")
        _status.value = PlayerStatus.Idle
    }

    val positionMs: Long get() = exoPlayer.currentPosition.coerceAtLeast(0)

    /** 0 until it's known. */
    val durationMs: Long get() = exoPlayer.duration.takeIf { it != C.TIME_UNSET } ?: 0

    val bufferedMs: Long get() = exoPlayer.bufferedPosition

    fun togglePause() = setPaused(!_paused.value)

    fun setPaused(paused: Boolean) {
        if (_paused.value == paused) return
        _paused.value = paused
        if (!holding) exoPlayer.playWhenReady = !paused
        EventLog.event(if (paused) "on_demand_pause" else "on_demand_resume", "title" to subject, "at_s" to positionMs / 1000)
    }

    fun skip(byMs: Long) = seekTo(positionMs + byMs)

    fun seekTo(toMs: Long) {
        val duration = durationMs
        if (duration <= 0) return
        if (!exoPlayer.isCurrentMediaItemSeekable) {
            _note.value = "This version has no index, so it can't skip. Another version may."
            return
        }
        skipping = true
        exoPlayer.seekTo(toMs.coerceIn(0, (duration - END_MARGIN_MS).coerceAtLeast(0)))
    }

    /** Plays the sound track [id] (from [tracks]). */
    fun chooseAudio(id: String) = choose(C.TRACK_TYPE_AUDIO, id)

    /** Shows the subtitles [id] (from [tracks]), or none. */
    fun chooseSubtitles(id: String?) = choose(C.TRACK_TYPE_TEXT, id)

    /** Shows the subtitles [byMs] later than now, or sooner if negative; for this film only. */
    fun shiftSubtitles(byMs: Long) {
        _subtitlesLaterMs.value = (_subtitlesLaterMs.value + byMs).coerceIn(-MAX_SHIFT_MS, MAX_SHIFT_MS)
        EventLog.event("on_demand_subtitles_shifted", "title" to subject, "later_ms" to _subtitlesLaterMs.value)
    }

    private fun choose(type: Int, id: String?) {
        val parameters = exoPlayer.trackSelectionParameters.buildUpon()
            .setTrackTypeDisabled(type, id == null)
            .clearOverridesOfType(type)
        val chosen = id?.let(::track)
        if (chosen != null) {
            val (group, index) = chosen
            parameters.addOverride(TrackSelectionOverride(group.mediaTrackGroup, index))
            // The next episode has tracks of its own: it goes by the language.
            val language = group.getTrackFormat(index).language
            if (type == C.TRACK_TYPE_AUDIO) {
                parameters.setPreferredAudioLanguage(language)
            } else {
                parameters.setPreferredTextLanguage(language)
            }
        }
        exoPlayer.trackSelectionParameters = parameters.build()
        EventLog.event(
            "on_demand_track",
            "title" to subject,
            "type" to if (type == C.TRACK_TYPE_AUDIO) "audio" else "subtitles",
            "track" to (chosen?.let { (group, index) -> trackName(group.getTrackFormat(index), index + 1) } ?: "off"),
        )
    }

    private fun track(id: String): Pair<Tracks.Group, Int>? {
        val (group, index) = id.split(':').map { it.toInt() }
        return exoPlayer.currentTracks.groups.getOrNull(group)?.let { it to index }
    }

    internal fun attach(view: android.view.SurfaceView) = frameRate.attach(view)

    internal fun detach() = frameRate.detach()

    private fun list(tracks: Tracks, type: Int): List<TitleTrack> {
        var number = 0
        return tracks.groups.withIndex().filter { it.value.type == type }.flatMap { (at, group) ->
            (0 until group.length).map { i ->
                TitleTrack(
                    id = "$at:$i",
                    name = trackName(group.getTrackFormat(i), ++number),
                    selected = group.isTrackSelected(i),
                    playable = group.isTrackSupported(i, /* allowExceedsCapabilities = */ true),
                )
            }
        }
    }

    /**
     * A file whose sound or picture this device has no decoder for would otherwise play silent, or
     * black: it's stopped and said. If only its first sound track can't be used, another is on, and
     * that's said too.
     */
    private fun checkPlayable(tracks: Tracks) {
        val problem = listOf(C.TRACK_TYPE_VIDEO to "picture", C.TRACK_TYPE_AUDIO to "sound").firstNotNullOfOrNull { (type, name) ->
            val all = tracks.groups.filter { it.type == type }
            if (all.isEmpty() || all.any { it.isSupported(/* allowExceedsCapabilities = */ true) }) return@firstNotNullOfOrNull null
            name to (codecName(all.first().getTrackFormat(0)) ?: all.first().getTrackFormat(0).sampleMimeType)
        }
        if (problem != null) {
            val (part, codec) = problem
            EventLog.event("on_demand_cannot_decode", "title" to subject, "part" to part, "codec" to codec)
            exoPlayer.stop()
            _status.value = PlayerStatus.Failed("This version's $part is $codec, which this device can't play. Try another version.")
            return
        }
        val first = _tracks.value.audio.firstOrNull()
        val on = _tracks.value.audio.find { it.selected }
        _note.value = listOfNotNull(
            "This device can't show this version's Dolby Vision. Playing it in HDR10 instead."
                .takeIf { tracks.groups.any { it.isSelected && it.getTrackFormat(0).customData == DOLBY_VISION_AS_HDR10 } },
            if (first == null || on == null || first.playable) null else "This device can't play ${first.name}. Playing ${on.name} instead.",
        ).joinToString("\n").ifEmpty { null }
    }

    /**
     * Sound a decoder takes but can't make sense of (a damaged track) is no error to the player: it
     * waits for good without a word. With plenty of the file here and still nothing playing, it's
     * stopped and said.
     */
    private val giveUpIfStuck = object : Runnable {
        override fun run() {
            if (exoPlayer.playbackState != Player.STATE_BUFFERING) return
            val bufferedMs = exoPlayer.totalBufferedDuration
            if (bufferedMs < STUCK_WITH_MS) {
                handler.postDelayed(this, STUCK_AFTER_MS)
                return
            }
            EventLog.event("on_demand_stuck", "title" to subject, "at_s" to positionMs / 1000, "buffered_ms" to bufferedMs)
            exoPlayer.stop()
            _status.value = PlayerStatus.Failed("This version's sound or picture can't be played: it may be damaged. Try another version.")
        }
    }

    private fun onError(error: PlaybackException) {
        val now = SystemClock.elapsedRealtime()
        if (now - lastErrorAt > STEADY_AFTER_MS) retries = 0
        lastErrorAt = now
        // Only what trying again can mend: a file that can't be read or decoded never will be.
        val again = error.errorCode in PlaybackException.ERROR_CODE_IO_UNSPECIFIED..PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT &&
            retries < MAX_RETRIES
        EventLog.error("on_demand_error", error, "title" to subject, "code" to error.errorCodeName, "will_retry" to again)
        if (again) {
            retries++
            _status.value = if (firstFrameSeen) PlayerStatus.Buffering else PlayerStatus.Starting
            handler.postDelayed({ exoPlayer.prepare() }, RETRY_DELAY_MS * retries)
        } else {
            _status.value = PlayerStatus.Failed(describeTitle(error))
        }
    }

    private fun endSession(reason: String) {
        val c = log.end() ?: return
        EventLog.event(
            "on_demand_session",
            "title" to c.subject,
            "ended" to reason,
            "on_s" to (SystemClock.elapsedRealtime() - c.startedAt) / 1000,
            "at_s" to positionMs / 1000,
            "started" to firstFrameSeen,
            "kbps" to c.kbps(bytesReceived.get()),
            "rebuffers" to c.stalls,
            "rebuffer_ms" to c.stallMs,
            "dropped_frames" to c.droppedFrames,
            "size" to size,
            "video_decoder" to c.videoDecoder,
            "audio_decoder" to c.audioDecoder,
        )
    }

    private inner class Events : AnalyticsListener {
        override fun onRenderedFirstFrame(eventTime: EventTime, output: Any, renderTimeMs: Long) {
            if (firstFrameSeen) return
            firstFrameSeen = true
            EventLog.event("on_demand_first_frame", "title" to subject, "ms" to SystemClock.elapsedRealtime() - startedAt)
            onStarted(address)
        }

        override fun onPlayWhenReadyChanged(eventTime: EventTime, playWhenReady: Boolean, reason: Int) {
            if (!holding) _paused.value = !playWhenReady
        }

        override fun onPlaybackStateChanged(eventTime: EventTime, state: Int) {
            handler.removeCallbacks(giveUpIfStuck)
            if (state == Player.STATE_BUFFERING) handler.postDelayed(giveUpIfStuck, STUCK_AFTER_MS)
            when (state) {
                Player.STATE_BUFFERING -> if (firstFrameSeen) {
                    log.stallStarted()
                    _status.value = PlayerStatus.Buffering
                }

                Player.STATE_READY -> {
                    if (skipping) log.stallCancelled() else log.stallEnded()
                    skipping = false
                    if (holding) {
                        handler.postDelayed(startAnyway, RATE_LIMIT_MS)
                    } else {
                        _status.value = PlayerStatus.Playing
                    }
                }

                Player.STATE_ENDED -> {
                    log.stallCancelled()
                    onEnded()
                }

                else -> Unit
            }
        }

        override fun onPlayerError(eventTime: EventTime, error: PlaybackException) = onError(error)

        override fun onTracksChanged(eventTime: EventTime, tracks: Tracks) {
            if (tracks.isEmpty) return
            _tracks.value = TitleTracks(list(tracks, C.TRACK_TYPE_AUDIO), list(tracks, C.TRACK_TYPE_TEXT))
            checkPlayable(tracks)
        }

        override fun onVideoInputFormatChanged(
            eventTime: EventTime,
            format: Format,
            decoderReuseEvaluation: DecoderReuseEvaluation?,
        ) {
            size = "${format.width}x${format.height}"
            range = rangeOf(format)
            EventLog.event(
                "video_format",
                "title" to subject,
                "mime" to format.sampleMimeType,
                "codecs" to format.codecs,
                "size" to size,
                "fps" to format.frameRate,
                "range" to range,
                "instead_of" to format.customData,
            )
        }

        override fun onAudioInputFormatChanged(
            eventTime: EventTime,
            format: Format,
            decoderReuseEvaluation: DecoderReuseEvaluation?,
        ) {
            EventLog.event(
                "audio_format",
                "title" to subject,
                "mime" to format.sampleMimeType,
                "channels" to format.channelCount,
                "sample_rate" to format.sampleRate,
            )
        }

        /** Whether the sound goes out still encoded (TrueHD to the receiver) or as plain channels. */
        override fun onAudioTrackInitialized(eventTime: EventTime, audioTrackConfig: AudioSink.AudioTrackConfig) {
            EventLog.event(
                "audio_output",
                "title" to subject,
                "encoding" to encodingName(audioTrackConfig.encoding),
                "passthrough" to (audioTrackConfig.encoding == C.ENCODING_DOLBY_TRUEHD),
                "sample_rate" to audioTrackConfig.sampleRate,
            )
        }
    }

    /**
     * TrueHD goes out still encoded only on the 2026 box, and only where its owner chose it in the box's own
     * Surround sound setting: Manual with Dolby TrueHD ticked, or Always. The stock firmware lists TrueHD for
     * HDMI even where nothing after the box can take it (Dec 29), so Media3 alone can't be left to choose.
     * Anywhere else it's decoded in the app, as before.
     */
    private fun trueHdPassThrough(context: Context): Set<String> {
        if (Build.DEVICE != LOSSLESS_HDMI_DEVICE || Build.VERSION.SDK_INT < 31) return emptySet()
        val audio = context.getSystemService(AudioManager::class.java)
        val mode = audio.encodedSurroundMode
        val chosen = mode == AudioManager.ENCODED_SURROUND_OUTPUT_ALWAYS ||
            (mode == AudioManager.ENCODED_SURROUND_OUTPUT_MANUAL && audio.isSurroundFormatEnabled(AudioFormat.ENCODING_DOLBY_TRUEHD))
        EventLog.event("truehd_passthrough", "chosen" to chosen, "surround_mode" to mode)
        return if (chosen) setOf(MimeTypes.AUDIO_TRUEHD) else emptySet()
    }

    /** Only what the file says, which some HDR files don't. */
    private fun rangeOf(format: Format) = when {
        format.sampleMimeType == MimeTypes.VIDEO_DOLBY_VISION -> "dolby_vision"
        format.colorInfo?.colorTransfer == C.COLOR_TRANSFER_ST2084 -> "hdr10"
        format.colorInfo?.colorTransfer == C.COLOR_TRANSFER_HLG -> "hlg"
        format.colorInfo?.colorTransfer == C.COLOR_TRANSFER_SDR -> "sdr"
        else -> "unknown"
    }

    private fun encodingName(encoding: Int) = when (encoding) {
        C.ENCODING_DOLBY_TRUEHD -> "truehd"
        C.ENCODING_PCM_16BIT -> "pcm_16"
        C.ENCODING_PCM_24BIT -> "pcm_24"
        C.ENCODING_PCM_32BIT -> "pcm_32"
        C.ENCODING_PCM_FLOAT -> "pcm_float"
        C.ENCODING_AC3 -> "ac3"
        C.ENCODING_E_AC3, C.ENCODING_E_AC3_JOC -> "eac3"
        else -> "encoding_$encoding"
    }

    private companion object {
        const val MAX_RETRIES = 4
        const val RETRY_DELAY_MS = 1_500L
        /** How long a film that could play waits for its frame rate to be told from what's read. */
        const val RATE_LIMIT_MS = 1_500L

        const val MAX_SHIFT_MS = 30_000L
        const val STEADY_AFTER_MS = 60_000L

        /** Waiting this long with this much of the file already here isn't the connection. */
        const val STUCK_AFTER_MS = 15_000L
        const val STUCK_WITH_MS = 10_000L

        /** How far from where it was sent a skip may land, either way. */
        const val SKIP_OFF_BY_US = 4_000_000L

        /** A skip forward stops this far before the end, so it doesn't end the film by itself. */
        const val END_MARGIN_MS = 5_000L

        /** The 2026 Onn 4K Pro, whose HDMI output can carry TrueHD with kushmint's lossless sound module on it. */
        const val LOSSLESS_HDMI_DEVICE = "jarvis2"
    }
}
