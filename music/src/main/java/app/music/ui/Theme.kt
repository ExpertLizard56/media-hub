package app.music.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.hub.ui.LocalInput
import app.hub.ui.LocalTokens
import app.hub.ui.Tokens
import app.hub.ui.currentInput

private val scheme = darkColorScheme(
    primary = MusicColors.green,
    onPrimary = Color.Black,
    secondary = MusicColors.green,
    background = MusicColors.background,
    onBackground = MusicColors.text,
    surface = MusicColors.background,
    onSurface = MusicColors.text,
    surfaceVariant = MusicColors.raised,
    onSurfaceVariant = MusicColors.subtext,
    surfaceContainer = MusicColors.surface,
    surfaceContainerHigh = MusicColors.raised,
    surfaceContainerHighest = MusicColors.highlight,
    outline = MusicColors.faint,
)

private val type = Typography().let {
    it.copy(
        headlineLarge = it.headlineLarge.copy(fontWeight = FontWeight.Bold, fontSize = 30.sp),
        headlineSmall = it.headlineSmall.copy(fontWeight = FontWeight.Bold, fontSize = 24.sp),
        titleLarge = it.titleLarge.copy(fontWeight = FontWeight.Bold, fontSize = 22.sp),
        titleMedium = it.titleMedium.copy(fontWeight = FontWeight.SemiBold, fontSize = 16.sp),
        bodyMedium = it.bodyMedium.copy(fontSize = 14.sp),
    )
}

/** Music's values for the kit's names (app.hub.ui.Tokens): what the shared components draw with. */
val MusicTokens = Tokens(
    background = MusicColors.background,
    card = MusicColors.surface,
    raised = MusicColors.raised,
    edge = MusicColors.highlight,
    text = MusicColors.text,
    subtext = MusicColors.subtext,
    faint = MusicColors.faint,
    focused = MusicColors.text,
    onFocused = Color.Black,
    onFocusedSubtext = Color(0xFF535353),
    highlight = MusicColors.highlight,
    accent = MusicColors.green,
    onAccent = Color.Black,
    corner = 8.dp,
)

@Composable
fun MusicTheme(content: @Composable () -> Unit) = MaterialTheme(colorScheme = scheme, typography = type) {
    CompositionLocalProvider(LocalTokens provides MusicTokens, LocalInput provides currentInput(), content = content)
}

/**
 * Where the remote's highlight goes when a tab is entered from the rail: each screen puts it on its
 * first item (Home's first tile, Search's box, Library's first chip, a list's Play button). Without
 * it the highlight went to whatever was nearest to the right: the refresh button in the corner (Oct 11).
 */
val LocalEntryFocus = staticCompositionLocalOf { FocusRequester() }

/** Small grey text under a title. */
val Subtle: TextStyle @Composable get() = MaterialTheme.typography.bodyMedium.copy(color = MusicColors.subtext)
