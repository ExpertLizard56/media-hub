package app.tv.player.timeshift

import android.net.Uri
import android.os.SystemClock
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import app.hub.diagnostics.EventLog
import app.tv.core.Native
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.io.InterruptedIOException
import java.io.RandomAccessFile
import java.util.ArrayDeque
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.thread
import kotlin.concurrent.withLock

/**
 * One channel's stream, recorded to the box's storage as it arrives, the way a cable box does: the
 * player plays it from here ([TimeshiftDataSource]), so it can pause, skip back and forward, and
 * go back to live.
 *
 * - One connection to the channel, as before: the player reads the same bytes the moment they're
 *   written, so live playback and channel changes are as quick as playing the stream directly.
 * - Kept in [CHUNK_BYTES] files, so the oldest can be deleted as the recording passes [retentionUs]
 *   (an hour, Sep 30), or sooner if the box runs short of space.
 * - Every video keyframe is indexed (the Rust core, shared/core/src/ts.rs): where a skip can start playing from.
 * - If the connection drops, it's made again at once, whatever the player is doing, and the new
 *   stream joined on to what's recorded (the same Rust recorder). It used to wait for the player to read up
 *   to the drop: while paused, skipped back or with a full buffer nothing was recorded, and "live"
 *   stood still at the drop (Oct 4).
 */
@OptIn(UnstableApi::class)
class TimeshiftRecording(
    private val dir: File,
    private val url: String,
    private val http: OkHttpClient,
    private val userAgent: String,
    /** Counts every byte received, for the player's bitrate measurements. */
    private val bytesReceived: AtomicLong,
    private val retentionUs: Long = RETENTION_US,
) {
    private val lock = ReentrantLock()
    private val grew = lock.newCondition()

    // Guarded by lock.
    private var written = 0L
    private var firstKept = 0L
    private var deletedBelow = 0L // chunks below this are gone
    private val keyframes = ArrayDeque<Keyframe>()
    private var failure: IOException? = null
    private var stopped = false
    private var worker: Thread? = null
    private var call: Call? = null
    private var latestUs = -1L // the newest video time recorded

    /** Whether a recorder thread holds [native]; the last one out after [stop] frees it. */
    private var recording = false

    private class Keyframe(val offset: Long, val timeUs: Long)

    /**
     * The Rust recorder (packet joiner and keyframe indexer). Only the recorder thread uses it, so
     * each read costs one call and one write instead of one per 188-byte packet.
     */
    private var native = Native.tsOpen()
    private val dataSpec = DataSpec(Uri.parse(url))

    // The recorder thread's own.
    private var out: RandomAccessFile? = null
    private var outChunk = -1L

    /** When the last bytes came, for how long a dropped connection was down. */
    private var lastDataAt = 0L

    init {
        dir.deleteRecursively()
        dir.mkdirs()
    }

    /** Starts (or, after a dropped connection, restarts) receiving the stream. */
    fun ensureRunning() = lock.withLock {
        if (stopped || worker?.isAlive == true) return
        failure = null
        recording = true
        worker = thread(name = "timeshift-recorder", isDaemon = true) { receive() }
    }

    /** Receives the stream, making the connection again each time it drops, until stopped or it can't be. */
    private fun receive() {
        val request = Request.Builder().url(url).header("User-Agent", userAgent).build()
        // When the run of failed attempts began; 0 while the stream is coming in.
        var failingSince = 0L
        try {
            while (true) {
                val newCall = lock.withLock {
                    if (stopped) return
                    http.newCall(request).also { call = it }
                }
                var received = false
                try {
                    readStream(newCall) { buffer, n ->
                        received = true
                        failingSince = 0
                        lastDataAt = SystemClock.elapsedRealtime()
                        bytesReceived.addAndGet(n.toLong())
                        record(Native.tsFeed(native, buffer, n))
                    }
                } catch (e: IOException) {
                    failingSince = handleFailure(e, failingSince, received) ?: return
                    // A stream that was coming in is asked for again at once; a refused one after a pause.
                    if (!received) Thread.sleep(RECONNECT_PAUSE_MS)
                }
            }
        } catch (e: InterruptedException) {
            // Stopped.
        } finally {
            out?.close()
            out = null
            outChunk = -1
            lock.withLock {
                recording = false
                if (stopped) free()
            }
        }
    }

    /**
     * Reads [newCall]'s stream until it ends, handing each read to [onChunk]. The end of it, a drop
     * and a refused response all fail as an IOException, as the player's own data source would.
     */
    private fun readStream(newCall: Call, onChunk: (ByteArray, Int) -> Unit) {
        newCall.execute().use { response ->
            if (!response.isSuccessful) {
                throw HttpDataSource.InvalidResponseCodeException(
                    response.code,
                    response.message,
                    null,
                    response.headers.toMultimap(),
                    dataSpec,
                    ByteArray(0),
                )
            }
            Native.tsReconnected(native, SystemClock.elapsedRealtime() - lastDataAt)
            val input = response.body.byteStream()
            val buffer = ByteArray(READ_BYTES)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) throw IOException("the stream ended")
                if (n > 0) onChunk(buffer, n)
            }
        }
    }

    /**
     * A failed attempt: logged when it starts a run of failures, then tried again, or — after
     * [FIRST_CONNECT_FOR_MS] with nothing recorded, or [RECONNECT_FOR_MS] once something has been —
     * given up on with the player told (it tries again itself, or says the channel can't be played).
     *
     * Returns when the run of failures began, for the next attempt, or null once given up.
     */
    private fun handleFailure(error: IOException, failingSince: Long, received: Boolean): Long? {
        val recorded = lock.withLock { if (stopped) return null else written }
        val now = SystemClock.elapsedRealtime()
        // Data in this attempt ends any run before it; a first failure starts one.
        val startsRun = received || failingSince == 0L
        val since = if (startsRun) now else failingSince
        if (startsRun) {
            EventLog.event(
                "timeshift_connection_lost",
                "error" to error.message,
                "recorded_mb" to recorded / 1_000_000,
            )
        }
        val limit = if (recorded == 0L) FIRST_CONNECT_FOR_MS else RECONNECT_FOR_MS
        if (now - since < limit) return since
        tellPlayer(error)
        return null
    }

    /** Tells the player the channel failed, as the source it reads from would. */
    private fun tellPlayer(error: IOException) {
        lock.withLock {
            failure = error as? HttpDataSource.HttpDataSourceException
                ?: HttpDataSource.HttpDataSourceException.createForIOException(
                    error,
                    dataSpec,
                    HttpDataSource.HttpDataSourceException.TYPE_READ,
                )
            grew.signalAll()
        }
    }

    /** Writes what the Rust recorder gave back to the end of the recording, indexes it, and lets waiting readers on. */
    private fun record(bytes: ByteArray) {
        val length = bytes.size
        if (length == 0) return
        var done = 0
        val start = lock.withLock { written }
        while (done < length) {
            val offset = start + done
            val chunk = offset / CHUNK_BYTES
            if (chunk != outChunk) {
                out?.close()
                out = RandomAccessFile(chunkFile(chunk), "rw").also { it.seek(offset % CHUNK_BYTES) }
                outChunk = chunk
            }
            val count = minOf(CHUNK_BYTES - offset % CHUNK_BYTES, (length - done).toLong()).toInt()
            out!!.write(bytes, done, count)
            done += count
        }
        val found = Native.tsKeyframes(native)
        val live = Native.tsLatestUs(native)
        val rejoins = Native.tsRejoins(native)
        lock.withLock {
            for (k in found.indices step 2) keyframes.addLast(Keyframe(found[k], found[k + 1]))
            latestUs = live
            val chunkBefore = written / CHUNK_BYTES
            written += length
            if (written / CHUNK_BYTES != chunkBefore) prune()
            grew.signalAll()
        }
        if (rejoins.isNotEmpty()) {
            for (line in rejoins.lineSequence().filter { it.isNotEmpty() }) {
                val (how, jumpMs, dropped) = line.split('\t')
                EventLog.event(
                    "timeshift_rejoined",
                    "how" to how,
                    "jump_ms" to jumpMs.toLong(),
                    "dropped_kb" to dropped.toLong() / 1024,
                )
            }
        }
    }

    /** Frees the Rust recorder once. Under lock, with no recorder thread left. */
    private fun free() {
        if (native != 0L) Native.tsClose(native)
        native = 0L
    }

    /** Drops what's older than the retention (or, short of space, the oldest chunk). Under lock. */
    private fun prune() {
        val writing = written / CHUNK_BYTES
        if (dir.usableSpace < MIN_FREE_BYTES) {
            val past = firstKept / CHUNK_BYTES + 1
            if (past <
                writing
            ) {
                while (keyframes.size > 1 &&
                    keyframes.first().offset / CHUNK_BYTES < past
                ) {
                    keyframes.removeFirst()
                }
            }
        }
        val live = latestUs
        while (keyframes.size > 1 && live - keyframes.elementAt(
                1,
            ).timeUs > retentionUs + PRUNE_SLACK_US
        ) {
            keyframes.removeFirst()
        }
        firstKept = keyframes.firstOrNull()?.offset ?: firstKept
        while (deletedBelow < firstKept / CHUNK_BYTES) chunkFile(deletedBelow++).delete()
    }

    /**
     * Waits up to [waitMs] for bytes at [offset] to be recorded, then says how many can be read
     * there without crossing into the next chunk file. Throws if the stream failed or those bytes
     * are no longer kept.
     */
    fun available(offset: Long, waitMs: Long): Int = lock.withLock {
        var remaining = TimeUnit.MILLISECONDS.toNanos(waitMs)
        while (written <= offset) {
            failure?.let { throw it }
            if (stopped) throw IOException("recording stopped")
            if (remaining <= 0) throw IOException("the stream stalled")
            try {
                remaining = grew.awaitNanos(remaining)
            } catch (e: InterruptedException) {
                throw InterruptedIOException()
            }
        }
        if (offset / CHUNK_BYTES < deletedBelow) throw IOException("older than the recording keeps")
        minOf(written - offset, CHUNK_BYTES - offset % CHUNK_BYTES).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
    }

    /** Where to start playing to show [timeUs]: the last keyframe at or before it that's still kept. */
    fun seekPoint(timeUs: Long): Pair<Long, Long> = lock.withLock {
        val point = keyframes.lastOrNull { it.timeUs <= timeUs } ?: keyframes.firstOrNull()
        point?.let { it.timeUs to it.offset } ?: (0L to 0L)
    }

    /** The newest moment recorded (the live edge), on the player's timeline. */
    val liveUs: Long get() = lock.withLock { latestUs.coerceAtLeast(0) }

    /** The oldest moment that can be skipped back to. */
    val earliestUs: Long get() = lock.withLock {
        maxOf(keyframes.firstOrNull()?.timeUs ?: 0L, latestUs - retentionUs)
    }

    fun chunkFile(chunk: Long) = File(dir, "$chunk.ts")

    /** Stops receiving and deletes the recording. */
    fun stop() {
        lock.withLock {
            stopped = true
            call?.cancel()
            if (!recording) free()
            grew.signalAll()
        }
        thread(name = "timeshift-cleanup", isDaemon = true) { dir.deleteRecursively() }
    }

    companion object {
        /** How far back a channel can be rewound: an hour (Sep 30). */
        const val RETENTION_US = 60 * 60 * 1_000_000L

        /** Kept past the hour, so what's being played an hour behind isn't deleted under it. */
        private const val PRUNE_SLACK_US = 2 * 60 * 1_000_000L
        const val CHUNK_BYTES = 16L * 1024 * 1024
        private const val READ_BYTES = 64 * 1024

        /** Below this much free space, the oldest of the recording goes early. */
        private const val MIN_FREE_BYTES = 1L * 1024 * 1024 * 1024

        /** Between attempts when a connection can't be made. */
        private const val RECONNECT_PAUSE_MS = 1_000L

        /** A channel that never answers is given up on after this long (the player says so). */
        private const val FIRST_CONNECT_FOR_MS = 10_000L

        /** A dropped channel is tried this long before the player is told. */
        private const val RECONNECT_FOR_MS = 45_000L
    }
}
