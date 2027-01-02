package app.music.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.hub.ui.Input
import app.hub.ui.LocalInput
import app.hub.ui.UpdateButton
import app.hub.ui.remoteRing
import app.music.repository.LibraryIndex
import kotlinx.coroutines.delay
import java.time.LocalTime

// ---------------------------------------------------------------- Home

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(d: ScreenData) {
    val index = d.index
    val vm = d.vm
    var refreshing by remember { mutableStateOf(false) }
    MaybePullToRefresh(
        enabled = LocalInput.current == Input.TOUCH,
        isRefreshing = refreshing && d.library.loading,
        onRefresh = {
            refreshing = true
            vm.refresh()
        },
        modifier = Modifier.fillMaxSize(),
    ) {
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
            item {
                Row(
                    Modifier.statusBarsPadding().padding(start = 16.dp, end = 8.dp, top = 16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(greeting(), style = MaterialTheme.typography.headlineSmall, modifier = Modifier.weight(1f))
                    IconButton(
                        onClick = vm::refresh,
                        modifier = Modifier.remoteRing(circle = true),
                    ) { Icon(Icons.Filled.Refresh, "Refresh", tint = MusicColors.subtext) }
                }
            }
            d.library.error?.let { error ->
                item {
                    Notice(
                        error,
                        if (index.tracks.isEmpty()) "Try again" else null,
                        vm::refresh,
                    )
                }
            }
            if (index.tracks.isEmpty()) {
                item { EmptyLibrary(d.library.loading) }
                return@LazyColumn
            }
            item { QuickGrid(d) }
            item {
                val recent = index.recentlyAddedAlbums
                if (recent.isNotEmpty()) {
                    TileRow(
                        "Recently added albums",
                        recent.take(12).map { a ->
                            TileItem(a.id, a.title, a.artist, a.artUrl, ArtKind.ALBUM) { vm.open(Route.Album(a.id)) }
                        },
                        tileWidth = if (d.wide) 176.dp else 148.dp,
                    )
                }
            }
            item {
                val songs = index.recentlyAdded.take(15)
                TileRow(
                    "Recently added songs",
                    songs.mapIndexed { i, t ->
                        TileItem(
                            t.id,
                            t.title,
                            t.artist,
                            t.artUrl,
                            ArtKind.SONG,
                        ) { vm.play(songs, i, PlayContext("recent-songs", "Recently added")) }
                    },
                    tileWidth = if (d.wide) 176.dp else 148.dp,
                )
            }
            item {
                TileRow(
                    "Your playlists",
                    d.collection.playlists.map { p ->
                        val tracks = d.playlistTracks(p.id)
                        TileItem(
                            p.id,
                            p.name,
                            songCount(tracks.size),
                            tracks.firstNotNullOfOrNull { it.artUrl },
                            ArtKind.PLAYLIST,
                        ) { vm.open(Route.Playlist(p.id)) }
                    },
                    tileWidth = if (d.wide) 176.dp else 148.dp,
                )
            }
            item {
                TileRow(
                    "Artists",
                    index.artists.take(15).map { a ->
                        TileItem(a.id, a.name, "Artist", a.artUrl, ArtKind.ARTIST) { vm.open(Route.Artist(a.id)) }
                    },
                    tileWidth = if (d.wide) 160.dp else 132.dp,
                )
            }
            item {
                // Something to start with when nothing else says what to play.
                val discover = remember(index) { index.tracks.shuffled().take(15) }
                TileRow(
                    "Pick something",
                    discover.mapIndexed { i, t ->
                        TileItem(
                            "pick-" + t.id,
                            t.title,
                            t.artist,
                            t.artUrl,
                            ArtKind.SONG,
                        ) { vm.play(discover, i, PlayContext("picks", "Picks for you")) }
                    },
                    tileWidth = if (d.wide) 176.dp else 148.dp,
                )
            }
        }
    }
}

/** Pull-to-refresh on a touch screen; on a remote there's no finger to pull, and its circle showed (Oct 11). */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MaybePullToRefresh(
    enabled: Boolean,
    isRefreshing: Boolean,
    onRefresh: () -> Unit,
    modifier: Modifier,
    content: @Composable () -> Unit,
) {
    if (enabled) {
        PullToRefreshBox(isRefreshing = isRefreshing, onRefresh = onRefresh, modifier = modifier) { content() }
    } else {
        Box(modifier) { content() }
    }
}

private fun greeting(): String = when (LocalTime.now().hour) {
    in 5..11 -> "Good morning"
    in 12..17 -> "Good afternoon"
    else -> "Good evening"
}

/** The short tiles at the top of Home: Liked Songs, Shuffle all, and what was played lately. */
@Composable
private fun QuickGrid(d: ScreenData) {
    val quick = quickItems(d)
    val columns = if (d.wide) 4 else 2
    Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        for (row in quick.chunked(columns)) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (q in row) QuickTile(q, first = q == quick.first())
                repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
            }
        }
    }
}

/** Liked Songs, Shuffle all music, then what was played lately: as many as a screen's row holds. */
private fun quickItems(d: ScreenData): List<Quick> {
    val vm = d.vm
    val index = d.index
    val shown = if (d.wide) 8 else 6
    return buildList {
        add(Quick("liked", "Liked Songs", null, ArtKind.LIKED) { vm.open(Route.Liked) })
        add(
            Quick(
                "shuffle",
                "Shuffle all music",
                null,
                ArtKind.SONG,
            ) { vm.shuffle(index.tracks, PlayContext("all", "All songs")) },
        )
        for (key in d.collection.recent) {
            if (size >= shown) break
            recentQuick(key, d)?.let { add(it) }
        }
    }
}

/** One of the recently played things, if the library still has it. */
private fun recentQuick(key: String, d: ScreenData): Quick? = when {
    key.startsWith("album:") -> d.index.album(key)?.let { a ->
        Quick(key, a.title, a.artUrl, ArtKind.ALBUM) { d.vm.open(Route.Album(a.id)) }
    }

    key.startsWith("artist:") -> d.index.artist(key)?.let { a ->
        Quick(key, a.name, a.artUrl, ArtKind.ARTIST) { d.vm.open(Route.Artist(a.id)) }
    }

    key.startsWith("playlist:") -> d.collection.playlists.firstOrNull { "playlist:" + it.id == key }?.let { p ->
        Quick(key, p.name, d.playlistTracks(p.id).firstNotNullOfOrNull { it.artUrl }, ArtKind.PLAYLIST) {
            d.vm.open(Route.Playlist(p.id))
        }
    }

    key == "all-songs" -> Quick(key, "All songs", null, ArtKind.SONG) { d.vm.open(Route.AllSongs) }

    else -> null
}

/** One of Home's short tiles. */
private data class Quick(
    val key: String,
    val title: String,
    val art: String?,
    val kind: ArtKind,
    val onClick: () -> Unit,
)

/** A tile: its picture, then its name; the first one takes the highlight on a remote. */
@Composable
private fun RowScope.QuickTile(q: Quick, first: Boolean) {
    val entry = LocalEntryFocus.current
    Row(
        Modifier.weight(1f).let { if (first) it.focusRequester(entry) else it }
            .remoteRing(corner = 4.dp).height(56.dp).clip(RoundedCornerShape(4.dp))
            .background(MusicColors.highlight).clickable(onClick = q.onClick),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        QuickArt(q)
        Text(
            q.title,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.Bold,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 8.dp),
        )
    }
}

/** The green shuffle square, or the thing's own cover. */
@Composable
private fun QuickArt(q: Quick) {
    if (q.key == "shuffle") {
        Box(
            Modifier.size(56.dp).background(MusicColors.green),
            contentAlignment = Alignment.Center,
        ) {
            Icon(Icons.Filled.Shuffle, null, tint = Color.Black)
        }
    } else {
        Artwork(
            q.art,
            q.title,
            Modifier.size(56.dp),
            kind = q.kind,
            shape = RoundedCornerShape(topStart = 4.dp, bottomStart = 4.dp),
        )
    }
}

@Composable
private fun EmptyLibrary(loading: Boolean) {
    Column(Modifier.fillMaxWidth().padding(32.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Text(if (loading) "Loading your music…" else "No music yet", style = MaterialTheme.typography.titleLarge)
        if (!loading) {
            Spacer(Modifier.height(8.dp))
            Text(
                "Music added to the Media Hub's music folder shows up here.",
                style = Subtle,
                textAlign = TextAlign.Center,
            )
        }
    }
}

@Composable
fun Notice(text: String, action: String?, onAction: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(
            horizontal = 16.dp,
            vertical = 8.dp,
        ).clip(RoundedCornerShape(8.dp)).background(MusicColors.raised).padding(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(text, style = Subtle, modifier = Modifier.weight(1f))
        if (action != null) Button(onClick = onAction) { Text(action) }
    }
}

/** Above the small player on every screen: it was only on Home, so it seemed to come and go (Nov 1). */
@Composable
fun UpdateBanner(version: String, onInstall: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(
            horizontal = 8.dp,
            vertical = 4.dp,
        ).clip(RoundedCornerShape(8.dp)).background(MusicColors.raised).padding(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text("A new version of Music is ready ($version)", style = Subtle, modifier = Modifier.weight(1f))
        UpdateButton(version, onInstall)
    }
}

// ---------------------------------------------------------------- Search

@Composable
fun SearchScreen(d: ScreenData) {
    val vm = d.vm
    var query by rememberSaveable { mutableStateOf("") }
    val results = remember(query, d.index) { d.index.search(query) }
    val online by vm.getMusic.collectAsState()
    // Albums to get for the same words, once typing stops (the hub asks MusicBrainz: not every key).
    LaunchedEffect(query) {
        if (query.trim().length >= 3) {
            delay(700)
            vm.searchOnline(query)
        }
    }
    Column(Modifier.fillMaxSize()) {
        Text(
            "Search",
            style = MaterialTheme.typography.headlineSmall,
            modifier = Modifier.statusBarsPadding().padding(start = 16.dp, top = 16.dp, bottom = 12.dp),
        )
        SearchField(query, onQuery = { query = it }, onClear = { query = "" })
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(top = 8.dp, bottom = 24.dp)) {
            item { GettingNow(vm) }
            if (query.isBlank()) {
                item { SectionTitle("Browse") }
                item { BrowseTiles(d) }
                return@LazyColumn
            }
            searchResults(d, results, query.trim())
            toGet(query.trim(), online, vm)
        }
    }
}

/** The search box: the library's results come as you type, the hub's albums a moment after. */
@Composable
private fun SearchField(query: String, onQuery: (String) -> Unit, onClear: () -> Unit) {
    TextField(
        value = query,
        onValueChange = onQuery,
        placeholder = { Text("What do you want to listen to?") },
        leadingIcon = { Icon(Icons.Filled.Search, null) },
        trailingIcon = {
            if (query.isNotEmpty()) {
                IconButton(
                    onClick = onClear,
                    modifier = Modifier.remoteRing(circle = true),
                ) { Icon(Icons.Filled.Clear, "Clear") }
            }
        },
        singleLine = true,
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        shape = RoundedCornerShape(8.dp),
        colors = TextFieldDefaults.colors(
            focusedContainerColor = Color.White,
            unfocusedContainerColor = Color.White,
            focusedTextColor = Color.Black,
            unfocusedTextColor = Color.Black,
            focusedPlaceholderColor = Color(0xFF535353),
            unfocusedPlaceholderColor = Color(0xFF535353),
            focusedLeadingIconColor = Color.Black,
            unfocusedLeadingIconColor = Color.Black,
            focusedTrailingIconColor = Color.Black,
            unfocusedTrailingIconColor = Color.Black,
            focusedIndicatorColor = Color.Transparent,
            unfocusedIndicatorColor = Color.Transparent,
            cursorColor = Color.Black,
        ),
        // A touch screen goes straight to typing; on a remote the box doesn't keep the highlight
        // (no keyboard until Select), so the first Browse tile takes it there and Up reaches the box.
        modifier = Modifier.fillMaxWidth().padding(
            horizontal = 16.dp,
        ).let { if (LocalInput.current == Input.TOUCH) it.focusRequester(LocalEntryFocus.current) else it },
    )
}

/** The Browse tiles: all songs, liked songs, albums, everything shuffled, and getting new music. */
@Composable
private fun BrowseTiles(d: ScreenData) {
    val vm = d.vm
    val browse = listOf(
        Triple("All songs", Color(0xFF8D67AB)) { vm.open(Route.AllSongs) },
        Triple("Liked Songs", Color(0xFF4A1FD1)) { vm.open(Route.Liked) },
        Triple("Albums", Color(0xFFE13300)) { vm.selectTab(Tab.LIBRARY) },
        Triple(
            "Shuffle everything",
            Color(0xFF148A08),
        ) { vm.shuffle(d.index.tracks, PlayContext("all", "All songs")) },
        Triple("Get new music", Color(0xFF1E3264)) { vm.open(Route.GetMusic("")) },
    )
    Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        for (pair in browse.chunked(2)) {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                for ((label, colour, go) in pair) {
                    BrowseTile(label, colour, first = label == browse.first().first, onClick = go)
                }
            }
        }
    }
}

/** One Browse tile; on a remote, the first takes the highlight (the search box can't keep it). */
@Composable
private fun RowScope.BrowseTile(label: String, colour: Color, first: Boolean, onClick: () -> Unit) {
    val entry = LocalEntryFocus.current
    Box(
        Modifier.weight(1f).let {
            // On a remote the box doesn't keep the highlight (no keyboard until Select), so the first
            // tile takes it there and Up reaches the box.
            if (first && LocalInput.current == Input.REMOTE) it.focusRequester(entry) else it
        }.remoteRing(corner = 8.dp).height(96.dp).clip(RoundedCornerShape(8.dp))
            .background(colour).clickable(onClick = onClick).padding(12.dp),
    ) {
        Text(
            label,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold,
        )
    }
}

/** What your library has for the words: artists, albums and songs, a few of each, or nothing. */
private fun LazyListScope.searchResults(d: ScreenData, results: LibraryIndex.SearchResults, query: String) {
    val vm = d.vm
    if (results.isEmpty) {
        item {
            Text(
                "Nothing in your library for \"$query\"",
                style = Subtle,
                modifier = Modifier.padding(16.dp),
            )
        }
    }
    if (results.artists.isNotEmpty()) {
        item { SectionTitle("Artists") }
        items(results.artists.take(5), key = { it.id }) { a ->
            CollectionRow(a.name, "Artist", a.artUrl, ArtKind.ARTIST) { vm.open(Route.Artist(a.id)) }
        }
    }
    if (results.albums.isNotEmpty()) {
        item { SectionTitle("Albums") }
        items(results.albums.take(8), key = { it.id }) { a ->
            CollectionRow(
                a.title,
                listOf("Album", a.artist).filter { it.isNotEmpty() }.joinToString(" • "),
                a.artUrl,
                ArtKind.ALBUM,
            ) { vm.open(Route.Album(a.id)) }
        }
    }
    if (results.tracks.isNotEmpty()) {
        item { SectionTitle("Songs") }
        items(results.tracks.take(50), key = { "s" + it.id }) { t ->
            TrackRow(t, t.id == d.currentId, d.actions, onClick = {
                vm.play(listOf(t), 0, PlayContext("search", "Search"))
            })
        }
    }
}

/** Under the library's results: albums with the same words that can be got (GetMusic.kt). */
private fun LazyListScope.toGet(query: String, state: AppViewModel.GetMusicState, vm: AppViewModel) {
    if (query.length < 3) return
    item { SectionTitle("Get new music") }
    val answered = state.query == query && !state.searching
    val albums = state.albums.takeIf { answered }
    when {
        answered && state.error != null -> item {
            Text(
                state.error,
                style = Subtle,
                modifier = Modifier.padding(16.dp),
            )
        }

        albums == null -> item { Text("Looking…", style = Subtle, modifier = Modifier.padding(16.dp)) }

        albums.isEmpty() -> item { Text("No albums found to get", style = Subtle, modifier = Modifier.padding(16.dp)) }

        else -> {
            items(albums.take(5), key = { "get:" + it.id }) { OnlineAlbumRow(it, vm) }
            if (albums.size > 5) {
                item {
                    TextButton(
                        onClick = { vm.open(Route.GetMusic(query)) },
                        modifier = Modifier.padding(horizontal = 8.dp).remoteRing(corner = 20.dp),
                    ) {
                        Text("See all ${albums.size} albums", color = MusicColors.green, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    }
}

// ---------------------------------------------------------------- Library

private enum class Shelf(val label: String) {
    PLAYLISTS(
        "Playlists",
    ),
    DOWNLOADED("Downloaded"),
    ALBUMS("Albums"),
    ARTISTS("Artists"),
    SONGS("Songs"),
}

@Composable
fun LibraryScreen(d: ScreenData) {
    val vm = d.vm
    var shelf by rememberSaveable { mutableStateOf<Shelf?>(null) }
    var naming by remember { mutableStateOf(false) }
    if (naming) NameDialog("Give your playlist a name", "", "Create", { naming = false }) { vm.createPlaylist(it) }
    Column(Modifier.fillMaxSize()) {
        LibraryHeader { naming = true }
        ShelfChips(shelf) { shelf = it }
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
            libraryShelves(d, shelf)
        }
    }
}

/** "Your Library", and the button for a new playlist. */
@Composable
private fun LibraryHeader(onNewPlaylist: () -> Unit) {
    Row(
        Modifier.statusBarsPadding().padding(start = 16.dp, end = 8.dp, top = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text("Your Library", style = MaterialTheme.typography.headlineSmall, modifier = Modifier.weight(1f))
        IconButton(
            onClick = onNewPlaylist,
            modifier = Modifier.remoteRing(circle = true),
        ) { Icon(Icons.Filled.Add, "New playlist") }
    }
}

/** The shelves to show; none picked is all of them, and the first takes the highlight on a remote. */
@Composable
private fun ShelfChips(selected: Shelf?, onSelect: (Shelf?) -> Unit) {
    val entry = LocalEntryFocus.current
    LazyRow(
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        items(Shelf.entries) { s ->
            FilterChip(
                modifier = Modifier.let { if (s == Shelf.entries.first()) it.focusRequester(entry) else it }
                    .remoteRing(corner = 20.dp),
                selected = selected == s,
                onClick = { onSelect(if (selected == s) null else s) },
                label = { Text(s.label) },
                shape = RoundedCornerShape(50),
                colors = FilterChipDefaults.filterChipColors(
                    containerColor = MusicColors.highlight,
                    labelColor = MusicColors.text,
                    selectedContainerColor = MusicColors.green,
                    selectedLabelColor = Color.Black,
                ),
                border = null,
            )
        }
    }
}

/** The shelves, or only the one that's picked. */
private fun LazyListScope.libraryShelves(d: ScreenData, shelf: Shelf?) {
    if (shelf == null || shelf == Shelf.PLAYLISTS) playlistsShelf(d)
    if (shelf == Shelf.DOWNLOADED) downloadedShelf(d)
    if (shelf == null || shelf == Shelf.SONGS) allSongsShelf(d)
    if (shelf == null || shelf == Shelf.ALBUMS) albumsShelf(d, only = shelf == Shelf.ALBUMS)
    if (shelf == null || shelf == Shelf.ARTISTS) artistsShelf(d, only = shelf == Shelf.ARTISTS)
}

/** Liked Songs, then your playlists. */
private fun LazyListScope.playlistsShelf(d: ScreenData) {
    item(key = "liked") {
        CollectionRow(
            "Liked Songs",
            "Playlist • ${songCount(d.collection.liked.size)}",
            null,
            ArtKind.LIKED,
        ) { d.vm.open(Route.Liked) }
    }
    items(d.collection.playlists, key = { it.id }) { p ->
        val tracks = d.playlistTracks(p.id)
        CollectionRow(
            p.name,
            "Playlist • ${songCount(tracks.size)}",
            tracks.firstNotNullOfOrNull { it.artUrl },
            ArtKind.PLAYLIST,
        ) { d.vm.open(Route.Playlist(p.id)) }
    }
}

/** What's on the phone, and how much of its room it takes. */
private fun LazyListScope.downloadedShelf(d: ScreenData) {
    val songs = d.index.tracks.filter { it.id in d.downloads.downloaded }
    item {
        Text(
            if (songs.isEmpty()) {
                "Nothing downloaded yet. Tap the download arrow on an album or playlist, or Download in a song's menu."
            } else {
                "${songCount(songs.size)} on this phone • ${"%.0f".format(d.downloads.bytes / 1_048_576.0)} MB"
            },
            style = Subtle,
            modifier = Modifier.padding(16.dp),
        )
    }
    items(songs, key = { "d" + it.id }) { t ->
        TrackRow(
            t,
            t.id == d.currentId,
            d.actions,
            onClick = { d.vm.play(songs, songs.indexOf(t), PlayContext("downloaded", "Downloaded")) },
        )
    }
}

/** The way into All songs. */
private fun LazyListScope.allSongsShelf(d: ScreenData) {
    item(key = "all") {
        CollectionRow(
            "All songs",
            songCount(d.index.tracks.size),
            null,
            ArtKind.SONG,
        ) { d.vm.open(Route.AllSongs) }
    }
}

/** Albums, and (alone on its shelf) why there are none. */
private fun LazyListScope.albumsShelf(d: ScreenData, only: Boolean) {
    items(d.index.albums, key = { it.id }) { a ->
        CollectionRow(
            a.title,
            listOf("Album", a.artist).filter { it.isNotEmpty() }.joinToString(" • "),
            a.artUrl,
            ArtKind.ALBUM,
        ) { d.vm.open(Route.Album(a.id)) }
    }
    if (only && d.index.albums.isEmpty()) {
        item {
            Text(
                "No albums yet: these songs don't say what album they're on.",
                style = Subtle,
                modifier = Modifier.padding(16.dp),
            )
        }
    }
}

/** Artists, and (alone on its shelf) why there are none. */
private fun LazyListScope.artistsShelf(d: ScreenData, only: Boolean) {
    items(d.index.artists, key = { it.id }) { a ->
        CollectionRow(a.name, "Artist", a.artUrl, ArtKind.ARTIST) { d.vm.open(Route.Artist(a.id)) }
    }
    if (only && d.index.artists.isEmpty()) {
        item {
            Text(
                "No artists yet: these songs don't say who they're by.",
                style = Subtle,
                modifier = Modifier.padding(16.dp),
            )
        }
    }
}
