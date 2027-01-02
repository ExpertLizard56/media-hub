package app.tv.source.playlist

import app.hub.diagnostics.EventLog
import app.tv.model.Channel
import app.tv.model.ContentSource
import app.tv.model.GUIDE_HOURS
import app.tv.model.Programme
import app.tv.core.Native
import app.tv.core.Records
import app.tv.core.wantedLines
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.util.zip.GZIPInputStream

/**
 * Channels from an M3U playlist link (Settings, M3U Playlist): a private IPTV server's, or a
 * tool's like Threadfin. Its guide is the XMLTV file the playlist names, if it names one, read once
 * for every channel and kept for [GUIDE_KEEP_MS] (the repository asks in batches).
 */
class PlaylistSource(private val http: OkHttpClient, private val url: String) : ContentSource {
    override val sourceId = M3uParser.SOURCE_ID
    override val name = "The M3U playlist"
    override val showNewGroups = true

    @Volatile private var guideUrl: String? = null

    /** The playlist has been read in this run (so [guideUrl] is known). */
    @Volatile private var read = false

    @Volatile private var known: List<Channel> = emptyList()
    private val guideLock = Mutex()
    private var guide: Map<String, List<Programme>> = emptyMap()
    private var guideAt = 0L

    override suspend fun channels(): List<Channel> {
        val records = withContext(Dispatchers.IO) { Records(Native.m3u(get(url) { it.reader().readText() })) }
        guideUrl = records.first("U")?.firstOrNull()?.ifEmpty { null }
        read = true
        return records.channels().also {
            known = it
            EventLog.event("playlist_channels", "channels" to it.size, "guide" to (guideUrl != null))
        }
    }

    override suspend fun guide(channels: List<Channel>): Map<String, List<Programme>> {
        return try {
            // Asked before the channels this time (the saved list's guide, at start): the playlist says where the guide is.
            if (!read) this.channels()
            val address = guideUrl ?: return channels.associate { it.id to emptyList() }
            val all = guideLock.withLock {
                if (System.currentTimeMillis() - guideAt > GUIDE_KEEP_MS) {
                    guide = fetchGuide(address, known.ifEmpty { channels })
                    guideAt = System.currentTimeMillis()
                }
                guide
            }
            channels.associate { it.id to all[it.id].orEmpty() }
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            guideFailed(e)
        } catch (e: IllegalArgumentException) {
            // The server answered, but not with a guide this app can read.
            guideFailed(e)
        }
    }

    /** No guide from the playlist's server: logged, and asked again at the next refresh. */
    private fun guideFailed(error: Exception): Map<String, List<Programme>> {
        EventLog.error("playlist_guide_failed", error)
        return emptyMap()
    }

    private suspend fun fetchGuide(address: String, channels: List<Channel>): Map<String, List<Programme>> =
        withContext(
            Dispatchers.IO,
        ) {
            val wanted = channels.mapNotNull { c -> c.guideId?.let { it to c.id } }
            val now = System.currentTimeMillis()
            get(address) { stream ->
                // Often gzipped (epg.xml.gz), whatever the server says it is.
                val buffered = stream.buffered()
                buffered.mark(2)
                val gzip = buffered.read() == 0x1f && buffered.read() == 0x8b
                buffered.reset()
                val input = if (gzip) GZIPInputStream(buffered) else buffered
                // Read as it downloads, a programme at a time: a provider's guide can be hundreds of MB.
                val guide = Native.xmltvOpen(wantedLines(wanted), now, now + GUIDE_HOURS * 3_600_000L)
                val buffer = ByteArray(64 * 1024)
                try {
                    while (true) {
                        val n = input.read(buffer)
                        if (n < 0) break
                        Native.xmltvFeed(guide, buffer, n)
                    }
                } catch (e: Exception) {
                    Native.xmltvFinish(guide)
                    throw e
                }
                Records(Native.xmltvFinish(guide)).guide()
            }.also { guide ->
                EventLog.event(
                    "playlist_guide",
                    "channels" to wanted.size,
                    "with_guide" to guide.count { it.value.isNotEmpty() },
                )
            }
        }

    private fun <T> get(address: String, read: (java.io.InputStream) -> T): T =
        http.newCall(Request.Builder().url(address).build()).execute().use { response ->
            if (!response.isSuccessful) throw IOException("The server answered ${response.code}")
            read(response.body.byteStream())
        }

    private companion object {
        const val GUIDE_KEEP_MS = 60 * 60 * 1000L
    }
}
