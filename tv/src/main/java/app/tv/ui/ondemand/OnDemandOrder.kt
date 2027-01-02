package app.tv.ui.ondemand

import app.tv.model.CatalogRow
import app.tv.model.TitleKind
import app.tv.repository.Arranged
import app.tv.repository.ListPart

/** My List's rows. */
enum class MyListRow(val title: String, val kind: TitleKind?) {
    WATCHING("Continue Watching", null),
    MOVIES("Movies", TitleKind.MOVIE),
    SHOWS("Shows", TitleKind.SERIES),
    ;

    val key get() = "mylist:$name"
}

private val OnDemandPlace.key get() = "ondemand:$name"
private val CatalogRow.orderKey get() = "row:$key"

/** The places, as arranged on this device (Settings, Arrange sections). */
val OnDemandState.places: List<OnDemandPlace> get() = order.sort(OnDemandPlace.entries) { it.key }

val OnDemandState.myListRows: List<MyListRow> get() = order.sort(MyListRow.entries) { it.key }

/** The rows of [kind], as arranged; null until they're loaded. */
fun OnDemandState.rowsOf(kind: TitleKind?): List<CatalogRow>? = rows?.let { all -> order.sort(all.filter { it.kind == kind }) { it.orderKey } }

/** All of On Demand, for Arrange sections: its places, and each one's rows in it. */
fun OnDemandState.arranged() = Arranged(
    ListPart.ON_DEMAND.key,
    ListPart.ON_DEMAND.title,
    places.map { place ->
        val rows = when (place) {
            OnDemandPlace.MY_LIST -> myListRows.map { Arranged(it.key, it.title) }
            else -> rowsOf(place.kind).orEmpty().map { Arranged(it.orderKey, it.name) }
        }
        Arranged(place.key, place.title, rows)
    },
)
