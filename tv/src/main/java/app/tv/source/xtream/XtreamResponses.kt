package app.tv.source.xtream

import app.tv.core.Native
import app.tv.core.Records
import java.io.IOException
import java.time.Instant

/** player_api.php with no action: account status. Never leaves this package. */
data class XtreamAuthResponse(
    val authorized: Boolean,
    val status: String?,
    val expiresAt: Instant?,
    val maxConnections: Int?,
    val activeConnections: Int?,
    val allowedOutputFormats: List<String>,
) {
    companion object {
        /** Read by the Rust core (shared/core/src/xtream.rs). */
        fun parse(body: String): XtreamAuthResponse {
            val f = xtream { Records(Native.xtreamAuth(body)) }.first("A")
                ?: throw XtreamException(XtreamErrors.NOT_A_PROVIDER)
            return XtreamAuthResponse(
                authorized = f[0] == "1",
                status = f[1].ifEmpty { null },
                expiresAt = f[2].toLongOrNull()?.let(Instant::ofEpochSecond),
                maxConnections = f[3].toIntOrNull(),
                activeConnections = f[4].toIntOrNull(),
                allowedOutputFormats = f[5].split(',').filter { it.isNotEmpty() },
            )
        }
    }
}

class XtreamException(message: String, cause: Throwable? = null) : Exception(message, cause)

/** A call into the Rust core, its failure (already in plain words) as an [XtreamException]. */
inline fun <T> xtream(call: () -> T): T = try {
    call()
} catch (e: IOException) {
    throw XtreamException(e.message ?: XtreamErrors.BAD_LIST, e)
}
