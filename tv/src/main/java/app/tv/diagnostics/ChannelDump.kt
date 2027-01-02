package app.tv.diagnostics

import android.util.Log
import app.hub.diagnostics.EventLog
import app.tv.model.Channel
import java.io.File
import java.io.IOException
import kotlin.concurrent.thread

/**
 * Writes the last loaded channel list to channels.tsv next to the event log, so channel
 * naming can be studied off the box (e.g. to build sport/league grouping rules).
 * Stream URLs are left out on purpose: they contain the provider login.
 */
object ChannelDump {
    fun write(channels: List<Channel>) {
        val dir = EventLog.diagnosticsDir ?: return
        thread(name = "channel-dump", isDaemon = true) {
            try {
                File(dir, "channels.tsv").bufferedWriter().use { out ->
                    out.appendLine("id\tnumber\tgroup\tguide_id\tname\tlogo\tcountry")
                    for (c in channels) {
                        out.appendLine(
                            listOf(
                                c.id,
                                c.number ?: "",
                                c.group ?: "",
                                c.guideId ?: "",
                                c.name,
                                c.logoUrl ?: "",
                                c.country ?: "",
                            ).joinToString("\t") { it.toString().replace('\t', ' ') },
                        )
                    }
                }
            } catch (e: IOException) {
                Log.w(EventLog.tag, "channel_dump_failed error=${e.message}", e)
            }
        }
    }
}
