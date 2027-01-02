package app.music.ui

import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.hub.ui.Input
import app.hub.ui.LocalInput
import app.hub.ui.remoteRing
import app.music.model.RemovedSong
import app.music.model.Track

/** A list screen with a big cover on top, its name, and the play buttons: albums, artists, playlists. */
@Composable
private fun DetailScreen(
    d: ScreenData,
    title: String,
    subtitle: String,
    artUrl: String?,
    kind: ArtKind,
    tracks: List<Track>,
    from: PlayContext,
    numbered: Boolean = false,
    removed: List<RemovedSong> = emptyList(),
    actions: TrackActions = d.actions,
    menu: (@Composable () -> Unit)? = null,
    empty: String = "Nothing here yet.",
) {
    val vm = d.vm
    val rows = remember(tracks, removed) { withRemoved(tracks, removed) }
    // On a TV: the cover small on the left, the name and the Play buttons beside it, so Play is on
    // screen (and takes the highlight) at once. The phone's big centred cover filled the TV (Oct 13).
    val tv = LocalInput.current == Input.REMOTE
    val playButtons: @Composable () -> Unit = {
        PlayButtons(onPlay = { vm.play(tracks, 0, from) }, onShuffle = { vm.shuffle(tracks, from) }) {
            DownloadButton(tracks, d.downloads.downloaded, d.downloads.waiting) { vm.toggleDownload(tracks) }
        }
    }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
        if (tv) {
            item {
                Row(Modifier.fillMaxWidth().padding(24.dp), verticalAlignment = Alignment.CenterVertically) {
                    Artwork(artUrl, title, Modifier.size(200.dp), kind = kind)
                    Spacer(Modifier.width(24.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            title,
                            style = MaterialTheme.typography.headlineLarge,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (subtitle.isNotEmpty()) {
                            Text(
                                subtitle,
                                style = Subtle,
                                modifier = Modifier.padding(top = 4.dp),
                            )
                        }
                        Spacer(Modifier.height(12.dp))
                        if (tracks.isNotEmpty()) playButtons() else Text(empty, style = Subtle)
                        if (menu != null) menu()
                    }
                }
            }
        } else {
            item {
                Box(
                    Modifier.fillMaxWidth().background(
                        Brush.verticalGradient(listOf(MusicColors.raised, MusicColors.background)),
                    ),
                ) {
                    Column(
                        Modifier.fillMaxWidth().statusBarsPadding().padding(top = 48.dp, bottom = 8.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Artwork(artUrl, title, Modifier.fillMaxWidth(0.6f).widthIn(max = 280.dp), kind = kind)
                        Spacer(Modifier.height(16.dp))
                        Text(
                            title,
                            style = MaterialTheme.typography.headlineSmall,
                            textAlign = TextAlign.Center,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(horizontal = 16.dp),
                        )
                        if (subtitle.isNotEmpty()) {
                            Text(
                                subtitle,
                                style = Subtle,
                                modifier = Modifier.padding(top = 4.dp),
                            )
                        }
                    }
                    IconButton(
                        onClick = { vm.back() },
                        modifier = Modifier.remoteRing(circle = true).statusBarsPadding().padding(4.dp),
                    ) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back")
                    }
                    if (menu != null) Box(Modifier.align(Alignment.TopEnd).statusBarsPadding().padding(4.dp)) { menu() }
                }
            }
        }
        if (!tv) {
            if (tracks.isNotEmpty()) {
                item { playButtons() }
            } else {
                item {
                    Text(
                        empty,
                        style = Subtle,
                        modifier = Modifier.fillMaxWidth().padding(24.dp),
                        textAlign = TextAlign.Center,
                    )
                }
            }
        }
        items(rows, key = { it.key }) { row ->
            when (row) {
                is SongRow.Here -> TrackRow(
                    row.track,
                    row.track.id == d.currentId,
                    actions,
                    onClick = { vm.play(tracks, row.index, from) },
                    number = if (numbered) row.track.trackNumber else null,
                )

                is SongRow.Removed -> RemovedRow(row.song)
            }
        }
    }
}

/** A row of a [DetailScreen]: a song with its place among the ones that play, or a removed one. */
private sealed interface SongRow {
    val key: String

    data class Here(val index: Int, val track: Track) : SongRow {
        override val key = "$index/${track.id}"
    }

    data class Removed(val song: RemovedSong) : SongRow {
        override val key = "removed/${song.id}"
    }
}

/** The songs with the removed ones back in their places (both are in disc and track order). */
private fun withRemoved(tracks: List<Track>, removed: List<RemovedSong>): List<SongRow> = buildList {
    var next = 0
    tracks.forEachIndexed { i, t ->
        while (next < removed.size && removed[next].isBefore(t)) add(SongRow.Removed(removed[next++]))
        add(SongRow.Here(i, t))
    }
    while (next < removed.size) add(SongRow.Removed(removed[next++]))
}

private fun RemovedSong.isBefore(t: Track) = if (disc != t.disc) disc < t.disc else trackNumber < t.trackNumber

@Composable
fun AlbumScreen(d: ScreenData, id: String) {
    val album = d.index.album(id) ?: return Gone(d)
    val about = listOfNotNull(
        album.artist.ifEmpty { null },
        album.year.takeIf { it > 0 }?.toString(),
        songCount(album.tracks.size),
        formatLength(album.durationMs),
    )
    DetailScreen(
        d,
        album.title,
        about.joinToString(" • "),
        album.artUrl,
        ArtKind.ALBUM,
        album.tracks,
        PlayContext(album.id, album.title),
        numbered = true,
        removed = album.removed,
        menu = {
            var open by remember { mutableStateOf(false) }
            IconButton(
                onClick = { open = true },
                modifier = Modifier.remoteRing(circle = true),
            ) { Icon(Icons.Filled.MoreVert, "Album options") }
            DropdownMenu(open, { open = false }) {
                DropdownMenuItem(
                    { Text("Remove from library") },
                    leadingIcon = { Icon(Icons.Filled.Delete, null) },
                    onClick = {
                        open = false
                        d.vm.askToRemove(album)
                    },
                )
            }
        },
    )
}

@Composable
fun ArtistScreen(d: ScreenData, id: String) {
    val artist = d.index.artist(id) ?: return Gone(d)
    val vm = d.vm
    DetailScreenWithAlbums(
        d,
        artist.name,
        artist.artUrl,
        artist.tracks,
        artist.albums.map { a ->
            TileItem(
                a.id,
                a.title,
                a.year.takeIf { it > 0 }?.toString() ?: "Album",
                a.artUrl,
                ArtKind.ALBUM,
            ) { vm.open(Route.Album(a.id)) }
        },
        PlayContext(artist.id, artist.name),
    )
}

/** An artist: their songs, then their albums in a row. */
@Composable
private fun DetailScreenWithAlbums(
    d: ScreenData,
    name: String,
    artUrl: String?,
    tracks: List<Track>,
    albums: List<TileItem>,
    from: PlayContext,
) {
    val vm = d.vm
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
        item {
            Box(
                Modifier.fillMaxWidth().background(
                    Brush.verticalGradient(listOf(MusicColors.raised, MusicColors.background)),
                ),
            ) {
                Column(
                    Modifier.fillMaxWidth().statusBarsPadding().padding(top = 48.dp, bottom = 8.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Artwork(artUrl, name, Modifier.fillMaxWidth(0.5f).widthIn(max = 240.dp), kind = ArtKind.ARTIST)
                    Spacer(Modifier.height(16.dp))
                    Text(
                        name,
                        style = MaterialTheme.typography.headlineLarge,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.padding(horizontal = 16.dp),
                    )
                    Text(songCount(tracks.size), style = Subtle)
                }
                IconButton(
                    onClick = { vm.back() },
                    modifier = Modifier.remoteRing(circle = true).statusBarsPadding().padding(4.dp),
                ) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back")
                }
            }
        }
        item {
            PlayButtons(onPlay = { vm.play(tracks, 0, from) }, onShuffle = { vm.shuffle(tracks, from) }) {
                DownloadButton(tracks, d.downloads.downloaded, d.downloads.waiting) { vm.toggleDownload(tracks) }
            }
        }
        item { SectionTitle("Songs") }
        itemsIndexed(tracks, key = { i, t -> "$i/${t.id}" }) { i, t ->
            TrackRow(t, t.id == d.currentId, d.actions, onClick = { vm.play(tracks, i, from) })
        }
        item { TileRow("Albums", albums) }
    }
}

@Composable
fun PlaylistScreen(d: ScreenData, id: String) {
    val playlist = d.collection.playlists.firstOrNull { it.id == id } ?: return Gone(d)
    val vm = d.vm
    val tracks = d.playlistTracks(id)
    var renaming by remember { mutableStateOf(false) }
    if (renaming) {
        NameDialog(
            "Rename playlist",
            playlist.name,
            "Save",
            { renaming = false },
        ) { vm.renamePlaylist(id, it) }
    }
    val positions = playlist.trackIds
    val actions = d.actions.copy(
        onRemove = { vm.removeFromPlaylist(id, it) },
        onMoveUp = { t -> positions.indexOf(t.id).let { i -> if (i > 0) vm.moveInPlaylist(id, i, i - 1) } },
        onMoveDown = { t ->
            positions.indexOf(
                t.id,
            ).let { i -> if (i >= 0 && i < positions.size - 1) vm.moveInPlaylist(id, i, i + 1) }
        },
    )
    DetailScreen(
        d, playlist.name, "${songCount(tracks.size)} • ${formatLength(tracks.sumOf { it.durationMs })}",
        tracks.firstNotNullOfOrNull { it.artUrl }, ArtKind.PLAYLIST, tracks, PlayContext("playlist:$id", playlist.name),
        actions = actions,
        empty = "Add songs from their ⋮ menu: Add to playlist.",
        menu = {
            var open by remember { mutableStateOf(false) }
            IconButton(
                onClick = { open = true },
                modifier = Modifier.remoteRing(circle = true),
            ) { Icon(Icons.Filled.MoreVert, "Playlist options") }
            DropdownMenu(open, { open = false }) {
                DropdownMenuItem({ Text("Rename") }, leadingIcon = { Icon(Icons.Filled.Edit, null) }, onClick = {
                    open = false
                    renaming = true
                })
                DropdownMenuItem({
                    Text(
                        "Delete playlist",
                    )
                }, leadingIcon = { Icon(Icons.Filled.Delete, null) }, onClick = {
                    open = false
                    vm.deletePlaylist(id)
                })
            }
        },
    )
}

@Composable
fun LikedScreen(d: ScreenData) {
    val tracks = d.liked
    DetailScreen(
        d,
        "Liked Songs",
        songCount(tracks.size),
        null,
        ArtKind.LIKED,
        tracks,
        PlayContext("liked", "Liked Songs"),
        empty = "Songs you like show up here. Tap ⋮ on any song, then Add to Liked Songs.",
    )
}

@Composable
fun AllSongsScreen(d: ScreenData) {
    val tracks = d.index.tracks
    DetailScreen(
        d,
        "All songs",
        "${songCount(tracks.size)} • ${formatLength(tracks.sumOf { it.durationMs })}",
        null,
        ArtKind.SONG,
        tracks,
        PlayContext("all-songs", "All songs"),
    )
}

/** What was open went away (a deleted playlist, a library change): back out. */
@Composable
private fun Gone(d: ScreenData) {
    Box(Modifier.fillMaxSize().statusBarsPadding(), contentAlignment = Alignment.Center) {
        Text("This isn't in your library any more.", style = Subtle)
    }
    IconButton(
        onClick = { d.vm.back() },
        modifier = Modifier.remoteRing(circle = true).statusBarsPadding().padding(4.dp),
    ) {
        Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back", tint = Color.White)
    }
}
