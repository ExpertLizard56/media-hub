package app.tv.ui

import app.tv.repository.ListPart
import app.tv.repository.Section
import app.tv.repository.SectionKind

/**
 * The guide's two parts. A touch screen shows one at a time, picked on the bar's switch beside On
 * Demand (Dec 23); a TV lists both under headings in the sidebar.
 */
enum class GuidePart(val list: ListPart) {
    LIVE_TV(ListPart.LIVE_TV),
    SPORTS(ListPart.SPORTS),
    ;

    val title get() = list.title
}

internal val SectionKind.part get() = if (isSports) GuidePart.SPORTS else GuidePart.LIVE_TV

/** The parts there are channels for, in the switch's order; Live TV while there are none at all. */
internal fun List<Section>.parts(): List<GuidePart> =
    GuidePart.entries.filter { part -> any { it.kind.part == part } }.ifEmpty { listOf(GuidePart.LIVE_TV) }

/** The part row [index] of the whole guide is in. */
internal fun List<Section>.partAt(index: Int): GuidePart? = firstOrNull { index >= it.start && index < it.end }?.kind?.part

/** What the guide lists: [rows] and [sections] counted from [start] in the whole one. [part] is null when that's all of it. */
internal class GuideShown(
    val part: GuidePart?,
    val rows: List<ChannelRow>,
    val sections: List<Section>,
    val start: Int,
) {
    /** Where row [index] of the whole guide is in this; -1 if it isn't. */
    fun indexOf(index: Int): Int = if (index - start in rows.indices) index - start else -1
}

/** Only [part] of the guide (or the other, if there's nothing in it): its sections are always next to each other. */
internal fun guideShown(rows: List<ChannelRow>, sections: List<Section>, part: GuidePart): GuideShown {
    val parts = sections.parts()
    val shown = if (part in parts) part else parts.first()
    val its = sections.filter { it.kind.part == shown }
    val start = its.firstOrNull()?.start ?: 0
    val end = its.lastOrNull()?.end ?: 0
    return GuideShown(shown, rows.subList(start, end), its.map { it.copy(start = it.start - start) }, start)
}
