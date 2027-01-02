package app.hub.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.paint
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import coil3.compose.SubcomposeAsyncImage
import kotlin.math.absoluteValue

/**
 * A picture from the hub (a cover, a poster, a logo), loaded with the app's image loader
 * (app.hub.image.HubImageLoader, so it works away from home), with [PlaceholderArt] while it loads
 * and when there's none or it fails. Square; [round] for people (artists).
 */
@Composable
fun HubImage(
    url: String?,
    name: String,
    modifier: Modifier = Modifier,
    round: Boolean = false,
    shape: Shape = if (round) CircleShape else RoundedCornerShape(4.dp),
    icon: ImageVector? = null,
    colors: Pair<Color, Color>? = null,
) {
    val sized = modifier.aspectRatio(1f).clip(shape)
    if (url == null) {
        PlaceholderArt(name, sized, icon, colors)
        return
    }
    SubcomposeAsyncImage(
        model = url,
        contentDescription = null,
        contentScale = ContentScale.Crop,
        modifier = sized,
        loading = { PlaceholderArt(name, Modifier.fillMaxSize(), icon, colors) },
        error = { PlaceholderArt(name, Modifier.fillMaxSize(), icon, colors) },
    )
}

/**
 * Art for something without a picture: a two-tone gradient picked from [name] (the same name
 * always gets the same colours, so things stay easy to tell apart) with its initials, or [icon]
 * if given (Liked Songs' heart, a playlist). The initials scale with the tile, small or large.
 * The icon comes from the app (this kit carries no icon set).
 */
@Composable
fun PlaceholderArt(
    name: String,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    colors: Pair<Color, Color>? = null,
) {
    if (icon == null) {
        Box(modifier.paint(rememberArt(name, colors)))
        return
    }
    val (top, bottom) = remember(name, colors) { colors ?: gradientFor(name) }
    Box(modifier.background(Brush.linearGradient(listOf(top, bottom))), contentAlignment = Alignment.Center) {
        Image(icon, null, colorFilter = ColorFilter.tint(Color.White), modifier = Modifier.fillMaxSize(0.38f))
    }
}

/**
 * [PlaceholderArt]'s gradient and initials as something to draw, for a picture's own placeholder:
 * nothing is laid out for it, and once the picture is there nothing is drawn under it. A page of
 * posters slides in a row of them at a time, and boxes and text under each made that rough (Dec 24).
 */
@Composable
fun rememberArt(name: String, colors: Pair<Color, Color>? = null): Painter {
    val text = rememberTextMeasurer(cacheSize = 1)
    return remember(name, colors, text) { ArtPainter(initialsOf(name), colors ?: gradientFor(name), text) }
}

private class ArtPainter(
    private val initials: String,
    private val colors: Pair<Color, Color>,
    private val text: TextMeasurer,
) : Painter() {
    override val intrinsicSize = Size.Unspecified

    override fun DrawScope.onDraw() {
        drawRect(Brush.linearGradient(colors.toList()))
        if (initials.isEmpty()) return
        val style = TextStyle(
            color = Color.White.copy(alpha = 0.92f),
            fontWeight = FontWeight.Bold,
            fontSize = (size.width * 0.3f).toSp(),
        )
        val drawn = text.measure(initials, style, maxLines = 1)
        drawText(drawn, topLeft = Offset((size.width - drawn.size.width) / 2, (size.height - drawn.size.height) / 2))
    }
}

/** Up to two letters or digits: "Chop Suey" CS, "21 Guns" 2G, "B.Y.O.B." B. */
fun initialsOf(name: String): String = name.split(' ', '-', '/', '&')
    .mapNotNull { word -> word.firstOrNull { it.isLetterOrDigit() } }
    .take(2)
    .joinToString("") { it.uppercase() }

private val palette = listOf(
    Color(0xFFE13300) to Color(0xFF7A1B00),
    Color(0xFF1E3264) to Color(0xFF0D1A35),
    Color(0xFF8D67AB) to Color(0xFF3F2856),
    Color(0xFF148A08) to Color(0xFF0A4404),
    Color(0xFFDC148C) to Color(0xFF6E0A46),
    Color(0xFF477D95) to Color(0xFF213B47),
    Color(0xFFBA5D07) to Color(0xFF5C2E03),
    Color(0xFF503750) to Color(0xFF281B28),
    Color(0xFF0D73EC) to Color(0xFF063A77),
    Color(0xFFAF2896) to Color(0xFF57144B),
    Color(0xFF27856A) to Color(0xFF134235),
    Color(0xFFE91429) to Color(0xFF740A14),
)

/** The gradient a name gets: one of twelve, the same every time. */
fun gradientFor(name: String): Pair<Color, Color> = palette[name.hashCode().absoluteValue % palette.size]
