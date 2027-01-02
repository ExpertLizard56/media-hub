package app.tv.repository

/**
 * Which channels a box shows. A channel belongs to one or more groups — its provider category
 * ("cat:…") and, for sports, a league ("league:…"). It shows when any of its groups is switched
 * on, unless switched off individually; and a channel in no switched-on group can be switched on
 * individually. New channels in a switched-on group appear by default; new groups stay hidden.
 *
 * There were country switches on top of this (flags in Lineup); they were dropped (Oct 3): the
 * provider's country marks were too patchy to rely on (Indian channels carry none), so the ticks
 * alone decide.
 */
data class ChannelSelection(
    /** Group keys switched on. null = never curated, so everything shows. */
    val visibleGroups: Set<String>?,
    /** Channel ids switched off although one of their groups is on. */
    val hiddenChannels: Set<String> = emptySet(),
    /** Channel ids switched on although none of their groups is on. */
    val shownChannels: Set<String> = emptySet(),
) {
    /** A channel as the selection sees it: its id and the keys of the groups it belongs to. */
    data class Member(val id: String, val groups: List<String>)

    fun isVisible(member: Member): Boolean =
        if (groupOn(member, visibleGroups)) member.id !in hiddenChannels else member.id in shownChannels

    /**
     * All on / all off for one group. Afterwards every member is on (or off) — including
     * members that are also in another group, which get a per-channel exception.
     * [defaultGroups] is what counts as "on" when the box was never curated.
     */
    fun withGroup(key: String, visible: Boolean, members: List<Member>, defaultGroups: Set<String>): ChannelSelection {
        val base = visibleGroups ?: defaultGroups
        val groups = if (visible) base + key else base - key
        val ids = members.mapTo(HashSet()) { it.id }
        val hidden = (hiddenChannels - ids).toMutableSet()
        if (!visible) members.filter { groupOn(it, groups) }.mapTo(hidden) { it.id }
        return copy(visibleGroups = groups, hiddenChannels = hidden, shownChannels = shownChannels - ids)
    }

    fun withChannel(member: Member, visible: Boolean): ChannelSelection = if (groupOn(member, visibleGroups)) {
        copy(hiddenChannels = if (visible) hiddenChannels - member.id else hiddenChannels + member.id)
    } else {
        copy(shownChannels = if (visible) shownChannels + member.id else shownChannels - member.id)
    }

    private fun groupOn(member: Member, groups: Set<String>?) = groups == null || member.groups.any { it in groups }
}
