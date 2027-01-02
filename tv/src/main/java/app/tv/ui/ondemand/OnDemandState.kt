package app.tv.ui.ondemand

import app.tv.model.CatalogRow
import app.tv.model.Episode
import app.tv.model.OnDemandAccess
import app.tv.model.Title
import app.tv.model.TitleDetails
import app.tv.model.TitleKind
import app.tv.model.Version
import app.tv.repository.SectionOrder
import app.tv.ui.GuidePart

/** On Demand's screens; [OnDemandState.pages] is how they were gone through. */
enum class OnDemandPage { HOME, SEARCH, TITLE, WATCHING }

/** What the sidebar, and a phone's touch bar, list under On Demand: each is a home page of its own. */
enum class OnDemandPlace(val title: String, val description: String, val kind: TitleKind?) {
    MY_LIST("My List", "What you're part way through, and what you've added", null),
    MOVIES("Movies", "Movies to watch any time", TitleKind.MOVIE),
    SHOWS("Shows", "Shows to watch any time", TitleKind.SERIES),
}

data class OnDemandState(
    /** The page showing last, the ones Back returns to before it; empty while On Demand is closed. */
    val pages: List<OnDemandPage> = emptyList(),
    val place: OnDemandPlace = OnDemandPlace.MOVIES,
    /** Every row, movies' and shows', in the hub's order; null until they're loaded. */
    val rows: List<CatalogRow>? = null,
    /** What went wrong loading the rows, if anything. */
    val rowProblem: String? = null,
    val title: TitlePage? = null,
    val watching: Watching? = null,
    /** The versions list, while it's open. */
    val versions: VersionList? = null,
    val search: Search = Search(),
    /** What's arranged in it on this device (OnDemandOrder.kt). */
    val order: SectionOrder = SectionOrder(),
) {
    val page: OnDemandPage? get() = pages.lastOrNull()

    /** The title that's open came from search, which Back returns to. */
    val titleFromSearch: Boolean get() = OnDemandPage.TITLE in pages && search.opened == title?.details?.title?.id

    /** The place the sidebar marks: a title from search belongs to its own kind's, wherever search was opened. */
    val placeMarked: OnDemandPlace
        get() = title?.details?.title?.kind?.takeIf { titleFromSearch }
            ?.let { kind -> OnDemandPlace.entries.first { it.kind == kind } } ?: place
}

/** What a row has so far. */
data class RowContent(
    val titles: List<Title> = emptyList(),
    val loading: Boolean = false,
    /** There may be more after these. */
    val more: Boolean = true,
    val problem: String? = null,
)

/** The movie or show opened. [details] has only what its poster knew until its page has [loaded]. */
data class TitlePage(val details: TitleDetails, val loaded: Boolean = false, val problem: String? = null)

/** What's playing, or about to: [version] is null while they're being looked for, or if there are none ([problem]). */
data class Watching(
    val title: Title,
    val episode: Episode?,
    val version: Version? = null,
    val problem: String? = null,
) {
    val videoId: String get() = episode?.id ?: title.id
}

/** What a movie or [episode] can be played from; null [versions] while they're being looked for. */
data class VersionList(val episode: Episode?, val versions: List<Version>? = null, val problem: String? = null)

/** Search's words, the guide's too, and what On Demand found for them. */
data class Search(
    val words: String = "",
    val titles: List<Title> = emptyList(),
    val searching: Boolean = false,
    val problem: String? = null,
    /** Show all, on whichever half is kept short. */
    val all: Boolean = false,
    /** The id of the title opened from here, so Back lands on it. */
    val opened: String? = null,
)

/** What the guide opens on, when On Demand closes to it for something. */
sealed interface GuideStart {
    data object Settings : GuideStart

    /** One of its parts, picked on the touch bar; with search still open if it was. */
    data class Part(val part: GuidePart, val searching: Boolean) : GuideStart

    /** Search, still on [Search.words]. */
    data object Search : GuideStart

    /** The row to land on, by its key. */
    data class Channel(val key: String) : GuideStart
}

/** What Settings, Media Hub says of it; null while it isn't known. */
val OnDemandAccess.note: String?
    get() = when (this) {
        OnDemandAccess.UNKNOWN, OnDemandAccess.NO_HUB -> null
        OnDemandAccess.ALLOWED -> "On Demand: on"
        OnDemandAccess.NOT_ALLOWED -> "On Demand: not allowed for this device. It's turned on for each device on the hub's own page."
        OnDemandAccess.NOT_SET_UP -> "On Demand: not set up on this hub"
    }
