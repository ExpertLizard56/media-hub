package app.tv.ui

import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.unit.dp
import app.hub.ui.Rail
import app.hub.ui.RailAction
import app.hub.ui.RailItem
import app.tv.repository.ListPart
import app.tv.repository.Section
import app.tv.repository.SectionKind
import app.tv.repository.listPart
import app.tv.ui.ondemand.OnDemandPlace

/** What the sidebar goes to. */
internal sealed interface SidebarPlace {
    /** Section [index] of the guide. */
    data class Channels(val index: Int, val section: Section) : SidebarPlace

    /** One of On Demand's. */
    data class Titles(val place: OnDemandPlace) : SidebarPlace
}

/** The guide's [sections], with [onDemand]'s places where that part goes amongst theirs; [parts] is their order. */
internal fun sidebarPlaces(sections: List<Section>, onDemand: List<OnDemandPlace>, parts: List<ListPart>): List<SidebarPlace> {
    val channels = sections.mapIndexed { i, section -> SidebarPlace.Channels(i, section) }
    val after = parts.dropWhile { it != ListPart.ON_DEMAND }
    val (below, above) = channels.partition { it.section.kind.listPart in after }
    return above + onDemand.map(SidebarPlace::Titles) + below
}

/**
 * The list's sections down the left: the kit's [Rail] (app.hub.ui), with Settings and Search at
 * its top. Moving through the sections jumps the list to each one's first channel, so getting from
 * Sports Networks to Upcoming Events is a few presses instead of a long scroll; Right or Select
 * goes into the list. Live TV, Sports and On Demand each sit under their own heading (Oct 3),
 * and the names are short, one width (Oct 3): the info box above the guide gives them whole.
 */
@Composable
internal fun SectionSidebar(
    actions: List<RailAction>,
    places: List<SidebarPlace>,
    /** The section the list's focused channel is in, or On Demand's open place. */
    current: Int,
    focusRequesters: List<FocusRequester>,
    onFocusAction: (RailAction) -> Unit,
    onFocusItem: (Int) -> Unit,
    onEnterItem: (Int) -> Unit,
) {
    val items = remember(places) {
        places.map {
            when (it) {
                is SidebarPlace.Channels ->
                    RailItem(shortTitle(it.section), it.section.kind.part.title.uppercase(), "${it.section.title}, ${it.section.size}")

                is SidebarPlace.Titles -> {
                    val part = ListPart.ON_DEMAND.title
                    RailItem(it.place.title, part.uppercase(), "$part, ${it.place.title}")
                }
            }
        }
    }
    Rail(
        actions,
        items,
        current,
        focusRequesters,
        onFocusAction,
        onFocusItem,
        onEnterItem,
        Modifier.width(SidebarWidth).fillMaxHeight(),
    )
}

internal val SidebarWidth = 150.dp

/** Sidebar names: the sports sections drop "Sports" and "Events" (the info box gives them whole). */
internal fun shortTitle(section: Section) = when (section.kind) {
    SectionKind.SPORTS_NETWORKS -> "Networks"
    SectionKind.LIVE_EVENTS -> "Live"
    SectionKind.UPCOMING_EVENTS -> "Upcoming"
    SectionKind.EVENT_FEEDS -> "Feeds"
    else -> section.title
}
