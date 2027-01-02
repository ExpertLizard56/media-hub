package app.tv.source.hdhomerun

import app.tv.core.Native
import app.tv.core.Records
import app.tv.core.wantedLines
import app.hub.diagnostics.EventLog
import app.tv.model.Channel
import app.tv.model.ContentSource
import app.tv.model.GUIDE_HOURS
import app.tv.model.Programme
import app.tv.source.antenna.AntennaParser
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.net.URLEncoder
import java.time.Instant

/**
 * Antenna channels straight from an HDHomeRun tuner on the home network, by its address (Settings,
 * HDHomeRun), for a home without the Media Hub: its lineup, and SiliconDust's guide with the
 * tuner's DeviceAuth. Away from home it's reached only over a VPN to the home network. Each channel
 * takes one of the tuner's tuners while it plays; the hub shares them between devices instead.
 */
class HdHomeRunSource(private val http: OkHttpClient, base: String) : ContentSource {
    private val base = base.trimEnd('/')
    override val sourceId = AntennaParser.SOURCE_ID
    override val name = "HDHomeRun"
    override val showNewGroups = true

    override suspend fun channels(): List<Channel> {
        val lineup = get("$base/lineup.json")
        // Logos come with the guide; without it the channels just have none.
        val logos = try {
            guidePage(0)
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            logosFailed(e)
        }
        return try {
            Records(Native.tunerChannels(lineup, logos)).channels()
        } catch (e: IOException) {
            // A guide page that isn't one: the channels without logos, the lineup's own failure as is.
            if (logos.isEmpty()) throw e
            Records(Native.tunerChannels(lineup, logosFailed(e))).channels()
        }.also { EventLog.event("hdhomerun_lineup", "channels" to it.size) }
    }

    override suspend fun guide(channels: List<Channel>): Map<String, List<Programme>> = try {
        // A page is a few hours: paged through until a day ahead is covered.
        val until = Instant.now().plusSeconds(GUIDE_HOURS * 3600).epochSecond
        val pages = mutableListOf<String>()
        var start = 0L
        while (pages.size < MAX_PAGES) {
            val page = guidePage(start)
            pages += page
            val latest = Native.tunerLatestEnd(page)
            if (latest <= start || latest >= until) break
            start = latest
        }
        val wanted = wantedLines(channels.mapNotNull { c -> c.guideId?.let { it to c.id } })
        Records(Native.tunerGuide(pages.joinToString("\u0000"), wanted)).guide().also { guide ->
            EventLog.event(
                "hdhomerun_guide",
                "channels" to channels.size,
                "with_guide" to guide.count { it.value.isNotEmpty() },
                "pages" to pages.size,
            )
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: IOException) {
        guideFailed(e)
    }

    /** Logged, not swallowed: the channels are still there, just without their logos. */
    private fun logosFailed(error: Exception): String {
        EventLog.error("hdhomerun_logos_failed", error)
        return ""
    }

    /** No guide from the tuner: logged, and asked again at the next refresh. */
    private fun guideFailed(error: Exception): Map<String, List<Programme>> {
        EventLog.error("hdhomerun_guide_failed", error)
        return emptyMap()
    }

    /** SiliconDust's listings from [start] (0 = now), with the tuner's DeviceAuth, which changes, so it's read each time. */
    private suspend fun guidePage(start: Long): String {
        val auth = HdHomeRunParser.discover(get("$base/discover.json")).second ?: throw IOException("The tuner gave no DeviceAuth")
        val address = "https://api.hdhomerun.com/api/guide.php?DeviceAuth=" + URLEncoder.encode(auth, "UTF-8") +
            (if (start > 0) "&Start=$start" else "")
        return get(address)
    }

    private suspend fun get(address: String): String = withContext(Dispatchers.IO) {
        http.newCall(Request.Builder().url(address).build()).execute().use { response ->
            if (!response.isSuccessful) throw IOException("The tuner answered ${response.code}")
            response.body.string()
        }
    }

    private companion object {
        const val MAX_PAGES = 12
    }
}
