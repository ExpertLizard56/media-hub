package app.music.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.hub.ui.remoteRing
import app.music.model.Album
import app.music.repository.LibraryIndex
import app.music.source.hub.HubFetches

/**
 * New music, by what it is: albums as MusicBrainz knows them (server/src/music/brainz.rs). An album's page
 * shows its songs, which ones you have, and gets it: the hub picks the best Usenet copy that's
 * really that album and TorBox downloads it into the library.
 */
@Composable
fun GetMusicScreen(d: ScreenData, startQuery: String) {
    val vm = d.vm
    val state by vm.getMusic.collectAsState()
    var query by rememberSaveable { mutableStateOf(startQuery) }
    var opened by rememberSaveable(state.query) { mutableStateOf(listOf<String>()) } // headings showing all
    LaunchedEffect(startQuery) {
        if (startQuery.isNotBlank() && startQuery != state.query) vm.searchOnline(startQuery)
    }
    LaunchedEffect(Unit) { vm.followFetches() }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
        item { BackTitle("Get new music", vm) }
        item { QueryField(query, onQuery = { query = it }, onSearch = { vm.searchOnline(query) }) }
        getting(state.fetches, vm)
        albumResults(state, opened, onShowAll = { opened = opened + it }, vm)
    }
}

/** The box to search in: what's typed here, and the Search key asks the hub at once. */
@Composable
private fun QueryField(query: String, onQuery: (String) -> Unit, onSearch: () -> Unit) {
    val focus = androidx.compose.ui.platform.LocalFocusManager.current
    TextField(
        value = query,
        onValueChange = onQuery,
        placeholder = { Text("Artist or album") },
        leadingIcon = { Icon(Icons.Filled.Search, null) },
        singleLine = true,
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        keyboardActions = KeyboardActions(onSearch = {
            onSearch()
            focus.clearFocus()
        }),
        shape = RoundedCornerShape(8.dp),
        colors = TextFieldDefaults.colors(
            focusedContainerColor = Color.White, unfocusedContainerColor = Color.White,
            focusedTextColor = Color.Black, unfocusedTextColor = Color.Black,
            focusedLeadingIconColor = Color.Black, unfocusedLeadingIconColor = Color.Black,
            focusedPlaceholderColor = Color(0xFF535353), unfocusedPlaceholderColor = Color(0xFF535353),
            focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent, cursorColor = Color.Black,
        ),
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
    )
}

/** The albums being got, at the top of the list: they stay a moment once they're done. */
private fun LazyListScope.getting(fetches: List<HubFetches.Fetch>, vm: AppViewModel) {
    val going = fetches.filter { !it.finished || it.id in recentIds(fetches) }
    if (going.isEmpty()) return
    item { SectionTitle("Getting") }
    items(going, key = { "f" + it.id }) { FetchRow(it) { vm.open(Route.OnlineAlbum(it.id)) } }
}

/** The search's answer: what it's doing, what went wrong, or the albums under the hub's headings. */
private fun LazyListScope.albumResults(
    state: AppViewModel.GetMusicState,
    opened: List<String>,
    onShowAll: (String) -> Unit,
    vm: AppViewModel,
) {
    val albums = state.albums
    when {
        state.searching -> item { Spinner() }

        state.error != null -> item { Text(state.error!!, style = Subtle, modifier = Modifier.padding(16.dp)) }

        albums == null -> item {
            Text(
                "Search for an artist or an album. Pick the album, then Get puts it in your library, usually within a few minutes.",
                style = Subtle,
                modifier = Modifier.padding(16.dp),
            )
        }

        albums.isEmpty() -> item {
            Text(
                "No albums found for \"${state.query}\"",
                style = Subtle,
                modifier = Modifier.padding(16.dp),
            )
        }

        else -> albumGroups(albums, opened, onShowAll, vm)
    }
}

/**
 * The albums under the hub's headings. Studio albums all show; a long other heading (King
 * Crimson's 175 live albums) shows its best known few, then Show all.
 */
private fun LazyListScope.albumGroups(
    albums: List<HubFetches.Album>,
    opened: List<String>,
    onShowAll: (String) -> Unit,
    vm: AppViewModel,
) {
    albums.groupBy { it.group.ifEmpty { "Albums" } }.forEach { (group, list) ->
        val all = group in opened || group == "Albums" || list.size <= GROUP_SHOWN + 2
        item(key = "g$group") { SectionTitle(group) }
        items(if (all) list else list.take(GROUP_SHOWN), key = { "a" + it.id }) { a -> OnlineAlbumRow(a, vm) }
        if (!all) {
            item(key = "more$group") {
                TextButton(
                    onClick = { onShowAll(group) },
                    modifier = Modifier.padding(horizontal = 8.dp).remoteRing(corner = 20.dp),
                ) {
                    Text("Show all ${list.size} ${group.lowercase()}", color = MusicColors.green)
                }
            }
        }
    }
}

private const val GROUP_SHOWN = 6

/** The 5 newest fetches stay on the list once finished; older ones are only in the hub's list. */
private fun recentIds(fetches: List<HubFetches.Fetch>): Set<String> = fetches.take(5).map { it.id }.toSet()

/** An album that can be got (Search and Get new music): its type, artist, year, and whether it's in. */
@Composable
fun OnlineAlbumRow(a: HubFetches.Album, vm: AppViewModel) {
    val what = a.kind.ifEmpty { a.type.ifEmpty { "Album" } }
    val about = listOf(if (a.inLibrary) "In your library" else what, a.artist, a.year.takeIf { it > 0 }?.toString())
    CollectionRow(a.title, about.filterNot { it.isNullOrEmpty() }.joinToString(" • "), a.coverUrl, ArtKind.ALBUM) {
        vm.open(Route.OnlineAlbum(a.id))
    }
}

/** Getting music: one line per album being got, opening the Get new music screen. */
@Composable
fun GettingNow(vm: AppViewModel) {
    val state by vm.getMusic.collectAsState()
    val going = state.fetches.filter { !it.finished }
    if (going.isEmpty()) return
    FetchRow(
        going.first().let { if (going.size > 1) it.copy(title = "${it.title} and ${going.size - 1} more") else it },
    ) {
        vm.open(Route.GetMusic(""))
    }
}

@Composable
fun OnlineAlbumScreen(d: ScreenData, id: String) {
    val vm = d.vm
    LaunchedEffect(id) {
        vm.loadOnlineAlbum(id)
        vm.followFetches()
    }
    val current by vm.onlineAlbum.collectAsState()
    val state = current?.takeIf { it.first == id }?.second ?: AppViewModel.OnlineAlbumState()
    val page = state.page
    var showCopies by rememberSaveable { mutableStateOf(false) }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
        item { BackTitle("", vm) }
        if (page == null) {
            item {
                if (state.error != null) {
                    Text(
                        state.error,
                        style = Subtle,
                        modifier = Modifier.padding(16.dp),
                    )
                } else {
                    Spinner()
                }
            }
            return@LazyColumn
        }
        val a = page.album
        item {
            Column(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Artwork(a.coverUrl, a.title, Modifier.size(if (d.wide) 260.dp else 220.dp), kind = ArtKind.ALBUM)
                Spacer(Modifier.height(16.dp))
                Text(
                    a.title,
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.fillMaxWidth(),
                )
                val have = page.songs.count { it.have }
                Text(
                    listOfNotNull(
                        a.artist,
                        a.year.takeIf { it > 0 }?.toString(),
                        songCount(page.songs.size),
                        formatLength(page.durationMs).takeIf { page.durationMs > 0 },
                    ).joinToString(" • "),
                    style = Subtle,
                    modifier = Modifier.fillMaxWidth(),
                )
                if (have > 0) {
                    Text(
                        if (have == page.songs.size) "All in your library" else "$have of them in your library",
                        color = MusicColors.green,
                        modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                    )
                }
            }
        }
        item { GetBar(page, state.asking, vm, d.index.album(LibraryIndex.albumId(a.artist, a.title))) }
        items(
            page.songs,
            key = { "s${it.disc}-${it.number}-${it.title}" },
        ) { s -> SongLine(s, page.songs.any { it.disc > 1 }) }
        if (page.copies.size > 1) {
            item {
                TextButton(
                    onClick = { showCopies = !showCopies },
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 8.dp).remoteRing(corner = 20.dp),
                ) {
                    Text(
                        if (showCopies) "Hide other copies" else "Other copies (${page.copies.size - 1})",
                        color = MusicColors.subtext,
                    )
                }
            }
            if (showCopies) {
                items(page.copies.drop(1), key = { "c" + it.id }) { c ->
                    CopyRow(c, enabled = page.fetch == null || page.fetch.state == "failed") { vm.getAlbum(page, c) }
                }
            }
        }
    }
}

/** Get, or how getting it is going. */
@Composable
private fun GetBar(page: HubFetches.AlbumPage, asking: Boolean, vm: AppViewModel, inLibrary: Album?) {
    Column(Modifier.fillMaxWidth().padding(16.dp)) {
        val fetch = page.fetch
        // All of it is here once the fetch has finished, or once every song is already on the phone.
        val fetched = fetch?.state == "done"
        val songsHere = page.songs.isNotEmpty() && page.songs.all { it.have }
        if (inLibrary != null && (fetched || songsHere)) {
            Button(
                onClick = { vm.open(Route.Album(inLibrary.id)) },
                colors = ButtonDefaults.buttonColors(containerColor = MusicColors.green, contentColor = Color.Black),
                modifier = Modifier.remoteRing(corner = 24.dp),
            ) {
                Text(
                    "Open in your library",
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(horizontal = 8.dp),
                )
            }
            return@Column
        }
        when {
            fetch != null && fetch.state != "failed" -> FetchRow(fetch, padded = false)

            page.copies.isEmpty() -> Text(
                page.copiesError ?: "No copies of this album on Usenet right now.",
                style = Subtle,
            )

            else -> {
                if (fetch != null) {
                    Text(
                        fetch.error ?: "That didn't work",
                        color = Color(0xFFE22134),
                        modifier = Modifier.padding(bottom = 8.dp),
                    )
                }
                val best = page.copies.first()
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Button(
                        onClick = { vm.getAlbum(page) },
                        enabled = !asking,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MusicColors.green,
                            contentColor = Color.Black,
                        ),
                        modifier = Modifier.remoteRing(corner = 24.dp),
                    ) {
                        Text(
                            if (fetch != null) "Try again" else "Get",
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.padding(horizontal = 16.dp),
                        )
                    }
                    Spacer(Modifier.width(12.dp))
                    Text(
                        listOfNotNull(best.quality.ifEmpty { null }, formatSize(best.bytes)).joinToString(" • "),
                        style = Subtle,
                    )
                }
            }
        }
    }
}

@Composable
private fun SongLine(s: HubFetches.Song, showDisc: Boolean) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(if (showDisc) "${s.disc}-${s.number}" else "${s.number}", style = Subtle, modifier = Modifier.width(36.dp))
        Text(s.title, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
        if (s.have) {
            Icon(
                Icons.Filled.CheckCircle,
                "In your library",
                tint = MusicColors.green,
                modifier = Modifier.padding(start = 8.dp).size(18.dp),
            )
        }
        if (s.durationMs > 0) {
            Text(
                "%d:%02d".format(s.durationMs / 60_000, s.durationMs / 1000 % 60),
                style = Subtle,
                modifier = Modifier.padding(start = 12.dp),
            )
        }
    }
}

@Composable
private fun CopyRow(c: HubFetches.Copy, enabled: Boolean, onGet: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(c.title, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium)
            Text(
                listOfNotNull(
                    c.quality.ifEmpty { null },
                    formatSize(c.bytes),
                    c.posted.ifEmpty { null },
                ).joinToString(" • "),
                style = Subtle,
                maxLines = 1,
            )
        }
        TextButton(
            onClick = onGet,
            enabled = enabled,
            modifier = Modifier.remoteRing(corner = 20.dp),
        ) { Text("Get this one", color = if (enabled) MusicColors.green else MusicColors.faint) }
    }
}

@Composable
private fun FetchRow(f: HubFetches.Fetch, padded: Boolean = true, onClick: (() -> Unit)? = null) {
    Column(Modifier.fillMaxWidth().fetchClicks(onClick).fetchPadding(padded)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(f.title, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            FetchStateIcon(f.state)
        }
        Text(fetchWords(f), style = Subtle, maxLines = 2, overflow = TextOverflow.Ellipsis)
        if (!f.finished) FetchProgress(f.progress)
    }
}

/** Clickable when the row opens something. */
private fun Modifier.fetchClicks(onClick: (() -> Unit)?): Modifier =
    onClick?.let { remoteRing(corner = 8.dp).clickable(onClick = it) } ?: this

/** Padded as a list row, or not (an album's page keeps it against its own margins). */
private fun Modifier.fetchPadding(padded: Boolean): Modifier =
    if (padded) padding(horizontal = 16.dp, vertical = 8.dp) else this

/** Done or failed, as an icon beside the title. */
@Composable
private fun FetchStateIcon(state: String) {
    when (state) {
        "done" -> Icon(Icons.Filled.CheckCircle, "Done", tint = MusicColors.green, modifier = Modifier.size(20.dp))
        "failed" -> Icon(Icons.Filled.ErrorOutline, "Failed", tint = Color(0xFFE22134), modifier = Modifier.size(20.dp))
    }
}

/** What a fetch says it's doing, and how it went. */
private fun fetchWords(f: HubFetches.Fetch): String {
    val another = if (f.attempt > 1 && !f.finished) " (copy ${f.attempt} of ${f.attempts})" else ""
    return when (f.state) {
        "sending" -> "Sending to TorBox$another"
        "downloading" -> "TorBox is downloading it$another"
        "copying" -> "Copying to the hub and checking the songs$another"
        "done" -> "In your library • ${songCount(f.songs)}"
        "failed" -> f.error ?: "Didn't work"
        else -> f.state
    }
}

/** How far it's got, while it's going. */
@Composable
private fun FetchProgress(progress: Float) {
    LinearProgressIndicator(
        progress = { progress },
        color = MusicColors.green,
        trackColor = MusicColors.raised,
        modifier = Modifier.fillMaxWidth().padding(top = 6.dp).height(3.dp).background(MusicColors.raised),
    )
}

@Composable
private fun BackTitle(title: String, vm: AppViewModel) {
    Row(
        Modifier.statusBarsPadding().padding(start = 4.dp, top = 8.dp, end = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(
            onClick = { vm.back() },
            modifier = Modifier.remoteRing(circle = true),
        ) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") }
        if (title.isNotEmpty()) Text(title, style = MaterialTheme.typography.headlineSmall)
    }
}

@Composable
private fun Spinner() {
    Box(Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) {
        CircularProgressIndicator(Modifier.size(28.dp), color = MusicColors.green)
    }
}

private fun formatSize(bytes: Long): String? = when {
    bytes <= 0 -> null
    bytes >= 1L shl 30 -> "%.1f GB".format(bytes / (1L shl 30).toDouble())
    else -> "${bytes / (1L shl 20)} MB"
}
