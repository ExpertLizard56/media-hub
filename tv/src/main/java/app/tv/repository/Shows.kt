package app.tv.repository

import app.tv.model.Channel

/**
 * Shows split out of their provider category, by name: each gets a subcategory under its
 * category on the Categories screen (one check mark for all its feeds) and its own section in
 * the channel list. Deliberately a hand-kept list — a general "bundle of feeds" rule matched
 * too much (Sep 27).
 */
object Shows {
    val NAMES = listOf("Big Brother")

    /** The show [channel] is a feed of: its name is the show's name, alone or followed by more words. */
    fun showOf(channel: Channel): String? = NAMES.firstOrNull { show ->
        channel.name.startsWith(show, ignoreCase = true) &&
            channel.name.getOrNull(show.length)?.isLetterOrDigit() != true
    }
}
