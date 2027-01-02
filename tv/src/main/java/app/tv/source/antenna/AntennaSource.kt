package app.tv.source.antenna

import app.tv.core.Native
import app.tv.core.Records
import app.tv.core.wantedLines
import app.hub.Hub
import app.hub.diagnostics.EventLog
import app.tv.model.Channel
import app.tv.model.ContentSource
import app.tv.model.Programme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException

/**
 * The antenna channels: the HDHomeRun's, through the hub on the Pi (server/src/antenna), which finds
 * the tuner, shares it between boxes and brings SiliconDust's guide. At home or away ([Hub]).
 */
class AntennaSource(private val http: OkHttpClient, private val hub: Hub) : ContentSource {
    override val sourceId = AntennaParser.SOURCE_ID
    override val name = "HDHomeRun"

    /** A box already curated in Lineup still gets the antenna category switched on when it first appears. */
    override val showNewGroups = true

    override suspend fun channels(): List<Channel> {
        val body = get("/antenna/lineup.json")
        val channels = Records(Native.antennaChannels(body, hub.url(http))).channels()
        EventLog.event("antenna_lineup", "channels" to channels.size)
        return channels
    }

    override suspend fun guide(channels: List<Channel>): Map<String, List<Programme>> = try {
        val body = get("/antenna/guide.json")
        val wanted = wantedLines(channels.mapNotNull { c -> c.guideId?.let { it to c.id } })
        Records(Native.antennaGuide(body, wanted)).guide().also { guide ->
            EventLog.event(
                "antenna_guide",
                "channels" to channels.size,
                "with_guide" to guide.count { it.value.isNotEmpty() },
            )
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: IOException) {
        guideFailed(e)
    }

    /** No guide from the hub: logged, and the repository asks again at the next refresh. */
    private fun guideFailed(error: Exception): Map<String, List<Programme>> {
        EventLog.error("antenna_guide_failed", error)
        return emptyMap()
    }

    private suspend fun get(path: String): String = withContext(Dispatchers.IO) {
        http.newCall(Request.Builder().url(hub.url(http) + path).build()).execute().use { response ->
            if (!response.isSuccessful) throw IOException("The hub answered ${response.code} for $path")
            response.body.string()
        }
    }
}
