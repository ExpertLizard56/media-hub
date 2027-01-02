package app.hub.diagnostics

import android.content.Context
import android.os.Build
import androidx.core.content.edit
import app.hub.Hub
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.time.Instant
import java.time.format.DateTimeParseException
import java.util.UUID
import java.util.concurrent.ExecutionException
import java.util.zip.GZIPOutputStream

/**
 * Sends this device's event log to the hub on the Pi ([Hub], at home or away), so a box or phone
 * nobody can reach over adb (at someone else's house, in a pocket) can still be diagnosed.
 * Used by both apps; [appVersion] is the app's own, and [nameSuffix] tells the hub which app a
 * device's log is from when it's not the TV app (" (Music)"). Only lines not sent before
 * go, compressed; a failed upload is retried with the same lines next time.
 *
 * The other network use outside a source module, with logos and updates (CONVENTIONS.md).
 */
class DiagnosticsUploader(
    context: Context,
    private val http: OkHttpClient,
    private val hub: Hub,
    private val appVersion: String,
    nameSuffix: String = "",
) {
    private val prefs = context.getSharedPreferences("diagnostics", Context.MODE_PRIVATE)

    val enabled: Boolean get() = hub.enabled

    /** This box, to the hub: a random id made once, kept for good (its folder in diagnostics/). */
    val boxId: String
        get() = prefs.getString(KEY_BOX_ID, null)
            ?: UUID.randomUUID().toString().also { id -> prefs.edit { putString(KEY_BOX_ID, id) } }

    val boxName = "${Build.MANUFACTURER} ${Build.MODEL}$nameSuffix"

    suspend fun upload() = withContext(Dispatchers.IO) {
        if (!enabled) return@withContext
        try {
            val sentThrough = storedSentThrough()
            val lines = EventLog.linesSince(sentThrough)
            if (lines.isEmpty()) return@withContext
            val body = gzip(lines.joinToString("\n", postfix = "\n") { it.second })
            val request = Request.Builder()
                .url(hub.url(http) + "/diagnostics")
                .header("X-Box-Id", boxId)
                .header("X-Box-Name", boxName)
                .header("X-App-Version", appVersion)
                .header("Content-Encoding", "gzip")
                .post(body.toRequestBody("text/plain".toMediaType()))
                .build()
            http.newCall(request).execute().use { response ->
                // Success isn't logged: it would add a line to every upload, forever.
                if (response.isSuccessful) {
                    prefs.edit { putString(KEY_SENT_THROUGH, lines.last().first.toString()) }
                } else {
                    EventLog.event("diagnostics_upload_failed", "code" to response.code)
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            // The hub wasn't reachable (or the answer broke off): the same lines go next time.
            failed(e)
        } catch (e: IllegalArgumentException) {
            // The hub's address isn't one, or a request it won't make: a setting, worth seeing in the log.
            failed(e)
        } catch (e: ExecutionException) {
            // Reading the log runs on the log writer's thread; what went wrong there arrives wrapped.
            failed(e)
        } catch (e: InterruptedException) {
            failed(e)
        }
    }

    /** An upload that didn't happen: logged, and the lines it couldn't send wait for the next one. */
    private fun failed(error: Throwable) = EventLog.error("diagnostics_upload_failed", error)

    /**
     * The time the last upload reached, as this app stored it. Only this app writes it, so one it
     * can't read is logged and everything goes again, rather than every upload failing from then on.
     */
    private fun storedSentThrough(): Instant? {
        val stored = prefs.getString(KEY_SENT_THROUGH, null) ?: return null
        return try {
            Instant.parse(stored)
        } catch (e: DateTimeParseException) {
            EventLog.error("diagnostics_sent_time_unreadable", e)
            null
        }
    }

    private fun gzip(text: String): ByteArray =
        ByteArrayOutputStream().also { out -> GZIPOutputStream(out).use { it.write(text.toByteArray()) } }.toByteArray()

    private companion object {
        const val KEY_BOX_ID = "box_id"
        const val KEY_SENT_THROUGH = "sent_through"
    }
}
