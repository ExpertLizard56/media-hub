package app.tv.repository

import app.tv.model.Channel

/**
 * Channel numbers as they're dialled: a channel keeps the number its provider gives it, a channel
 * off the antenna keeps its broadcast number (3.1, 11.1), and a number typed or spoken finds the
 * channel it names ([byNumber]).
 *
 * A station on both stays two rows — the provider's copy numbered 3, then the antenna's 3.1 and 3.2
 * ([listOrder]) — and a typed "3" goes to the channel numbered 3, "3.1" to the antenna's ([byNumber]).
 */
object ChannelNumbering {
    /**
     * Channels off the air: the antenna through the hub and a directly added HDHomeRun share this
     * source id ([app.tv.source.antenna.AntennaParser.SOURCE_ID]), so one test covers both.
     */
    const val ANTENNA = "antenna"

    /**
     * The channel a typed or spoken number means: "3.1" the station shown as 3.1, "3" the channel
     * numbered 3 (its sub-numbered neighbours, an antenna's 3.1 and 3.2, sort after it), "149" a
     * channel numbered 149. null when nothing matches.
     */
    fun byNumber(channels: List<Channel>, query: String): Channel? {
        val asked = query.trim()
        if (asked.isEmpty()) return null
        channels.firstOrNull { it.numberLabel == asked }?.let { return it }
        val number = asked.toIntOrNull() ?: return null
        return channels.sortedWith(listOrder).firstOrNull { it.number == number }
    }
}

/**
 * The list's order, and so the order Channel Up and Down walks: by number, a broadcast number's
 * sub-number after the channel holding that whole number (so the antenna's 3.1 and 3.2 follow a
 * channel numbered 3), then by name.
 */
internal val listOrder: Comparator<Channel> =
    compareBy<Channel, Int?>(nullsLast()) { it.number }.thenBy { it.minorNumber }.thenBy { it.name }
