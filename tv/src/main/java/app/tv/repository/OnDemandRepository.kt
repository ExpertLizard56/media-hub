package app.tv.repository

import app.hub.diagnostics.EventLog
import app.tv.model.CatalogRow
import app.tv.model.OnDemandAccess
import app.tv.model.OnDemandRefused
import app.tv.model.Title
import app.tv.model.TitleDetails
import app.tv.model.Version
import app.tv.settings.SourceStore
import app.tv.source.ondemand.OnDemandSource
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.IOException

/**
 * Movies and shows, from the Media Hub. Every call throws an IOException with a message to show;
 * the hub's answers also say whether this device is let in ([access]).
 */
class OnDemandRepository(private val source: OnDemandSource, private val store: SourceStore) {
    private val _access = MutableStateFlow(if (store.onDemand) OnDemandAccess.ALLOWED else OnDemandAccess.UNKNOWN)

    /** As the hub last said; until it's asked, as it was the last time the app ran. */
    val access: StateFlow<OnDemandAccess> = _access.asStateFlow()

    suspend fun rows(): List<CatalogRow> = asking { source.rows() }.also { set(OnDemandAccess.ALLOWED) }

    /** [row]'s titles after the first [skip], and whether there are more. */
    suspend fun titles(row: CatalogRow, skip: Int): Pair<List<Title>, Boolean> = asking { source.titles(row, skip) }

    suspend fun search(words: String): List<Title> = asking { source.search(words) }

    suspend fun details(title: Title): TitleDetails = asking { source.details(title.id).filledFrom(title) }

    /** What [videoId] can be played from, best first. */
    suspend fun versions(videoId: String): List<Version> = asking { source.versions(videoId) }.also {
        EventLog.event("versions_found", "title" to videoId, "count" to it.size)
    }

    /** Tells the hub that the version at [url] really plays; nothing is shown if that fails. */
    suspend fun played(url: String) {
        try {
            source.played(url)
        } catch (e: IOException) {
            EventLog.error("on_demand_played_failed", e)
        }
    }

    private suspend fun <T> asking(ask: suspend () -> T): T = try {
        ask()
    } catch (e: OnDemandRefused) {
        set(e.access)
        throw e
    } catch (e: IOException) {
        EventLog.error("on_demand_failed", e)
        throw e
    }

    private fun set(access: OnDemandAccess) {
        if (_access.value != access) EventLog.event("on_demand_access", "is" to access.name)
        store.onDemand = access == OnDemandAccess.ALLOWED
        _access.value = access
    }

    /** What the row already knew wins where the page is missing it. */
    private fun TitleDetails.filledFrom(known: Title) = copy(
        title = title.copy(
            poster = known.poster ?: title.poster,
            background = known.background ?: title.background,
            description = title.description ?: known.description,
            genres = title.genres.ifEmpty { known.genres },
            rating = title.rating ?: known.rating,
            year = title.year ?: known.year,
        ),
    )
}
