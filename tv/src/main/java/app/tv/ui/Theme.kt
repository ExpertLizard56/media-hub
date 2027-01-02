package app.tv.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import app.hub.ui.Tokens

// The app's colours and the channel list's text styles, in one place.

/** Second lines, numbers, hints: anything quieter than a title. */
internal val Dim = Color(0xFFB0BEC5)

/** The highlight: light, with dark text. Also the notice along the bottom. */
internal val FocusedBackground = Color(0xFFE8EAED)
internal val FocusedText = Color(0xFF202124)
internal val FocusedDim = Color(0xFF5F6368)

/** Guide boxes, event cards and dialogs at rest. */
internal val CardBackground = Color(0xFF1C2126)

/** A step lighter than [CardBackground], with a faint edge, so the details panel and sidebar read as their own panels. */
internal val DetailsBackground = Color(0xFF262C33)
internal val DetailsEdge = Color(0xFF3C444D)

/** Anything live: the now line down the guide, LIVE badges, the microphone while it listens. */
internal val LiveRed = Color(0xFFE53935)

/** Starting soon, and the outline on a row being moved in Reorder mode. */
internal val Amber = Color(0xFFFFB300)

/** Quiet badges (later, feed) and text field edges. */
internal val Slate = Color(0xFF455A64)

/** Favourites' heart. */
internal val HeartColor = Color(0xFFFF5C7A)

internal val TitleStyle = TextStyle(fontSize = 18.sp, fontWeight = FontWeight.Medium)

/** A channel name that wraps to two lines. */
internal val WrappedTitleStyle = TextStyle(fontSize = 17.sp, lineHeight = 19.sp, fontWeight = FontWeight.Medium)
internal val SubtitleStyle = TextStyle(fontSize = 13.sp)

/** An episode's number and title, above its plot. */
internal val EpisodeStyle = TextStyle(fontSize = 13.sp, fontWeight = FontWeight.Medium)

/** The channel number, or an upcoming event's time and day, at a row's left. */
internal val LeftStyle = TextStyle(fontSize = 16.sp, lineHeight = 20.sp)

/** The kit's colours (app.hub.ui), as this app has them. */
internal val TvTokens = Tokens(
    card = CardBackground, raised = DetailsBackground, edge = DetailsEdge, subtext = Dim, faint = Slate,
    focused = FocusedBackground, onFocused = FocusedText, onFocusedSubtext = FocusedDim,
    live = LiveRed, warning = Amber, title = TitleStyle,
)
