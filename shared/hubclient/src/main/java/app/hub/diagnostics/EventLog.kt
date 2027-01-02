package app.hub.diagnostics

import android.content.Context
import android.util.Log
import java.io.File
import java.io.IOException
import java.time.Instant
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Structured event log. Every event goes to logcat under [tag] and to a rotating file,
 * so devices nobody is sitting at can still be diagnosed; the TV app also sends the file to
 * the hub (its DiagnosticsUploader, through [linesSince]).
 *
 * Files live in the app's external files dir, which adb can read even on release builds:
 *   adb logcat -s TV          (Music for the Music app)
 *   adb pull /sdcard/Android/data/app.tv/files/logs
 */
object EventLog {
    /** The logcat tag: the app's own ("TV", "Music"), set by [init]. */
    @Volatile var tag = "Hub"
        private set
    private const val MAX_FILE_BYTES = 512 * 1024
    private const val KEPT_FILES = 3

    private val writer = Executors.newSingleThreadExecutor()

    @Volatile private var dir: File? = null

    /** Where diagnostic files go; readable over adb. Null until [init]. */
    val diagnosticsDir: File? get() = dir

    fun init(context: Context, tag: String) {
        this.tag = tag
        // Falls back to private storage if external storage is unavailable.
        val base = context.getExternalFilesDir(null) ?: context.filesDir
        dir = File(base, "logs").apply { mkdirs() }
        event("app_start")
    }

    fun event(name: String, vararg fields: Pair<String, Any?>) {
        val line = format(name, fields.toList())
        Log.i(tag, line)
        append(line)
    }

    /** Like [event], but written before returning: for a crash, when the process is about to go. */
    fun eventNow(name: String, vararg fields: Pair<String, Any?>) {
        val line = format(name, fields.toList())
        Log.e(tag, line)
        val logDir = dir ?: return
        runCatching { writer.submit { write(logDir, "${Instant.now()} $line\n") }.get(2, TimeUnit.SECONDS) }
    }

    fun error(name: String, error: Throwable, vararg fields: Pair<String, Any?>) {
        val details = listOfNotNull(
            "error" to "${error::class.simpleName}: ${error.message}",
            error.cause?.let { "cause" to "${it::class.simpleName}: ${it.message}" },
        )
        val line = format(name, fields.toList() + details)
        Log.e(tag, line, error)
        append(line)
    }

    private fun format(name: String, fields: List<Pair<String, Any?>>): String = buildString {
        append(name)
        for ((key, value) in fields) {
            append(' ').append(key).append('=')
            val text = value?.toString() ?: "null"
            if (text.any { it.isWhitespace() || it == '"' }) {
                append('"').append(text.replace("\"", "\\\"")).append('"')
            } else {
                append(text)
            }
        }
    }

    private fun append(line: String) {
        val logDir = dir ?: return
        val stamped = "${Instant.now()} $line\n"
        writer.execute { write(logDir, stamped) }
    }

    /** On the writer's thread. */
    private fun write(logDir: File, stamped: String) {
        try {
            val current = File(logDir, "events.log")
            if (current.length() > MAX_FILE_BYTES) rotate(logDir)
            current.appendText(stamped)
        } catch (e: IOException) {
            // Can't write the file log; logcat still has the event, so say why here.
            Log.w(tag, "event_log_write_failed error=${e.message}", e)
        }
    }

    /**
     * Log lines written after [after] (all of them if null), oldest first, with their times: what a
     * box hasn't sent to the hub yet (the TV app's DiagnosticsUploader). Read on the writer's thread, so never
     * mid-write or mid-rotation.
     */
    fun linesSince(after: Instant?): List<Pair<Instant, String>> {
        val logDir = dir ?: return emptyList()
        return writer.submit<List<Pair<Instant, String>>> {
            val files = (KEPT_FILES - 1 downTo 1).map { File(logDir, "events.$it.log") } + File(logDir, "events.log")
            files.filter { it.exists() }.flatMap { file ->
                file.readLines().mapNotNull { line ->
                    val time = runCatching {
                        Instant.parse(
                            line.substringBefore(' '),
                        )
                    }.getOrNull() ?: return@mapNotNull null
                    (time to line).takeIf { after == null || time.isAfter(after) }
                }
            }
        }.get()
    }

    private fun rotate(logDir: File) {
        for (i in KEPT_FILES - 1 downTo 1) {
            val from = if (i == 1) File(logDir, "events.log") else File(logDir, "events.${i - 1}.log")
            val to = File(logDir, "events.$i.log")
            if (from.exists()) {
                to.delete()
                from.renameTo(to)
            }
        }
    }
}
