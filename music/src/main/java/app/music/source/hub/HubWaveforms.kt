package app.music.source.hub

import app.hub.diagnostics.EventLog
import app.music.model.Track
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.IOException

/**
 * Songs' shapes for the waveform progress bar (server/src/music/wave.rs): a few hundred bytes each,
 * fetched once and kept on the phone (waves/), so a song played before shows its shape offline.
 */
class HubWaveforms(private val http: OkHttpClient, dir: File) {
    private val folder = File(dir, "waves").apply { mkdirs() }
    private val memory = object : LinkedHashMap<String, ByteArray>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, ByteArray>?) = size > 64
    }

    /** The track's shape (one loudness byte per bar), or null if it has none yet or can't be had. */
    suspend fun load(track: Track): ByteArray? {
        val url = track.waveUrl ?: return null
        synchronized(memory) { memory[url] }?.let { return it }
        return withContext(Dispatchers.IO) {
            // Named by track and version (the ?v= the hub gives), so a remade shape replaces the old.
            val version = url.substringAfter("?v=", "0")
            val name = track.id.replace(Regex("[^A-Za-z0-9_-]"), "_")
            val file = File(folder, "$name-$version.wave")
            if (!file.exists()) folder.listFiles { f -> f.name.startsWith("$name-") }?.forEach { it.delete() }
            val bars = try {
                if (file.exists()) {
                    file.readBytes()
                } else {
                    http.newCall(Request.Builder().url(url).build()).execute().use { response ->
                        if (!response.isSuccessful) throw IOException("HTTP ${response.code}")
                        response.body.bytes().also { file.writeBytes(it) }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: IOException) {
                // No network, or an answer cut off: the song shows no shape, and the next look tries again.
                EventLog.error("wave_load_failed", e, "track" to track.id)
                return@withContext null
            } catch (e: IllegalArgumentException) {
                // The shape's address isn't one (a hub address that isn't): the same as unreachable.
                EventLog.error("wave_load_failed", e, "track" to track.id)
                return@withContext null
            }
            bars.takeIf { it.isNotEmpty() }?.also { synchronized(memory) { memory[url] = it } }
        }
    }
}
