package app.tv.ui

import android.graphics.Bitmap
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.EmojiEvents
import androidx.compose.material.icons.filled.EventBusy
import androidx.compose.material.icons.filled.Movie
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.OndemandVideo
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.Replay
import androidx.compose.material.icons.filled.School
import androidx.compose.material.icons.filled.SportsBaseball
import androidx.compose.material.icons.filled.SportsBasketball
import androidx.compose.material.icons.filled.SportsFootball
import androidx.compose.material.icons.filled.SportsGolf
import androidx.compose.material.icons.filled.SportsHockey
import androidx.compose.material.icons.filled.SportsMma
import androidx.compose.material.icons.filled.SportsMotorsports
import androidx.compose.material.icons.filled.SportsSoccer
import androidx.compose.material.icons.filled.SportsTennis
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Icon
import app.tv.model.Channel
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import coil3.request.transformations
import coil3.size.Size
import coil3.transform.Transformation
import kotlin.math.roundToInt

/** How big a logo is drawn. */
private val LOGO_SIZE = 48.dp

/**
 * The channel's logo (the source fills in official service logos where the provider has none),
 * or an icon matching its category when there is still none or it fails to load.
 */
@Composable
fun ChannelIcon(channel: Channel, modifier: Modifier = Modifier) {
    // Built for every row that scrolls into view, so kept minimal: no wrapper, and the fallback
    // painter is only created for channels that have a logo to fall back from.
    val logo = channel.logoUrl
    if (logo == null) {
        Icon(
            categoryIcon(channel.group),
            contentDescription = null,
            tint = Dim,
            modifier = modifier.size(48.dp).padding(8.dp),
        )
        return
    }
    val fallback = rememberVectorPainter(categoryIcon(channel.group))
    // Drawn pixel for pixel: 96 px on this box (48 dp at 2x; it draws its interface at 1080p and
    // the TV scales that to 4K), shrunk smoothly from the provider's image (see SmoothFit).
    val context = LocalContext.current
    val px = with(LocalDensity.current) { LOGO_SIZE.roundToPx() }
    val request = remember(logo, px) {
        ImageRequest.Builder(context)
            .data(logo)
            // Decoded large enough that the decoder doesn't skip pixels; SmoothFit does the shrinking.
            .size(px * SOURCE_FACTOR)
            .transformations(SmoothFit(px))
            .build()
    }
    AsyncImage(
        model = request,
        contentDescription = null,
        contentScale = ContentScale.Fit,
        placeholder = fallback,
        error = fallback,
        modifier = modifier.size(LOGO_SIZE),
    )
}

/** Logos are decoded at up to this many times their drawn size, then shrunk by [SmoothFit]. */
private const val SOURCE_FACTOR = 4

/**
 * Shrinks a logo to fit [px] square by halving it (each halving averages 2x2 pixels) and a last
 * filtered step. Asked for 96 px straight away, the decoder shrinks a 400 px PNG by keeping every
 * fourth pixel, which left every logo jagged and soft since logos were added (Sep 28). Only the
 * small result stays in the memory cache.
 */
private class SmoothFit(private val px: Int) : Transformation() {
    override val cacheKey = "smooth_fit_$px"

    override suspend fun transform(input: Bitmap, size: Size): Bitmap {
        val scale = px.toFloat() / maxOf(input.width, input.height)
        if (scale >= 1f) return input
        val width = (input.width * scale).roundToInt().coerceAtLeast(1)
        val height = (input.height * scale).roundToInt().coerceAtLeast(1)
        var bitmap = input
        while (bitmap.width / 2 >= width && bitmap.height / 2 >= height) {
            val half = Bitmap.createScaledBitmap(bitmap, bitmap.width / 2, bitmap.height / 2, true)
            if (bitmap !== input) bitmap.recycle()
            bitmap = half
        }
        if (bitmap.width == width && bitmap.height == height) return bitmap
        return Bitmap.createScaledBitmap(bitmap, width, height, true).also { if (bitmap !== input) bitmap.recycle() }
    }
}

/**
 * Category name as shown: without the provider's leading emoji ("✨ ESPN+" → "ESPN+"), and a
 * league feed category without its seasonal branding ("NFL Super Bowl LXI" → "NFL",
 * "NHL Stanley Cup" → "NHL"). Display only — selection still keys on the provider's name.
 */
fun displayCategory(group: String?): String? {
    val name = group?.dropWhile { !it.isLetterOrDigit() }?.trim()?.ifEmpty { null } ?: return null
    return leagueBranding.matchEntire(name)?.groupValues?.get(1) ?: name
}

private val leagueBranding = Regex(
    """(NFL|NHL|NBA|WNBA|MLB|MLS)\s+(?:Super Bowl|Stanley Cup|Finals|World Series|Playoffs)\b.*""",
)

/** Where a channel comes from, as shown under its name: its own network when the provider's category lumps several together. */
fun sourceLabel(channel: Channel): String? = channel.network ?: displayCategory(channel.group)

/**
 * Maps the provider's own category emoji to a matching icon. Local-station categories (USA
 * East/Central/West city affiliates, CA Locals) get rabbit ears; general channels a satellite dish.
 */
@Suppress("CyclomaticComplexMethod") // A lookup table, one provider emoji to one icon.
fun categoryIcon(group: String?): ImageVector {
    val g = group.orEmpty()
    return when {
        g.startsWith("🏈") -> Icons.Filled.SportsFootball
        g.startsWith("⚾") -> Icons.Filled.SportsBaseball
        g.startsWith("🏀") -> Icons.Filled.SportsBasketball
        g.startsWith("🏒") -> Icons.Filled.SportsHockey
        g.startsWith("⚽") -> Icons.Filled.SportsSoccer
        g.startsWith("🎾") -> Icons.Filled.SportsTennis
        g.startsWith("🏁") -> Icons.Filled.SportsMotorsports
        g.startsWith("🥊") -> Icons.Filled.SportsMma
        g.startsWith("🏆") -> Icons.Filled.EmojiEvents
        g.startsWith("🎓") -> Icons.Filled.School
        g.startsWith("🔁") -> Icons.Filled.Replay
        g.startsWith("🦅") || g.contains("Locals", ignoreCase = true) -> AppIcons.RabbitEars
        g.startsWith("✨") || g.startsWith("🦚") || g.startsWith("❄") -> Icons.Filled.OndemandVideo
        g.startsWith("📽") || g.startsWith("🎥") -> Icons.Filled.Movie
        g.startsWith("🎵") -> Icons.Filled.MusicNote
        g.startsWith("🌎") || g.startsWith("🌏") -> Icons.Filled.Public
        else -> AppIcons.SatelliteDish
    }
}

/** Icon for a sports-league group on the Categories screen. */
@Suppress("CyclomaticComplexMethod") // A lookup table too: one league name to one icon.
fun leagueIcon(league: String): ImageVector = when {
    league.startsWith("NFL") || league.startsWith("College Football") -> Icons.Filled.SportsFootball
    league.startsWith("NBA") || league.startsWith("WNBA") -> Icons.Filled.SportsBasketball
    league.startsWith("MLB") -> Icons.Filled.SportsBaseball
    league.startsWith("NHL") -> Icons.Filled.SportsHockey
    league.startsWith("Soccer") -> Icons.Filled.SportsSoccer
    league.startsWith("Fighting") -> Icons.Filled.SportsMma
    league.startsWith("Motorsports") -> Icons.Filled.SportsMotorsports
    league.startsWith("Tennis") -> Icons.Filled.SportsTennis
    league.startsWith("Golf") -> Icons.Filled.SportsGolf
    league.startsWith("Flo") -> Icons.Filled.OndemandVideo
    league.startsWith("Unscheduled") -> Icons.Filled.EventBusy
    league.endsWith("Replays") -> Icons.Filled.Replay
    else -> Icons.Filled.EmojiEvents
}

/** Icon beside category and league names; takes the row's text colour, so it stays visible when highlighted. */
@Composable
fun GroupIcon(icon: ImageVector, modifier: Modifier = Modifier) {
    Icon(icon, contentDescription = null, modifier = modifier.size(32.dp))
}
