package app.tv.repository

/** What the app lists, in its built-in order: the sidebar's headings. */
enum class ListPart(val title: String) {
    LIVE_TV("Live TV"),
    SPORTS("Sports"),
    ON_DEMAND("On Demand"),
    ;

    val key get() = "part:$name"
}

/** The part a section of channels is in. */
val SectionKind.listPart get() = if (isSports) ListPart.SPORTS else ListPart.LIVE_TV

/** A section's lasting name, for its place in the order: its kind, or a show's own name. */
fun sectionKey(kind: SectionKind, title: String) = when (kind) {
    SectionKind.SHOW_FEEDS -> "show:$title"
    SectionKind.CUSTOM, SectionKind.CUSTOM_SPORTS -> "custom:$title"
    else -> kind.name
}

/** Something Arrange sections moves amongst its neighbours, and what's [inside] it: a part, a section, a row of posters. */
data class Arranged(val key: String, val title: String, val inside: List<Arranged> = emptyList()) {
    /** Its key and all those inside it, top to bottom. */
    fun keys(): List<String> = listOf(key) + inside.flatMap { it.keys() }
}

/** The order chosen on this device, of everything in Arrange sections: one list of [keys], whatever each is inside. */
data class SectionOrder(val keys: List<String> = emptyList()) {
    private val places = keys.withIndex().associate { it.value to it.index }

    operator fun get(key: String): Int? = places[key]

    /** [items] as chosen; any not placed yet (a new row) after those, as they came. */
    fun <T> sort(items: List<T>, key: (T) -> String): List<T> = items.sortedBy { places[key(it)] ?: Int.MAX_VALUE }

    fun parts(): List<ListPart> = sort(ListPart.entries) { it.key }

    /** With [arranged] in their new order. What isn't there today (an empty section, a row the hub doesn't give) keeps its place. */
    fun with(arranged: List<String>): SectionOrder {
        val moved = arranged.toSet()
        val next = arranged.iterator()
        return SectionOrder(keys.map { if (it in moved) next.next() else it } + next.asSequence())
    }
}

/** Television's one built-in section: every television channel (the rest are the person's own categories). */
const val TELEVISION_ALL = "All"
