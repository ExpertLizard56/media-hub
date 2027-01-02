package app.tv.source.hdhomerun

import app.tv.core.Native
import app.tv.core.Records

/**
 * An HDHomeRun's own answers (lineup.json, discover.json) and SiliconDust's guide pages, read by
 * the Rust core (shared/core/src/tuner.rs). Its channels are the antenna's (same source id and
 * category), so a box moving between the hub and the tuner keeps its favourites.
 */
object HdHomeRunParser {
    /** discover.json's device id and DeviceAuth (what SiliconDust's guide asks for), null where missing. */
    fun discover(body: String): Pair<String?, String?> {
        val f = Records(Native.tunerDiscover(body)).first("D").orEmpty()
        return f.getOrNull(0)?.ifEmpty { null } to f.getOrNull(1)?.ifEmpty { null }
    }

    /** Whether discover.json came from an HDHomeRun (it names its device). */
    fun isTuner(discover: String): Boolean = discover(discover).first != null
}
