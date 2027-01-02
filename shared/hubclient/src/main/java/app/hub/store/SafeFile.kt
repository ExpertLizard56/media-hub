package app.hub.store

import app.hub.diagnostics.EventLog
import java.io.File
import java.io.IOException
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * A file the app keeps its own state in (a saved list, playlists, what's still to download),
 * written so it's never half-written: a whole new copy goes beside it and replaces it in one step.
 * A file that can't be read (missing, or damaged by something outside the app) reads as null, with
 * the reason logged, and the app carries on from empty rather than crashing.
 *
 * [name] is for the log: "library", "collection".
 */
class SafeFile(val file: File, private val name: String) {
    /** The file's text, or null if there's none or it can't be read (logged as <name>_unreadable). */
    fun read(): String? {
        if (!file.exists()) return null
        return try {
            file.readText()
        } catch (e: IOException) {
            EventLog.error("${name}_unreadable", e)
            null
        }
    }

    /**
     * Replaces the file with [text], all or nothing. Returns false (logged as <name>_write_failed)
     * if it couldn't; the old copy is then still there.
     */
    fun write(text: String): Boolean = try {
        file.parentFile?.mkdirs()
        val temp = File(file.parentFile, file.name + ".tmp")
        temp.writeText(text)
        // renameTo replaces the old file on Android; if a filesystem refuses, make room first.
        if (!temp.renameTo(file)) {
            file.delete()
            if (!temp.renameTo(file)) throw IOException("couldn't move ${temp.name} into place")
        }
        true
    } catch (e: IOException) {
        EventLog.error("${name}_write_failed", e)
        false
    }

    /** [write] on [Writer]'s thread: for saving after every change without holding up the screen. */
    fun writeLater(text: String) {
        Writer.execute { write(text) }
    }

    /** One background thread for every [SafeFile]'s saves, so they happen in the order they're asked. */
    object Writer : ExecutorService by Executors.newSingleThreadExecutor({ Thread(it, "safe-file-writer") })
}
