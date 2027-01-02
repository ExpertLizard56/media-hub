package app.tv.source.xtream

import app.hub.diagnostics.EventLog
import app.tv.model.Channel
import app.tv.model.ContentSource
import app.tv.model.GUIDE_HOURS
import app.tv.model.Programme
import app.tv.settings.XtreamCredentials
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import app.tv.core.Native
import app.tv.core.Records
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.time.Duration
import java.time.Instant
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicInteger

/** Live channels from an Xtream Codes panel, talked to directly — never through the Pi. */
class XtreamSource(private val api: XtreamApi, private val credentials: XtreamCredentials) : ContentSource {
    override val sourceId = SOURCE_ID
    override val name = "Xtream Codes"

    override suspend fun channels(): List<Channel> = coroutineScope {
        // All three requests at once (they were one after another, a round trip each); the login is
        // still checked before anything else is used, and a refused one cancels the other two.
        val loginRequest = async { api.authenticate() }
        // Their failures are held until the login is checked, so a refused login still reads as one.
        val categoriesRequest = async { runCatching { api.liveCategories() } }
        val streamsRequest = async { runCatching { api.liveStreams() } }
        val started = System.currentTimeMillis()
        val auth = try {
            loginRequest.await()
        } catch (e: XtreamException) {
            // A refused or failed login: nothing else is worth waiting for.
            categoriesRequest.cancel()
            streamsRequest.cancel()
            throw e
        }
        EventLog.event(
            "xtream_login",
            "authorized" to auth.authorized,
            "status" to auth.status,
            "expires" to auth.expiresAt,
            "max_connections" to auth.maxConnections,
            "active_connections" to auth.activeConnections,
            "formats" to auth.allowedOutputFormats.joinToString(","),
        )
        if (!auth.authorized) {
            categoriesRequest.cancel()
            streamsRequest.cancel()
            throw XtreamException(XtreamErrors.forRefusedAccount(auth.status))
        }

        val formats = auth.allowedOutputFormats.joinToString(",")
        val categories = categoriesRequest.await().getOrThrow()
        val streams = streamsRequest.await().getOrThrow()
        val elapsed = System.currentTimeMillis() - started
        // Read, mapped and cleaned up (region tags off the names, countries) in one pass in the Rust
        // core: the Kotlin did it in three, the clean-up alone ~350 ms on four cores for 5,700 channels.
        val mapStarted = System.currentTimeMillis()
        val records = withContext(Dispatchers.Default) {
            xtream { Records(Native.xtreamChannels(categories, streams, streamUrlPrefix(credentials), formats)) }
        }
        val counts = records.first("S").orEmpty().map { it.toIntOrNull() ?: 0 }
        EventLog.event(
            "xtream_channels_loaded",
            "channels" to counts.getOrElse(0) { 0 },
            "skipped_channels" to counts.getOrElse(1) { 0 },
            "categories" to counts.getOrElse(2) { 0 },
            "skipped_categories" to counts.getOrElse(3) { 0 },
            "format" to if (formats.isEmpty() || formats.split(',').any { it.equals("ts", true) }) "ts" else "m3u8",
            "ms" to elapsed,
        )
        // Category names are what channel filtering keys on; log them so a provider rename is visible.
        for ((name, count) in records.of("K")) {
            EventLog.event("xtream_category", "name" to name, "channels" to (count.toIntOrNull() ?: 0))
        }
        val channels = records.channels()
        EventLog.event("xtream_mapped", "ms" to System.currentTimeMillis() - mapStarted)
        EventLog.event("channel_countries", "counts" to records.first("N")?.firstOrNull().orEmpty())
        EventLog.event("region_prefixes_stripped", "tags" to records.first("R")?.firstOrNull().orEmpty())
        channels
    }

    /**
     * Each channel's own full guide (get_simple_data_table), a few at a time, trimmed to the next
     * [GUIDE_HOURS] hours. Not get_short_epg: whatever limit it's asked for, this provider's stops
     * about 3 hours ahead (Sep 28: 3 listings a channel for limit=60; the full guide reaches 24-30 hours).
     */
    override suspend fun guide(channels: List<Channel>): Map<String, List<Programme>> = coroutineScope {
        val started = System.currentTimeMillis()
        val gate = Semaphore(GUIDE_REQUESTS_AT_ONCE)
        val failed = AtomicInteger(0)
        val listingCount = AtomicInteger(0)
        val hoursAhead = ConcurrentLinkedQueue<Int>()
        fun guideFailed(channel: Channel, e: Exception): Pair<String, List<Programme>>? {
            failed.incrementAndGet()
            EventLog.error("xtream_epg_failed", e, "channel" to channel.id)
            return null
        }
        val results = channels.map { channel ->
            async {
                gate.withPermit {
                    try {
                        val streamId = channel.id.removePrefix("$sourceId:")
                        val now = Instant.now()
                        val body = api.fullEpg(streamId)
                        // By start, episode markers split off the plot, in the Rust core.
                        val listings = withContext(Dispatchers.Default) {
                            val from = now.epochSecond
                            xtream { Records(Native.xtreamGuide(body, channel.id, from, from + GUIDE_HOURS * 3600)) }
                        }.programmes()
                        listings.lastOrNull()?.let { hoursAhead.add(Duration.between(now, it.end).toHours().toInt()) }
                        listingCount.addAndGet(listings.size)
                        // Only channels whose guide came back empty: a line per channel for every guide
                        // (~145 KB a start-up) pushed playback history out of the 1.5 MB log (Sep 28).
                        if (listings.isEmpty()) EventLog.event("xtream_epg_empty", "channel" to channel.id)
                        channel.id to listings
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: XtreamException) {
                        guideFailed(channel, e)
                    }
                }
            }
        }.awaitAll().filterNotNull().toMap()
        EventLog.event(
            "xtream_epg_loaded",
            "requested" to channels.size,
            "with_guide" to results.count { it.value.isNotEmpty() },
            "failed" to failed.get(),
            "listings" to listingCount.get(),
            // How far the guides reach, fewest hours first: the provider may list less than a day.
            "hours_ahead" to
                hoursAhead.sorted().let { h ->
                    if (h.isEmpty()) "" else "min ${h.first()} median ${h[h.size / 2]} max ${h.last()}"
                },
            "ms" to System.currentTimeMillis() - started,
        )
        results
    }
}

/**
 * "<server>/live/<user>/<pass>/" with the login properly encoded. Built once per load and shared by
 * every channel: a full URL per channel took ~3.5 s for 5,700 channels on an Onn box.
 */
private fun streamUrlPrefix(credentials: XtreamCredentials): String = credentials.serverUrl.toHttpUrl().newBuilder()
    .addPathSegment("live")
    .addPathSegment(credentials.username)
    .addPathSegment(credentials.password)
    .addPathSegment("")
    .build()
    .toString()

private const val SOURCE_ID = "xtream"

/** Guide requests in flight at once (API calls, not streams: they don't count against the connection limit). */
private const val GUIDE_REQUESTS_AT_ONCE = 6
