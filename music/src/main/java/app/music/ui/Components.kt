package app.music.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.PlaylistAdd
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Album
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.DownloadForOffline
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.RemoveCircleOutline
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.hub.ui.LocalInput
import app.hub.ui.LocalTokens
import app.hub.ui.MediaRow
import app.hub.ui.mediaRowHeight
import app.hub.ui.remoteRing
import app.music.model.Playlist
import app.music.model.RemovedSong
import app.music.model.Track

/** 3:21, or 1:02:05 past an hour. */
fun formatDuration(ms: Long): String {
    val total = (ms / 1000).coerceAtLeast(0)
    val h = total / 3600
    val m = total % 3600 / 60
    val s = total % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%d:%02d".format(m, s)
}

/** "1 hr 12 min", "38 min". */
fun formatLength(ms: Long): String {
    val minutes = ms / 60_000
    return if (minutes >= 60) "${minutes / 60} hr ${minutes % 60} min" else "$minutes min"
}

fun songCount(n: Int) = if (n == 1) "1 song" else "$n songs"

/** Under a song's title: who it's by and what it's on, as far as anyone knows. */
fun Track.subtitle(): String = artistAndAlbum(artist, album).ifEmpty { formatDuration(durationMs) }

private fun artistAndAlbum(artist: String, album: String) =
    listOf(artist, album).filter { it.isNotEmpty() }.joinToString(" • ")

/** What a song's menu can do. Each screen passes the ones that make sense there. */
data class TrackActions(
    val onLike: (Track) -> Unit,
    val isLiked: (Track) -> Boolean,
    val onPlayNext: (Track) -> Unit,
    val onAddToQueue: (Track) -> Unit,
    val onAddToPlaylist: (Track) -> Unit,
    val onGoToAlbum: ((Track) -> Unit)? = null,
    val onGoToArtist: ((Track) -> Unit)? = null,
    val onRemove: ((Track) -> Unit)? = null,
    val removeLabel: String = "Remove from this playlist",
    val onMoveUp: ((Track) -> Unit)? = null,
    val onMoveDown: ((Track) -> Unit)? = null,
    val isDownloaded: (Track) -> Boolean = { false },
    val onDownload: ((Track) -> Unit)? = null,
    val onRemoveFromLibrary: ((Track) -> Unit)? = null,
)

/**
 * A song in a list: the kit's [MediaRow] (one fast row for touch and the remote) with its cover (or
 * its number on an album), title, artist, marks for downloaded and liked, and its menu: ⋮ on a
 * touch screen, Select held on the remote.
 */
@Composable
fun TrackRow(track: Track, playing: Boolean, actions: TrackActions, onClick: () -> Unit, number: Int? = null) {
    var menu by remember { mutableStateOf(false) }
    Box(Modifier.fillMaxWidth()) {
        MediaRow(
            title = track.title,
            subtitle = track.subtitle(),
            onClick = onClick,
            marked = playing,
            onLongClick = { menu = true },
            onMore = { menu = true },
            leading = {
                if (number != null) {
                    Text(
                        if (number > 0) "$number" else "–",
                        style = Subtle,
                        color = if (playing) MusicColors.green else MusicColors.subtext,
                        modifier = Modifier.width(28.dp),
                    )
                } else {
                    Artwork(track.artUrl, track.title, Modifier.size(48.dp))
                }
            },
            trailing = {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (actions.isDownloaded(track)) {
                        Icon(
                            Icons.Filled.DownloadForOffline,
                            "Downloaded",
                            tint = MusicColors.green,
                            modifier = Modifier.padding(end = 4.dp).size(16.dp),
                        )
                    }
                    if (actions.isLiked(track)) {
                        Icon(Icons.Filled.Favorite, "Liked", tint = MusicColors.green, modifier = Modifier.size(18.dp))
                    }
                }
            },
        )
        // The menu opens from the row's right-hand end, where ⋮ is.
        Box(Modifier.align(Alignment.TopEnd)) { TrackMenu(track, actions, menu) { menu = false } }
    }
}

/** A song removed from its album: its place, greyed out. Nothing to tap, and the remote passes it by. */
@Composable
fun RemovedRow(song: RemovedSong) {
    Row(
        Modifier.fillMaxWidth().height(mediaRowHeight(LocalInput.current)).padding(horizontal = 12.dp).alpha(0.45f)
            .clearAndSetSemantics { contentDescription = "${song.title}, removed" },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            if (song.trackNumber > 0) "${song.trackNumber}" else "–",
            style = Subtle,
            modifier = Modifier.width(28.dp),
        )
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(
                song.title,
                style = LocalTokens.current.title.copy(fontSize = 16.sp),
                color = MusicColors.subtext,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                artistAndAlbum(song.artist, song.album),
                style = LocalTokens.current.small,
                color = MusicColors.subtext,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
fun TrackMenu(track: Track, actions: TrackActions, expanded: Boolean, onDismiss: () -> Unit) {
    DropdownMenu(expanded = expanded, onDismissRequest = onDismiss) {
        @Composable
        fun item(label: String, icon: ImageVector, action: (Track) -> Unit) = DropdownMenuItem(
            text = { Text(label) },
            leadingIcon = { Icon(icon, null) },
            onClick = {
                onDismiss()
                action(track)
            },
        )
        val liked = actions.isLiked(track)
        item(
            if (liked) "Remove from Liked Songs" else "Add to Liked Songs",
            if (liked) Icons.Filled.Favorite else Icons.Filled.FavoriteBorder,
            actions.onLike,
        )
        item("Add to playlist", Icons.AutoMirrored.Filled.PlaylistAdd, actions.onAddToPlaylist)
        actions.onDownload?.let {
            if (actions.isDownloaded(track)) {
                item("Remove download", Icons.Filled.DownloadForOffline, it)
            } else {
                item("Download", Icons.Filled.Download, it)
            }
        }
        item("Play next", Icons.Filled.SkipNext, actions.onPlayNext)
        item("Add to queue", Icons.AutoMirrored.Filled.QueueMusic, actions.onAddToQueue)
        actions.onMoveUp?.let { item("Move up", Icons.Filled.ArrowUpward, it) }
        actions.onMoveDown?.let { item("Move down", Icons.Filled.ArrowDownward, it) }
        if (track.album.isNotEmpty()) actions.onGoToAlbum?.let { item("Go to album", Icons.Filled.Album, it) }
        if (track.artist.isNotEmpty()) actions.onGoToArtist?.let { item("Go to artist", Icons.Filled.Person, it) }
        actions.onRemove?.let { item(actions.removeLabel, Icons.Filled.RemoveCircleOutline, it) }
        actions.onRemoveFromLibrary?.let { item("Remove from library", Icons.Filled.Delete, it) }
    }
}

/** A square (or round, for an artist) tile with a name under it: albums, playlists, artists. */
@Composable
fun Tile(title: String, subtitle: String, artUrl: String?, kind: ArtKind, width: Dp, onClick: () -> Unit) {
    Column(Modifier.width(width).remoteRing(corner = 8.dp).clickable(onClick = onClick).padding(4.dp)) {
        Artwork(artUrl, title, Modifier.fillMaxWidth(), kind = kind)
        Spacer(Modifier.height(8.dp))
        Text(
            title,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.SemiBold,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        if (subtitle.isNotEmpty()) Text(subtitle, style = Subtle, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** One tile in a sideways row. */
data class TileItem(
    val key: String,
    val title: String,
    val subtitle: String,
    val artUrl: String?,
    val kind: ArtKind,
    val onClick: () -> Unit,
)

@Composable
fun TileRow(title: String, items: List<TileItem>, tileWidth: Dp = 148.dp) {
    if (items.isEmpty()) return
    SectionTitle(title)
    LazyRow(contentPadding = PaddingValues(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        items(items, key = { it.key }) { Tile(it.title, it.subtitle, it.artUrl, it.kind, tileWidth, it.onClick) }
    }
}

@Composable
fun SectionTitle(text: String, modifier: Modifier = Modifier) {
    Text(
        text,
        style = MaterialTheme.typography.titleLarge,
        modifier = modifier.padding(start = 16.dp, end = 16.dp, top = 24.dp, bottom = 12.dp),
    )
}

/** A list row with a cover: albums, artists and playlists in Library and Search (the kit's MediaRow). */
@Composable
fun CollectionRow(title: String, subtitle: String, artUrl: String?, kind: ArtKind, onClick: () -> Unit) {
    MediaRow(
        title = title,
        subtitle = subtitle,
        onClick = onClick,
        leading = { Artwork(artUrl, title, Modifier.size(48.dp), kind = kind) },
    )
}

/**
 * Downloads a whole album or playlist, or, once it's all on the phone, offers to take it off:
 * an outlined arrow, a spinner while it's coming, a green filled one when it's all there.
 */
@Composable
fun DownloadButton(tracks: List<Track>, downloaded: Set<String>, waiting: List<String>, onClick: () -> Unit) {
    if (tracks.isEmpty()) return
    val all = tracks.all { it.id in downloaded }
    val coming = !all && tracks.any { it.id in waiting }
    IconButton(onClick = onClick, modifier = Modifier.remoteRing(circle = true)) {
        when {
            all -> Icon(
                Icons.Filled.DownloadForOffline,
                "Remove download",
                tint = MusicColors.green,
                modifier = Modifier.size(30.dp),
            )

            coming -> androidx.compose.material3.CircularProgressIndicator(
                Modifier.size(22.dp),
                strokeWidth = 2.dp,
                color = MusicColors.green,
            )

            else -> Icon(Icons.Filled.Download, "Download", tint = MusicColors.subtext, modifier = Modifier.size(28.dp))
        }
    }
}

/** The big green play button, with shuffle beside it. */
@Composable
fun PlayButtons(
    onPlay: () -> Unit,
    onShuffle: () -> Unit,
    modifier: Modifier = Modifier,
    extra: @Composable () -> Unit = {
    },
) {
    Row(modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
        extra()
        Spacer(Modifier.weight(1f))
        IconButton(onClick = onShuffle, modifier = Modifier.remoteRing(circle = true).size(48.dp)) {
            Icon(Icons.Filled.Shuffle, "Shuffle", tint = MusicColors.subtext, modifier = Modifier.size(28.dp))
        }
        Spacer(Modifier.width(8.dp))
        FilledIconButton(
            onClick = onPlay,
            modifier = Modifier.focusRequester(LocalEntryFocus.current).remoteRing(circle = true).size(56.dp),
            shape = CircleShape,
            colors = IconButtonDefaults.filledIconButtonColors(
                containerColor = MusicColors.green,
                contentColor = Color.Black,
            ),
        ) {
            Icon(Icons.Filled.PlayArrow, "Play", modifier = Modifier.size(32.dp))
        }
    }
}

/** Asks for a name: a new playlist, or a new name for one. */
@Composable
fun NameDialog(title: String, initial: String, confirm: String, onDismiss: () -> Unit, onConfirm: (String) -> Unit) {
    var name by rememberSaveable { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            OutlinedTextField(
                name,
                { name = it },
                singleLine = true,
                placeholder = { Text("My playlist") },
                modifier = Modifier.fillMaxWidth(),
            )
        },
        confirmButton = {
            TextButton(onClick = {
                onConfirm(name)
                onDismiss()
            }) { Text(confirm) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
        containerColor = MusicColors.raised,
    )
}

/** "Are you sure?" before songs are deleted from the hub: there's no undo, and it's for everyone. */
@Composable
fun RemoveDialog(removal: AppViewModel.Removal, onDismiss: () -> Unit, onConfirm: () -> Unit) {
    val what = if (removal.album) "Its ${songCount(removal.tracks.size)} will be" else "It will be"
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Remove ${removal.name}?") },
        text = {
            Text(
                "$what deleted from the Media Hub, for everyone who uses it. " +
                    (if (removal.placeStays) "Its album still shows it, greyed out. " else "") +
                    "To have it back, you'd get the album again.",
            )
        },
        confirmButton = {
            TextButton(onClick = onConfirm, enabled = !removal.busy) {
                Text(if (removal.busy) "Removing…" else "Remove")
            }
        },
        dismissButton = { TextButton(onClick = onDismiss, enabled = !removal.busy) { Text("Cancel") } },
        containerColor = MusicColors.raised,
    )
}

/** Picks a playlist to add to, or makes a new one. */
@Composable
fun AddToPlaylistDialog(
    playlists: List<Playlist>,
    onDismiss: () -> Unit,
    onPick: (Playlist) -> Unit,
    onNew: (String) -> Unit,
) {
    var naming by remember { mutableStateOf(false) }
    if (naming) {
        NameDialog("New playlist", "", "Create", onDismiss = onDismiss, onConfirm = onNew)
        return
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Add to playlist") },
        text = {
            LazyColumn(Modifier.heightIn(max = 400.dp)) {
                item {
                    Row(
                        Modifier.fillMaxWidth().clickable { naming = true }.padding(vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(Icons.Filled.Add, null)
                        Spacer(Modifier.width(12.dp))
                        Text("New playlist", fontWeight = FontWeight.SemiBold)
                    }
                    HorizontalDivider()
                }
                items(playlists, key = { it.id }) { p ->
                    Text(
                        p.name,
                        modifier = Modifier.fillMaxWidth().clickable {
                            onPick(p)
                            onDismiss()
                        }.padding(vertical = 12.dp),
                    )
                }
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
        containerColor = MusicColors.raised,
    )
}
