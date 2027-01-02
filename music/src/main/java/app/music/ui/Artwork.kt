package app.music.ui

import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.dp
import app.hub.ui.HubImage

/**
 * A cover: the kit's [HubImage] (the real picture, or a gradient with initials), with Music's
 * choices: artists round, a heart for Liked Songs, a list for playlists.
 */
@Composable
fun Artwork(
    url: String?,
    name: String,
    modifier: Modifier = Modifier,
    kind: ArtKind = ArtKind.SONG,
    shape: Shape = if (kind == ArtKind.ARTIST) CircleShape else RoundedCornerShape(4.dp),
) = HubImage(
    url = url,
    name = name,
    modifier = modifier,
    shape = shape,
    icon = when (kind) {
        ArtKind.LIKED -> Icons.Filled.Favorite
        ArtKind.PLAYLIST -> Icons.AutoMirrored.Filled.QueueMusic
        else -> null
    },
    colors = if (kind == ArtKind.LIKED) Color(0xFF4A1FD1) to Color(0xFF8FC2B9) else null,
)
