package app.music.download

import app.hub.diagnostics.EventLog
import app.hub.store.SafeFile
import app.music.model.Track
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.IOException

/**
 * Songs kept on the phone, to play with no network (downloads/, one file per track id). Downloads
 * go one at a time in the background. Each gets [ATTEMPTS] tries a little apart (one failed try
 * used to drop it until the next start: a whole-library download missed a dozen songs, Oct 11);
 * ones still missing are remembered (wanted.txt) and tried again when the app comes back or starts.
 */
class DownloadStore(dir: File, private val http: OkHttpClient) {
    data class State(
        /** Track ids whose file is on the phone. */
        val downloaded: Set<String> = emptySet(),
        /** Asked for, not on the phone yet (the first one is downloading). */
        val waiting: List<String> = emptyList(),
        /** Tried [ATTEMPTS] times without luck; tried again when the app comes back. */
        val failed: Set<String> = emptySet(),
        /** Bytes of music on the phone. */
        val bytes: Long = 0,
    )

    private val folder = File(dir, "downloads").apply { mkdirs() }
    private val wantedFile = SafeFile(File(folder, "wanted.txt"), "download_list")
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val work = Channel<Track>(Channel.UNLIMITED)
    private val _state = MutableStateFlow(scan())
    val state: StateFlow<State> = _state.asStateFlow()

    init {
        scope.launch { for (track in work) fetch(track) }
    }

    /** The phone's copy of a track, if it has one. */
    fun localFile(trackId: String): File? = fileFor(trackId).takeIf { trackId in _state.value.downloaded }

    fun isDownloaded(trackId: String) = trackId in _state.value.downloaded

    /** Downloads every one of [tracks] not already on the phone. */
    fun download(tracks: List<Track>) {
        val s = _state.value
        val new = tracks.filter { it.id !in s.downloaded && it.id !in s.waiting }.distinctBy { it.id }
        if (new.isEmpty()) return
        _state.update { it.copy(waiting = it.waiting + new.map(Track::id)) }
        saveWanted()
        new.forEach { work.trySend(it) }
        EventLog.event("download_queued", "tracks" to new.size)
    }

    /** Takes [trackIds] off the phone (and out of the waiting list). */
    fun remove(trackIds: Collection<String>) {
        val ids = trackIds.toSet()
        ids.forEach { fileFor(it).delete() }
        _state.update { it.copy(downloaded = it.downloaded - ids, waiting = it.waiting - ids) }
        _state.update { it.copy(bytes = totalBytes()) }
        saveWanted(dropped = ids)
    }

    /**
     * At start-up and each time the app comes back: the ones still wanted (from last time, or that
     * failed), now that the library can say what they are.
     */
    fun resume(resolve: (String) -> Track?) {
        val wanted = wantedFile.read()?.lines().orEmpty().filter { it.isNotBlank() }
        _state.update { it.copy(failed = emptySet()) }
        val tracks = wanted.mapNotNull(resolve)
        if (tracks.isNotEmpty()) download(tracks)
    }

    private suspend fun fetch(track: Track) {
        val target = fileFor(track.id)
        val partial = File(folder, target.name + ".part")
        for (attempt in 1..ATTEMPTS) {
            if (track.id !in _state.value.waiting) return // removed while it waited
            try {
                val expected: Long
                http.newCall(Request.Builder().url(track.downloadUrl).build()).execute().use { response ->
                    if (!response.isSuccessful) throw IOException("HTTP ${response.code}")
                    expected = response.body.contentLength()
                    partial.outputStream().use { out -> response.body.byteStream().copyTo(out) }
                }
                keepWhole(partial, target, expected)
                if (track.id !in _state.value.waiting) { // removed while it downloaded
                    target.delete()
                    return
                }
                _state.update {
                    it.copy(
                        downloaded = it.downloaded + track.id,
                        waiting = it.waiting - track.id,
                        failed = it.failed - track.id,
                        bytes = it.bytes + target.length(),
                    )
                }
                saveWanted()
                if (attempt > 1) EventLog.event("download_recovered", "track" to track.id, "attempt" to attempt)
                return
            } catch (e: CancellationException) {
                throw e
            } catch (e: IOException) {
                // No network, an answer cut off, or no room for the file: tried again in a moment.
                partial.delete()
                EventLog.error("download_failed", e, "track" to track.id, "attempt" to attempt)
                if (attempt < ATTEMPTS) delay(RETRY_AFTER_MS * attempt)
            }
        }
        // Still wanted (wanted.txt keeps it): tried again when the app comes back or starts.
        _state.update { it.copy(waiting = it.waiting - track.id, failed = it.failed + track.id) }
    }

    /** A cut-off download is a failed one, not a short song, and neither is one that won't save. */
    private fun keepWhole(partial: File, target: File, expected: Long) {
        val got = partial.length()
        val why = when {
            expected > 0 && got != expected -> "Got $got of $expected bytes"
            got == 0L -> "Empty file"
            !partial.renameTo(target) -> "Couldn't save the file"
            else -> return
        }
        throw IOException(why)
    }

    /** "hub:07bf…" is saved as "hub_07bf….audio" (scan() turns it back). */
    private fun fileFor(trackId: String) = File(folder, trackId.replace(Regex("[^A-Za-z0-9_-]"), "_") + ".audio")

    private fun scan(): State {
        val ids = folder.listFiles { f -> f.name.endsWith(".audio") }.orEmpty()
            .map { it.name.removeSuffix(".audio").replaceFirst("hub_", "hub:") }.toSet()
        return State(downloaded = ids, bytes = totalBytes())
    }

    private fun totalBytes(): Long = folder.listFiles { f -> f.name.endsWith(".audio") }.orEmpty().sumOf { it.length() }

    private companion object {
        const val ATTEMPTS = 4
        const val RETRY_AFTER_MS = 5_000L
    }

    /** What's still wanted: the waiting list, plus failed ones (so a later start tries them again). */
    private fun saveWanted(dropped: Set<String> = emptySet()) {
        val s = _state.value
        val wanted = (s.waiting + wantedFile.read()?.lines().orEmpty())
            .filter { it.isNotBlank() && it !in s.downloaded && it !in dropped }.distinct()
        wantedFile.write(wanted.joinToString("\n"))
    }
}
