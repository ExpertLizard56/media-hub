package app.tv.repository

import android.os.SystemClock
import app.hub.diagnostics.EventLog
import app.tv.diagnostics.ChannelDump
import app.tv.model.Channel
import app.tv.model.ContentSource
import app.tv.model.Programme
import app.tv.repository.ChannelSelection.Member
import app.tv.settings.ChannelEditsStore
import app.tv.settings.ChannelSelectionStore
import app.tv.settings.CustomCategoriesStore
import app.tv.settings.CustomCategory
import app.tv.settings.FavoritesStore
import app.tv.settings.SectionOrderStore
import app.tv.source.xtream.XtreamException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException
import java.time.DateTimeException
import java.time.Instant
import java.time.ZonedDateTime

/**
 * The only thing the UI talks to for channels. Merge, numbering and filtering live here.
 * Sources are supplied fresh on each load because they depend on the saved login.
 *
 * Everything the sources return is kept; the selection only decides what is shown.
 * Hidden channels still matter: a channel switched off keeps its id and its guide, so it comes back
 * as it was when it's ticked again.
 */
class ChannelRepository(
    private val sources: () -> List<ContentSource>,
    private val store: ChannelSelectionStore,
    private val favoritesStore: FavoritesStore,
    private val editsStore: ChannelEditsStore,
    /** This box's own numbers file, read after each load ([ChannelNumbersFile]). */
    private val numbersFile: ChannelNumbersFile,

    private val listingCache: ListingCache,
    /** Each source's channels as last loaded, for when it fails to answer. */
    private val sourceCache: SourceCache,
    private val sectionOrderStore: SectionOrderStore,
    private val customCategoriesStore: CustomCategoriesStore,
) {
    /** A fresh list has come from the provider since the app started (not just the cached one). */
    @Volatile var isLoaded = false
        private set

    /** The guide's listings, by channel: what's on, what's next, and when to ask a source again. */
    private val guides = ChannelGuides(sources)

    /** The list as last shown, with its guide, to show at once while the provider is asked. */
    fun cachedListing(): Listing? {
        val snapshot = listingCache.load() ?: return null
        snapshot.guide.forEach { (id, programmes) -> guides.cached(id, programmes) }
        EventLog.event(
            "listing_cache_shown",
            "channels" to snapshot.listing.channels.size,
            "guides" to snapshot.guide.size,
        )
        return snapshot.listing
    }

    fun saveCache(listing: Listing) {
        // Guides nearly all missing (the internet dropped, Sep 28): keep the last good save rather
        // than open next time on rows of "No guide info".
        val withGuide = listing.channels.distinctBy { it.id }.count { programmes(it).isNotEmpty() }
        if (withGuide * 10 < listing.channels.size) return
        listingCache.save(listing, ::programmes)
    }

    data class LoadResult(
        /** Channels to show, after the selection, in list order. */
        val listing: Listing,
        /** Sources that failed, with a message fit to show on screen. */
        val failures: Map<String, String>,
        /** Of those, the ones with no saved channels to stand in (a new device's first load, Oct 1): id to name on screen. */
        val missing: Map<String, String> = emptyMap(),
    )

    /**
     * The channel list as shown and zapped through, as runs of [SectionKind]: sports, entertainment
     * and news networks (by number), events already on, events not started yet (soonest first),
     * then event feeds — channels that only carry something during events ([EventFeeds]).
     * Empty runs are left out.
     */
    data class Listing(val channels: List<Channel>, val sections: List<Section>) {
        /** The always-on networks, whose guide says what they're showing. */
        val networks: List<Channel> get() = sections.filter { it.kind.isNetwork }.flatMap {
            channels.subList(
                it.start,
                it.end,
            )
        }.distinctBy { it.id }
    }

    enum class GroupKind { SPORTS, LEAGUE, SHOW, CATEGORY }

    /**
     * A provider category, a sports league, a show or all of sports, as listed on the Categories
     * screen. [parent]: the group it's listed under (a league under Sports, a show under its category).
     */
    data class Group(
        val key: String,
        val name: String,
        val kind: GroupKind,
        val channelCount: Int,
        /** Members shown. */
        val visibleCount: Int,
        val parent: String? = null,
        /** How far it's indented: 0 top level, 1 under Sports or a category, 2 a show under a sports category. */
        val depth: Int = if (parent == null) 0 else 1,
    )

    /** A channel on a selection screen: whether it's ticked, and its event timing if it's an event slot. */
    data class ChannelChoice(val channel: Channel, val visible: Boolean, val event: EventSchedule.Event)

    private class Entry(val channel: Channel, val member: Member)

    @Volatile private var entries: List<Entry> = emptyList()

    /** Categories that are mostly event slots, from the last load; see [EventFeeds]. */
    @Volatile private var eventCategories: Set<String> = emptySet()

    /** Local-station categories ([Locals]); their channels list under Locals. */
    @Volatile private var localCategories: Set<String> = emptySet()

    /** Provider categories that are mostly sports; listed under Sports on the Categories screen. */
    @Volatile private var sportsCategories: Set<String> = emptySet()

    /** Favourites in the order they're listed; new ones go to the end. */
    @Volatile private var favoriteOrder: List<String> = favoritesStore.load()

    @Volatile private var favoriteIds: Set<String> = favoriteOrder.toSet()

    fun isFavorite(channel: Channel) = channel.id in favoriteIds

    fun setFavorite(channel: Channel, favorite: Boolean) {
        saveFavorites(if (favorite) favoriteOrder - channel.id + channel.id else favoriteOrder - channel.id)
        EventLog.event(
            "favorite_changed",
            "channel" to channel.id,
            "favorite" to favorite,
            "count" to favoriteOrder.size,
        )
    }

    /** Reorder: two favourites trade places in Favorites. Channel numbers don't change. */
    fun swapFavorites(a: Channel, b: Channel) {
        val order = favoriteOrder.toMutableList()
        val i = order.indexOf(a.id)
        val j = order.indexOf(b.id)
        if (i < 0 || j < 0) return
        order[i] = b.id
        order[j] = a.id
        saveFavorites(order)
    }

    /** Categories made on this device: each one's name and channel ids, in order. */
    @Volatile private var customCategories: List<CustomCategory> = customCategoriesStore.load()

    fun customCategories(): List<CustomCategory> = customCategories

    /** False if there's one by that name already. [sports]: listed under Sports, else Television. */
    fun createCategory(name: String, sports: Boolean): Boolean {
        if (customCategories.any { it.name.equals(name, ignoreCase = true) }) return false
        saveCategories(customCategories + CustomCategory(name, emptyList(), sports))
        EventLog.event("category_created", "count" to customCategories.size)
        return true
    }

    fun deleteCategory(name: String) = saveCategories(customCategories.filter { it.name != name })

    fun setInCategory(name: String, channel: Channel, inIt: Boolean) = saveCategories(
        customCategories.map { c ->
            if (c.name != name) c else c.copy(ids = if (inIt) c.ids - channel.id + channel.id else c.ids - channel.id)
        },
    )

    /** Reorder in a category made on this device: two channels trade places. */
    fun swapInCategory(name: String, a: Channel, b: Channel) = saveCategories(
        customCategories.map { c ->
            if (c.name != name) return@map c
            val order = c.ids.toMutableList()
            val i = order.indexOf(a.id)
            val j = order.indexOf(b.id)
            if (i >= 0 && j >= 0) {
                order[i] = b.id
                order[j] = a.id
            }
            c.copy(ids = order)
        },
    )

    private fun saveCategories(categories: List<CustomCategory>) {
        customCategories = categories
        customCategoriesStore.save(categories)
    }

    private fun saveFavorites(order: List<String>) {
        favoriteOrder = order
        favoriteIds = order.toSet()
        favoritesStore.save(order)
    }

    /**
     * Channel numbers and names set on this box. The list is sorted by number, so a channel's
     * number is also its place: Reorder swaps numbers with a neighbour, and giving a channel a
     * number another channel has swaps the two (Sep 27).
     */
    @Volatile private var edits: ChannelEditsStore.Edits = editsStore.load()

    /** Channels as the provider sent them; [entries] is these with [edits] applied. */
    @Volatile private var baseEntries: List<Entry> = emptyList()

    /**
     * [channel] now has [number]; returns the channel that had it and took [channel]'s old number, if
     * any. Broadcast numbers (3.1) are the station's own: those channels aren't renumbered, and
     * don't swap.
     */
    fun setNumber(channel: Channel, number: Int): Channel? {
        val current = entries.firstOrNull { it.channel.id == channel.id }?.channel ?: return null
        if (current.number == number || current.numberLabel != null) return null
        val other = entries.firstOrNull {
            it.channel.id != channel.id && it.channel.number == number &&
                it.channel.numberLabel == null
        }?.channel
        val numbers = edits.numbers.toMutableMap()
        numbers[channel.id] = number
        if (other != null && current.number != null) numbers[other.id] = current.number
        saveEdits(edits.copy(numbers = numbers))
        EventLog.event("channel_number_set", "channel" to channel.id, "number" to number, "swapped_with" to other?.id)
        return other?.takeIf { current.number != null }?.copy(number = current.number)
    }

    /** Reorder: [a] and [b] trade numbers, and so places in the list. */
    fun swapNumbers(a: Channel, b: Channel) {
        if (a.numberLabel != null || b.numberLabel != null) return
        val na = a.number ?: return
        val nb = b.number ?: return
        saveEdits(edits.copy(numbers = edits.numbers + (a.id to nb) + (b.id to na)))
        EventLog.event("channels_swapped", "a" to a.id, "b" to b.id)
    }

    /** [name] shown for [channel]; null or blank goes back to the provider's name. */
    fun setName(channel: Channel, name: String?) {
        val clean = name?.trim()?.takeIf { it.isNotEmpty() }
        saveEdits(
            edits.copy(names = if (clean == null) edits.names - channel.id else edits.names + (channel.id to clean)),
        )
        EventLog.event("channel_renamed", "channel" to channel.id, "custom" to (clean != null))
    }

    private fun saveEdits(new: ChannelEditsStore.Edits) {
        edits = pruned(new)
        editsStore.save(edits)
        entries = withEdits(baseEntries)
    }

    /**
     * Drops numbers that are just the provider's own: kept, they would pin a channel to that number
     * if the provider later renumbered it (a channel moved away and back ends up here).
     */
    private fun pruned(e: ChannelEditsStore.Edits): ChannelEditsStore.Edits {
        if (baseEntries.isEmpty()) return e
        val provider = baseEntries.associate { it.channel.id to it.channel.number }
        return e.copy(numbers = e.numbers.filter { (id, n) -> provider[id] != n })
    }

    /** [base] with this box's numbers and names, sorted by number then name (the list's order). */
    private fun withEdits(base: List<Entry>): List<Entry> {
        val numbers = edits.numbers
        val names = edits.names
        return base.map { e ->
            val number = numbers[e.channel.id]
            val name = names[e.channel.id]
            if (number == null && name == null) {
                e
            } else {
                Entry(e.channel.copy(number = number ?: e.channel.number, customName = name), e.member)
            }
        }.sortedWith(compareBy(listOrder) { it.channel })
    }

    /** Show name by channel id, for channels that are one of a show's feeds ([Shows]). */
    @Volatile private var shows: Map<String, String> = emptyMap()

    @Volatile private var selection: ChannelSelection = store.load().let {
        ChannelSelection(it.visibleGroups, it.hiddenChannels, it.shownChannels)
    }

    /** A source's channels; one that fails is logged, remembered in [failures], and read as null. */
    private suspend fun channelsOf(source: ContentSource, failures: MutableMap<String, String>): List<Channel>? = try {
        source.channels()
    } catch (e: CancellationException) {
        throw e
    } catch (e: IOException) {
        notLoaded(source, e, failures)
    } catch (e: XtreamException) {
        notLoaded(source, e, failures)
    } catch (e: IllegalArgumentException) {
        // It answered, but not with channels this app can read.
        notLoaded(source, e, failures)
    } catch (e: DateTimeException) {
        notLoaded(source, e, failures)
    }

    /** Logged, and remembered to be told on screen; null so the caller carries on without it. */
    private fun notLoaded(
        source: ContentSource,
        error: Exception,
        failures: MutableMap<String, String>,
    ): List<Channel>? {
        EventLog.error("source_load_failed", error, "source" to source.sourceId)
        failures[source.sourceId] = error.message ?: error::class.simpleName.orEmpty()
        return null
    }

    /** The last source was removed: its channels go, or the next redraw would list them again (Dec 24). */
    fun forgetChannels() {
        baseEntries = emptyList()
        entries = emptyList()
    }

    // Default dispatcher: mapping and sorting thousands of channels must not block the UI thread.
    suspend fun loadChannels(): LoadResult = withContext(Dispatchers.Default) {
        val started = SystemClock.elapsedRealtime()
        val channels = mutableListOf<Channel>()
        val failures = mutableMapOf<String, String>()
        val missing = HashMap<String, String>()
        val groupsToShow = HashSet<String>()
        for (source in sources()) {
            val fromSource = channelsOf(source, failures)
            if (fromSource == null) {
                // Its channels as last loaded, rather than none: a server having a bad minute
                // shouldn't empty the list (Oct 1). Asked again shortly (AppViewModel).
                sourceCache.load(source.sourceId)?.let { saved ->
                    channels += saved
                    EventLog.event("source_from_saved", "source" to source.sourceId, "channels" to saved.size)
                } ?: missing.put(source.sourceId, source.name)
                continue
            }
            channels += fromSource
            if (source.showNewGroups) fromSource.mapNotNullTo(groupsToShow) { it.group?.let(::categoryKey) }
            sourceCache.save(source.sourceId, fromSource)
        }
        // By number, then name; this box's own numbers are applied on top (withEdits).
        channels.sortWith(listOrder)
        // The provider lists some streams in two categories under one id (NFL RedZone is in both
        // Sports Networks and the NFL category). Keep one channel that belongs to both — ids must
        // be unique everywhere downstream; duplicate list keys crashed the channel list (Sep 27).
        val byId = channels.groupBy { it.id }
        val unique = byId.values.map { it.first() }
        eventCategories = EventFeeds.eventCategories(unique)
        localCategories = Locals.localCategories(unique)
        // A sports category is one where most channels are sports (the same test the list's
        // sections use); its channels, and every league's, make up the Sports group.
        sportsCategories = unique.groupBy { it.group }
            .filter { (group, list) ->
                group != null && list.count {
                    NetworkKinds.kindOf(
                        it,
                        eventCategories,
                        localCategories,
                    ) == SectionKind.SPORTS_NETWORKS
                } * 2 > list.size
            }
            .keys.filterNotNull().toSet()
        val foundShows = HashMap<String, String>()
        entries = byId.values.map { copies ->
            val channel = copies.first()
            val show = Shows.showOf(channel)?.also { foundShows[channel.id] = it }
            val league = SportsGrouping.classify(channel)
            val isSports = league != null || copies.any { it.group in sportsCategories }
            val groups = copies.mapNotNull { it.group?.let(::categoryKey) }.distinct() +
                listOfNotNull(league?.let(::leagueKey), show?.let(::showKey), SPORTS.takeIf { isSports })
            Entry(channel, Member(channel.id, groups))
        }
        baseEntries = entries
        // A numbers file pushed to this box (ChannelNumbersFile), when it's new: the channels it
        // names take its numbers, like numbers set by hand, and the file is remembered so it isn't
        // applied again (later edits stay).
        numbersFile.apply(baseEntries.map { it.channel }, editsStore.appliedNumbersFile())?.let { applied ->
            edits = edits.copy(numbers = edits.numbers + applied.numbers)
            // Remembered once it has matched a channel, so a file nothing fitted (the provider away,
            // only the antenna's channels here) is applied again when the channels it names arrive.
            applied.hash?.let(editsStore::saveAppliedNumbersFile)
        }

        showOnce(groupsToShow)
        pruned(edits).let {
            if (it != edits) {
                edits = it
                editsStore.save(it)
            }
        }
        entries = withEdits(baseEntries)
        shows = foundShows
        val merged = channels.size - entries.size
        if (merged > 0) EventLog.event("duplicate_channels_merged", "count" to merged)
        ChannelDump.write(channels)
        val now = ZonedDateTime.now()
        val visible = listing(now)
        EventLog.event(
            "channels_ready",
            "count" to entries.size,
            "visible" to visible.channels.size,
            "sections" to visible.sections.joinToString(",") { "${it.kind.name.lowercase()}:${it.size}" },
            "event_categories" to eventCategories.size,
            "local_categories" to localCategories.sorted().joinToString("|"),
            "sports_categories" to sportsCategories.sorted().joinToString("|"),
            "in_leagues" to entries.count { e -> e.member.groups.any { it.startsWith(LEAGUE) } },
            "failed_sources" to failures.size,
            "ms" to SystemClock.elapsedRealtime() - started,
        )
        isLoaded = true
        LoadResult(visible, failures, missing)
    }

    /**
     * Ticked channels, minus event slots that are empty, finished or more than [EventSchedule.SHOW_AHEAD] off
     * ([EventSchedule]), split into [SectionKind] runs. Depends on the clock, so call it again
     * whenever the list is shown.
     */
    fun listing(now: ZonedDateTime = ZonedDateTime.now()): Listing {
        val shown = entries.asSequence()
            .filter { selection.isVisible(it.member) }
            .map { it.channel to EventSchedule.classify(it.channel, now) }
            .filter { EventSchedule.isShown(it.second.status) }
            .toList()
        val (ordinary, events) = shown.partition { it.second.status == EventSchedule.Status.NOT_EVENT }
        val (feeds, networks) = ordinary.partition { (channel, _) ->
            EventFeeds.isEventFeed(
                channel,
                eventCategories,
                hasGuide = guides.hasRealProgrammeNow(channel, now.toInstant()),
            )
        }
        val networksByKind = networks.groupBy { NetworkKinds.kindOf(it.first, eventCategories, localCategories) }
        // A show's feeds leave Entertainment Networks for a section of their own, one per show.
        val (showFeeds, entertainment) = networksByKind[SectionKind.ENTERTAINMENT_NETWORKS].orEmpty()
            .partition { shows[it.first.id] != null }
        val (upcoming, onNow) = events.partition { (_, event) ->
            event.status == EventSchedule.Status.CURRENT && event.start?.isAfter(now) == true
        }
        val soonestFirst = upcoming.sortedWith(compareBy({ it.second.start }, { it.first.number }))
        // Television is one section, All, in list order (Oct 3): what else goes under
        // it is the person's own categories. Its channels are still told apart (entertainment, news,
        // locals, a show's feeds) for the guide; they're just listed together.
        val listPosition = shown.withIndex().associate { it.value.first.id to it.index }
        val television = (
            entertainment + showFeeds +
                networksByKind[SectionKind.NEWS_NETWORKS].orEmpty() + networksByKind[SectionKind.LOCALS].orEmpty()
            )
            .sortedBy { listPosition[it.first.id] }
        val runs = SectionKind.entries.flatMap { kind ->
            when (kind) {
                SectionKind.FAVORITES, SectionKind.CUSTOM, SectionKind.CUSTOM_SPORTS,
                SectionKind.SHOW_FEEDS, SectionKind.NEWS_NETWORKS, SectionKind.LOCALS,
                -> emptyList()

                SectionKind.ENTERTAINMENT_NETWORKS -> listOf(Triple(kind, TELEVISION_ALL, television))

                SectionKind.LIVE_EVENTS -> listOf(Triple(kind, kind.title, onNow))

                SectionKind.UPCOMING_EVENTS -> listOf(Triple(kind, kind.title, soonestFirst))

                SectionKind.EVENT_FEEDS -> listOf(Triple(kind, kind.title, feeds))

                else -> listOf(Triple(kind, kind.title, networksByKind[kind].orEmpty()))
            }
        }.filter { it.third.isNotEmpty() }
        // Favourites: copies at the top, in their own order; every channel also stays in its own section.
        val shownById = runs.flatMap { it.third }.associateBy { it.first.id }
        val favorites = favoriteOrder.mapNotNull { shownById[it] }
        // Categories made on this device: copies too, under Television or Sports as made, after the
        // built-in sections until arranged otherwise. Favorites heads Television.
        val custom = customCategories.map { c ->
            Triple(
                if (c.sports) SectionKind.CUSTOM_SPORTS else SectionKind.CUSTOM,
                c.name,
                c.ids.mapNotNull { shownById[it] },
            )
        }.filter { it.third.isNotEmpty() }
        val allRuns = arranged(
            listOf(
                Triple(SectionKind.FAVORITES, SectionKind.FAVORITES.title, favorites),
            ).filter { favorites.isNotEmpty() } + runs + custom,
        )
        val channels = mutableListOf<Channel>()
        val sections = allRuns.map { (kind, title, items) ->
            Section(kind, channels.size, items.size, title).also { channels += items.map { it.first } }
        }
        return Listing(channels, sections)
    }

    /** The sections in this device's own order (Settings, Arrange sections): the parts, and each one's sections. */
    private fun <T> arranged(runs: List<Triple<SectionKind, String, T>>): List<Triple<SectionKind, String, T>> {
        val order = sectionOrderStore.order.value
        val parts = order.parts()
        return runs.sortedWith(
            compareBy(
                { parts.indexOf(it.first.listPart) },
                // Not placed yet: after those that are, but Favorites first.
                { order[sectionKey(it.first, it.second)] ?: if (it.first == SectionKind.FAVORITES) -1 else Int.MAX_VALUE },
            ),
        )
    }

    /** Live TV and Sports with their [sections], and [onDemand], in this device's order (for Arrange sections). */
    fun sectionArrangement(sections: List<Section>, onDemand: Arranged): List<Arranged> {
        val channels = listOf(ListPart.LIVE_TV, ListPart.SPORTS).map { part ->
            Arranged(part.key, part.title, sections.filter { it.kind.listPart == part }.map { Arranged(sectionKey(it.kind, it.title), it.title) })
        }
        return sectionOrderStore.order.value.sort(channels + onDemand) { it.key }
    }

    fun saveSectionArrangement(arrangement: List<Arranged>) = sectionOrderStore.save(arrangement.flatMap { it.keys() })

    /**
     * Sports first — one group for all of it, then under it the leagues (in [SportsGrouping.LEAGUES]
     * order) and sports categories — then the other provider categories alphabetically, each
     * followed by the shows ([Shows]) split out of it.
     */
    fun groups(): List<Group> {
        val byKey = HashMap<String, MutableList<Entry>>()
        for (e in entries) for (key in e.member.groups) byKey.getOrPut(key) { mutableListOf() } += e
        fun group(key: String, name: String, kind: GroupKind, parent: String? = null, depth: Int? = null) =
            byKey[key]?.let { list ->
                Group(
                    key,
                    name,
                    kind,
                    channelCount = list.size,
                    visibleCount = list.count { selection.isVisible(it.member) },
                    parent = parent,
                    depth = depth ?: if (parent == null) 0 else 1,
                )
            }
        val sports = group(SPORTS, "Sports", GroupKind.SPORTS)
        val leagues = SportsGrouping.LEAGUES.mapNotNull { group(leagueKey(it), it, GroupKind.LEAGUE, SPORTS) }
        val showsByCategory = byKey.keys.filter { it.startsWith(SHOW) }.sorted().groupBy { key ->
            byKey.getValue(key).first().member.groups.firstOrNull { it.startsWith(CATEGORY) }
        }
        // Each category with the shows split out of it right below.
        val categories = byKey.keys.filter { it.startsWith(CATEGORY) }
            .map { it.removePrefix(CATEGORY) }
            .sortedBy { name -> name.dropWhile { !it.isLetterOrDigit() }.lowercase() }
            .map { name ->
                val parent = SPORTS.takeIf { name in sportsCategories }
                val depth = if (parent == null) 0 else 1
                listOfNotNull(group(categoryKey(name), name, GroupKind.CATEGORY, parent, depth)) +
                    showsByCategory[categoryKey(name)].orEmpty()
                        .mapNotNull { group(it, it.removePrefix(SHOW), GroupKind.SHOW, categoryKey(name), depth + 1) }
            }
        fun under(parent: String?) = categories.filter { it.firstOrNull()?.parent == parent }.flatten()
        return listOfNotNull(sports) + leagues + under(SPORTS) + under(null)
    }

    fun channelsIn(groupKey: String): List<ChannelChoice> {
        val now = ZonedDateTime.now()
        return entries.filter { groupKey in it.member.groups }
            .map { ChannelChoice(it.channel, selection.isVisible(it.member), EventSchedule.classify(it.channel, now)) }
    }

    fun setGroupVisible(groupKey: String, visible: Boolean) {
        val members = entries.filter { groupKey in it.member.groups }.map { it.member }
        val allCategories = entries.flatMapTo(HashSet()) { e -> e.member.groups.filter { it.startsWith(CATEGORY) } }
        update(selection.withGroup(groupKey, visible, members, allCategories))
    }

    fun setChannelVisible(channel: Channel, visible: Boolean) {
        val entry = entries.firstOrNull { it.channel.id == channel.id } ?: return
        update(selection.withChannel(entry.member, visible))
    }

    /**
     * Fetches guide listings for the channels that need them (never asked, or running short of a
     * day ahead; see ChannelGuides.refresh) and says whether anything new arrived.
     */
    suspend fun refreshGuides(channels: List<Channel>): Boolean = guides.refresh(channels)

    /** The next programme on [channel] when nothing is listed as on right now. */
    fun nextUp(channel: Channel, now: Instant = Instant.now()): Programme? = guides.nextUp(channel, now)

    /** Every listing cached for [channel], for the guide. */
    fun programmes(channel: Channel): List<Programme> = guides.programmes(channel)

    /** The programme on [channel] right now, if its guide says. */
    fun nowPlaying(channel: Channel, now: Instant = Instant.now()): Programme? = guides.nowPlaying(channel, now)

    /** Call when the person leaves the selection screens, so each finished edit is logged once. */
    fun logSelection() {
        EventLog.event(
            "selection_applied",
            "visible_channels" to entries.count { selection.isVisible(it.member) },
            "groups_on" to (selection.visibleGroups?.sorted()?.joinToString(",") ?: "all"),
            "hidden_exceptions" to selection.hiddenChannels.size,
            "shown_exceptions" to selection.shownChannels.size,
        )
    }

    /**
     * Switches [groups] on the first time they appear, once ([ContentSource.showNewGroups]): on a box
     * curated in Lineup, new categories otherwise start off. Switched off later, they stay off.
     */
    private fun showOnce(groups: Set<String>) {
        val fresh = groups - store.autoShownGroups()
        if (fresh.isEmpty()) return
        val allCategories = entries.flatMapTo(HashSet()) { e -> e.member.groups.filter { it.startsWith(CATEGORY) } }
        for (key in fresh) {
            if (selection.visibleGroups?.contains(key) != false) continue // everything shows, or it's on
            update(
                selection.withGroup(
                    key,
                    true,
                    entries.filter { key in it.member.groups }.map { it.member },
                    allCategories,
                ),
            )
        }
        store.addAutoShownGroups(fresh)
        EventLog.event("groups_shown", "groups" to fresh.sorted().joinToString("|"))
    }

    private fun update(new: ChannelSelection) {
        selection = new
        store.save(ChannelSelectionStore.Saved(new.visibleGroups, new.hiddenChannels, new.shownChannels))
    }

    private companion object {
        const val CATEGORY = "cat:"
        const val LEAGUE = "league:"
        fun categoryKey(name: String) = CATEGORY + name
        fun leagueKey(name: String) = LEAGUE + name
        const val SHOW = "show:"

        /** Every sports channel: all leagues and sports categories. */
        const val SPORTS = "sports:"
        fun showKey(name: String) = SHOW + name
    }
}
