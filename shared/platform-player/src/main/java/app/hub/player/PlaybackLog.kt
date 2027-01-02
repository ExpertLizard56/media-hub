package app.hub.player

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.analytics.AnalyticsListener.EventTime
import app.hub.diagnostics.EventLog
import java.util.concurrent.atomic.AtomicLong

/**
 * The part of the playback log every app shares, for whatever is playing now (a channel, a song):
 * the app [begin]s it and [end]s it, and in between this counts and logs, the same way in every app:
 *
 * - buffer_underrun: a stall, from [stallStarted] to [stallEnded] (the app decides what's a stall)
 * - audio_underrun, audio_sink_error: the sound ran dry, or failed
 * - dropped_frames: pictures the device couldn't show in time
 * - the decoders in use ([Counts.videoDecoder], [Counts.audioDecoder])
 * - playback_health every [healthEveryMs] while it's on: the data rate measured here, then the app's
 *   own fields ([healthFields]); an app that logs it only while playing holds it with [holdHealth]
 *
 * Every event carries the item under [subjectKey] ("channel", "track"), so each app's log reads as
 * it did. The app sums up with [Counts] when it ends. Main thread only.
 */
@OptIn(UnstableApi::class)
class PlaybackLog(
    private val player: ExoPlayer,
    /** Every byte the player fetches (a [ByteCounter]'s total). */
    private val bytes: AtomicLong,
    private val subjectKey: String,
    private val healthEveryMs: Long = 60_000L,
    /** The health line's fields after the item and before the data rate's: the app's own (state, buffered, fps…). */
    private val healthFields: (Counts) -> List<Pair<String, Any?>> = { emptyList() },
    /** After the data rate. */
    private val healthFieldsAfter: (Counts) -> List<Pair<String, Any?>> = { emptyList() },
) : AnalyticsListener {
    /** What happened while one item was on. */
    class Counts(val subject: String, val source: String?, val startedAt: Long, val bytesAtStart: Long) {
        var stalls = 0
        var stallMs = 0L
        var audioUnderruns = 0
        var droppedFrames = 0
        var videoDecoder: String? = null
        var audioDecoder: String? = null

        /** Bytes per second as kilobits since it began, over at least a second. */
        fun kbps(bytesNow: Long, now: Long = SystemClock.elapsedRealtime()): Int =
            ((bytesNow - bytesAtStart) * 8 / 1000 / ((now - startedAt) / 1000.0).coerceAtLeast(1.0)).toInt()
    }

    private val handler = Handler(Looper.getMainLooper())
    var counts: Counts? = null
        private set
    private var stallSince: Long? = null
    private var healthAt = 0L
    private var healthBytes = 0L

    init {
        player.addAnalyticsListener(this)
    }

    /** [subject] starts ([source]: where from, if the app says). */
    fun begin(subject: String, source: String? = null) {
        end()
        val now = SystemClock.elapsedRealtime()
        counts = Counts(subject, source, now, bytes.get())
        healthAt = now
        healthBytes = bytes.get()
        handler.postDelayed(health, healthEveryMs)
    }

    /** It's over: its counts, for the app's summary; null if nothing was on. */
    fun end(): Counts? {
        handler.removeCallbacks(health)
        stallSince = null
        return counts.also { counts = null }
    }

    /**
     * No health lines until [resumeHealth] (the Music app logs them only while a song is playing; the
     * TV app never holds them).
     */
    fun holdHealth() {
        handler.removeCallbacks(health)
    }

    /** Health lines again, the next one [healthEveryMs] from now. */
    fun resumeHealth() {
        if (counts == null) return
        handler.removeCallbacks(health)
        handler.postDelayed(health, healthEveryMs)
    }

    /** Waiting for data in the middle of playing. */
    fun stallStarted() {
        if (counts != null && stallSince == null) stallSince = SystemClock.elapsedRealtime()
    }

    val stalling: Boolean get() = stallSince != null

    /** Playing again: the stall is counted and logged (buffer_underrun); returns how long it was, or null if there wasn't one. */
    fun stallEnded(): Long? {
        val since = stallSince ?: return null
        stallSince = null
        val c = counts ?: return null
        val ms = SystemClock.elapsedRealtime() - since
        c.stalls++
        c.stallMs += ms
        EventLog.event("buffer_underrun", subjectKey to c.subject, "source" to c.source, "duration_ms" to ms)
        return ms
    }

    /** A stall that doesn't count (a skip within the recording): forgotten. */
    fun stallCancelled() {
        stallSince = null
    }

    fun release() {
        end()
        player.removeAnalyticsListener(this)
    }

    // --- counted and logged here ---

    override fun onAudioUnderrun(
        eventTime: EventTime,
        bufferSize: Int,
        bufferSizeMs: Long,
        elapsedSinceLastFeedMs: Long,
    ) {
        counts?.let { it.audioUnderruns++ }
        EventLog.event(
            "audio_underrun",
            subjectKey to counts?.subject,
            "buffer_ms" to bufferSizeMs,
            "since_feed_ms" to elapsedSinceLastFeedMs,
        )
    }

    override fun onAudioSinkError(eventTime: EventTime, audioSinkError: Exception) {
        EventLog.error("audio_sink_error", audioSinkError, subjectKey to counts?.subject)
    }

    override fun onDroppedVideoFrames(eventTime: EventTime, droppedFrames: Int, elapsedMs: Long) {
        counts?.let { it.droppedFrames += droppedFrames }
        EventLog.event(
            "dropped_frames",
            subjectKey to counts?.subject,
            "count" to droppedFrames,
            "over_ms" to elapsedMs,
        )
    }

    override fun onVideoDecoderInitialized(
        eventTime: EventTime,
        decoderName: String,
        initializedTimestampMs: Long,
        initializationDurationMs: Long,
    ) {
        counts?.videoDecoder = decoderName
    }

    override fun onAudioDecoderInitialized(
        eventTime: EventTime,
        decoderName: String,
        initializedTimestampMs: Long,
        initializationDurationMs: Long,
    ) {
        counts?.audioDecoder = decoderName
    }

    // --- the health line ---

    private val health: Runnable = object : Runnable {
        override fun run() {
            val c = counts ?: return
            val now = SystemClock.elapsedRealtime()
            val bytesNow = bytes.get()
            val seconds = ((now - healthAt) / 1000.0).coerceAtLeast(1.0)
            val kbps = ((bytesNow - healthBytes) * 8 / 1000 / seconds).toInt()
            val fields = listOf(subjectKey to c.subject) + healthFields(c) + ("kbps" to kbps) + healthFieldsAfter(c)
            EventLog.event("playback_health", *fields.toTypedArray())
            healthAt = now
            healthBytes = bytesNow
            handler.postDelayed(this, healthEveryMs)
        }
    }
}
