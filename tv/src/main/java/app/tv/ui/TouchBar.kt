package app.tv.ui

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.unit.dp
import app.hub.ui.Rail
import app.hub.ui.RailAction
import app.hub.ui.RailItem
import app.hub.ui.TouchStyle
import app.tv.repository.ListPart
import app.tv.repository.Section
import app.tv.ui.ondemand.OnDemandPlace

/** Round the bar, the same for the guide and On Demand, so it stays put going from one to the other. */
internal val UprightBarPadding = PaddingValues(8.dp)
internal val SidewaysBarPadding = PaddingValues(start = 16.dp, top = 24.dp, end = HeaderEnd)

/** A chip on the bar and what tapping it does. */
private class Place(val item: RailItem, val onPick: () -> Unit)

/** A part of the app that isn't the one open: only its name on the switch. */
private fun elsewhere(name: String, onPick: () -> Unit) = Place(RailItem(name, name), onPick)

private val ON_DEMAND = ListPart.ON_DEMAND.title

/**
 * The guide's bar on a touch screen, in place of the sidebar (Oct 3): Settings and
 * Search (and Update when there is one), the switch between Live TV, Sports and On Demand (Dec 23),
 * and the open part's sections in a row that slides. Tapping one goes to it.
 */
@Composable
internal fun GuideTouchBar(
    parts: List<GuidePart>,
    part: GuidePart?,
    /** [part]'s own. */
    sections: List<Section>,
    current: Int,
    onPart: (GuidePart) -> Unit,
    onSettings: () -> Unit,
    onSearch: () -> Unit,
    onSection: (Int) -> Unit,
    /** Movies and shows. */
    onOnDemand: () -> Unit,
    /** A downloaded update's version: an Update button beside the others. */
    updateReady: String?,
    onUpdate: () -> Unit,
) {
    val places = parts.flatMap { of ->
        if (of == part && sections.isNotEmpty()) {
            sections.mapIndexed { i, it -> Place(RailItem(shortTitle(it), of.title, it.title)) { onSection(i) } }
        } else {
            listOf(elsewhere(of.title) { onPart(of) })
        }
    } + elsewhere(ON_DEMAND, onOnDemand)
    // The parts before the open one are a place each.
    TouchBar(places, parts.indexOf(part) + current, onSettings, onSearch, updateReady, onUpdate)
}

/** The same bar in On Demand (Dec 23), its sections Movies and Shows. */
@Composable
internal fun OnDemandTouchBar(
    parts: List<GuidePart>,
    onDemand: List<OnDemandPlace>,
    place: OnDemandPlace,
    onPlace: (OnDemandPlace) -> Unit,
    onSettings: () -> Unit,
    onSearch: () -> Unit,
    /** To the channels. */
    onPart: (GuidePart) -> Unit,
    updateReady: String?,
    onUpdate: () -> Unit,
) {
    val places = parts.map { elsewhere(it.title) { onPart(it) } } +
        onDemand.map { Place(RailItem(it.title, ON_DEMAND)) { onPlace(it) } }
    val current = parts.size + onDemand.indexOf(place)
    TouchBar(places, current, onSettings, onSearch, updateReady, onUpdate)
}

/** The kit's Rail drawn as TouchStyle.GROUPED_CHIPS, built to this design. */
@Composable
private fun TouchBar(
    places: List<Place>,
    current: Int,
    onSettings: () -> Unit,
    onSearch: () -> Unit,
    updateReady: String?,
    onUpdate: () -> Unit,
) {
    val actions = listOfNotNull(
        RailAction("Settings", "Settings", onSettings, icon = Icons.Filled.Settings),
        RailAction("Search", "Search", onSearch, icon = Icons.Filled.Search),
        updateReady?.let { RailAction("Update", "Update to $it", onUpdate, highlight = true) },
    )
    val focus = remember(places.size) { List(places.size) { FocusRequester() } }
    Rail(
        actions, places.map { it.item }, current, focus,
        onFocusAction = {}, onFocusItem = {}, onEnterItem = { places[it].onPick() },
        modifier = Modifier.fillMaxWidth().padding(bottom = 4.dp),
        touchStyle = TouchStyle.GROUPED_CHIPS,
    )
}
