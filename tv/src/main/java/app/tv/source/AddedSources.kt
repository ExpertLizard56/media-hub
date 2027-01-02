package app.tv.source

import app.hub.Hub
import app.hub.diagnostics.EventLog
import app.tv.model.ContentSource
import app.tv.settings.Tuner
import app.tv.source.antenna.AntennaSource
import app.tv.source.hdhomerun.HdHomeRunParser
import app.tv.source.hdhomerun.HdHomeRunSource
import app.tv.source.playlist.M3uParser
import app.tv.source.playlist.PlaylistSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * Settings, HDHomeRun and M3U Playlist: checking what's typed when it's added, and the source for
 * what's saved. Each is asked once, when added, and what it turned out to be is kept.
 */
object AddedSources {
    /**
     * The HDHomeRun at [typed] ("192.168.1.50"), or the Media Hub there ("192.168.1.20", its port
     * found if it isn't typed), which brings a tuner's channels shared between devices and from away.
     * Throws with a message to show if it's neither.
     */
    suspend fun findTuner(http: OkHttpClient, typed: String): Tuner = withContext(Dispatchers.IO) {
        val (origin, portTyped) = origin(typed)
        val quick = quick(http)
        val tuner = when {
            answer(
                quick,
                "$origin/discover.json",
            )?.let(HdHomeRunParser::isTuner) == true -> Tuner(origin, throughHub = false)

            isHub(quick, origin) -> Tuner(origin, throughHub = true)

            !portTyped && isHub(quick, "$origin:$HUB_PORT") -> Tuner("$origin:$HUB_PORT", throughHub = true)

            else -> throw IOException("Couldn't find an HDHomeRun at that address")
        }
        EventLog.event("tuner_found", "through_hub" to tuner.throughHub)
        tuner
    }

    /** The playlist link [typed], checked to be one. Throws with a message to show if it isn't. */
    suspend fun checkPlaylist(http: OkHttpClient, typed: String): String = withContext(Dispatchers.IO) {
        val text = typed.trim()
        val link = if ("://" in text) text else "http://$text"
        link.toHttpUrlOrNull() ?: throw IOException("That isn't a link")
        if (answer(
                quick(http),
                link,
                limit = 4096,
            )?.let(M3uParser::isPlaylist) != true
        ) {
            throw IOException("Couldn't find a playlist at that link")
        }
        EventLog.event("playlist_found")
        link
    }

    /** The tuner's source. Through the app's own hub when it's that one (which also finds its way from away). */
    fun tunerSource(tuner: Tuner, http: OkHttpClient, hub: Hub, hubHomeUrl: String): ContentSource = when {
        !tuner.throughHub -> HdHomeRunSource(http, tuner.url)
        sameHost(tuner.url, hubHomeUrl) -> AntennaSource(http, hub)
        else -> AntennaSource(http, Hub(tuner.url, "", "", ""))
    }

    fun playlistSource(link: String, http: OkHttpClient): ContentSource = PlaylistSource(http, link)

    /** "http://host[:port]" from what was typed, and whether a port was typed. */
    private fun origin(typed: String): Pair<String, Boolean> {
        val text = typed.trim()
        val url = (if ("://" in text) text else "http://$text").toHttpUrlOrNull() ?: throw IOException(
            "That isn't an address",
        )
        val portTyped = text.substringAfter("://").substringBefore('/').contains(':')
        return "${url.scheme}://${url.host}" + (if (portTyped) ":${url.port}" else "") to portTyped
    }

    private fun quick(http: OkHttpClient) = http.newBuilder().connectTimeout(
        4,
        TimeUnit.SECONDS,
    ).readTimeout(8, TimeUnit.SECONDS).build()

    private fun isHub(http: OkHttpClient, origin: String) = answer(
        http,
        "$origin/antenna/lineup.json",
    )?.trimStart()?.startsWith("[") == true

    /** The start of what [address] answers with, or null if it doesn't answer well. */
    private fun answer(http: OkHttpClient, address: String, limit: Long = 64 * 1024): String? = try {
        http.newCall(Request.Builder().url(address).build()).execute().use { response ->
            if (!response.isSuccessful) null else response.peekBody(limit).string()
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: IOException) {
        noAnswer(e)
    } catch (e: IllegalArgumentException) {
        // The address isn't one OkHttp will ask: nothing answers it.
        noAnswer(e)
    }

    /** An answer that didn't come: logged (this is why what was typed isn't there), and null. */
    private fun noAnswer(error: Exception): String? {
        EventLog.error("added_source_no_answer", error)
        return null
    }

    private fun sameHost(a: String, b: String) =
        a.toHttpUrlOrNull()?.let { x -> b.toHttpUrlOrNull()?.let { y -> x.host == y.host && x.port == y.port } } == true

    private const val HUB_PORT = 8765
}
