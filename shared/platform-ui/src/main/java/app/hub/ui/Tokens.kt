package app.hub.ui

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * The colours and text sizes components draw with, by what they're for rather than what they look
 * like. Every app uses the same names and gives its own values (LocalTokens provides MusicTokens,
 * TvTokens), so a component looks like the app it's in. The defaults are the TV app's.
 */
@Immutable
data class Tokens(
    /** Behind everything. */
    val background: Color = Color.Black,
    /** Rows, boxes and buttons at rest. */
    val card: Color = Color(0xFF1C2126),
    /** A card on a card: panels, menus. */
    val raised: Color = Color(0xFF262C33),
    /** A faint line round a raised panel. */
    val edge: Color = Color(0xFF3C444D),
    /** Titles and anything to be read first. */
    val text: Color = Color.White,
    /** Second lines, numbers, hints. */
    val subtext: Color = Color(0xFFB0BEC5),
    /** Quieter still: dividers, what's not played yet. */
    val faint: Color = Color(0xFF455A64),
    /** The remote's highlight, and the text on it. */
    val focused: Color = Color(0xFFE8EAED),
    val onFocused: Color = Color(0xFF202124),
    val onFocusedSubtext: Color = Color(0xFF5F6368),
    /** Something pressed or chosen (a finger on a row, the section in view). */
    val highlight: Color = Color(0xFF2E353D),
    /** What's playing and the main button. */
    val accent: Color = Color(0xFFE8EAED),
    val onAccent: Color = Color(0xFF202124),
    /** Anything live, and errors. */
    val live: Color = Color(0xFFE53935),
    /** Starting soon, and a row being moved. */
    val warning: Color = Color(0xFFFFB300),
    /** The Update button: the same green in every app, so it reads as the same thing. */
    val update: Color = Color(0xFF1ED760),
    val onUpdate: Color = Color.Black,
    /** Corners of rows, boxes and buttons. */
    val corner: Dp = 12.dp,
    val title: TextStyle = TextStyle(fontSize = 18.sp, fontWeight = FontWeight.Medium),
    val body: TextStyle = TextStyle(fontSize = 15.sp),
    val small: TextStyle = TextStyle(fontSize = 13.sp),
    /** Headings over groups ("TELEVISION"). */
    val label: TextStyle = TextStyle(fontSize = 16.sp, fontWeight = FontWeight.Black, letterSpacing = 2.sp),
)

val LocalTokens = staticCompositionLocalOf { Tokens() }
