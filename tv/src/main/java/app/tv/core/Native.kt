package app.tv.core

import java.io.IOException

/**
 * The shared Rust core in its TV mode (shared/core, libmedia_core.so): reading channel lists and guides, and timeshift's
 * stream joining and keyframe index. Lists come back as text records ([Records]); a failure is
 * an [IOException] with a plain-language message.
 */
object Native {
    init {
        System.loadLibrary("media_core")
    }

    /** An M3U playlist: a `U` record (its guide's address, may be empty) then `C` channels. */
    @Throws(IOException::class) external fun m3u(body: String): String

    /** An XMLTV guide, read as it downloads: [wanted] is "guide id\tchannel id" lines. */
    external fun xmltvOpen(wanted: String, fromMs: Long, untilMs: Long): Long

    external fun xmltvFeed(handle: Long, bytes: ByteArray, n: Int)

    /** `G` and `P` records; frees the handle. */
    external fun xmltvFinish(handle: Long): String

    /** The login: an `A` record (authorized, status, expires, max connections, active, formats). */
    @Throws(IOException::class) external fun xtreamAuth(body: String): String

    /** The live list, mapped and cleaned up: `S`, `K`, `N`, `R` records (for the log) then `C`. */
    @Throws(IOException::class)
    external fun xtreamChannels(categories: String, streams: String, prefix: String, formats: String): String

    /** One channel's guide: an `S` record (unreadable listings) then `P` records, by start. */
    @Throws(IOException::class)
    external fun xtreamGuide(body: String, channelId: String, fromSec: Long, untilSec: Long): String

    /** The hub's antenna lineup as `C` records, streams under [hub]. */
    @Throws(IOException::class) external fun antennaChannels(body: String, hub: String): String

    /** The hub's antenna guide: [wanted] is "number\tchannel id" lines. */
    @Throws(IOException::class) external fun antennaGuide(body: String, wanted: String): String

    /** An HDHomeRun's discover.json: a `D` record, device id and DeviceAuth (empty if missing). */
    external fun tunerDiscover(body: String): String

    /** An HDHomeRun's lineup as `C` records, logos from a guide page ([logos] may be empty). */
    @Throws(IOException::class) external fun tunerChannels(lineup: String, logos: String): String

    /** SiliconDust guide pages (joined by '\u0000'); [wanted] is "number\tchannel id" lines. */
    @Throws(IOException::class) external fun tunerGuide(pages: String, wanted: String): String

    /** The latest end on a guide page (epoch seconds), 0 if none. */
    external fun tunerLatestEnd(page: String): Long

    /** A timeshift recording's stream joiner and indexer; [tsClose] frees it. */
    external fun tsOpen(): Long

    external fun tsClose(handle: Long)

    external fun tsReconnected(handle: Long, gapMs: Long)

    /** The bytes to record from this read (whole packets, joined up); may be empty. */
    external fun tsFeed(handle: Long, bytes: ByteArray, n: Int): ByteArray

    /** Keyframes found since the last call: offset, time (µs), offset, time, … */
    external fun tsKeyframes(handle: Long): LongArray

    /** The latest video time seen (µs), -1 before one. */
    external fun tsLatestUs(handle: Long): Long

    /** Rejoins since the last call, a line each: how, jump (ms), bytes dropped. */
    external fun tsRejoins(handle: Long): String
}
