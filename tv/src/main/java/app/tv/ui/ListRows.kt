package app.tv.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorProducer
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Button
import androidx.tv.material3.Icon
import app.hub.ui.selectKeys

/**
 * An event as one card across the row: when (the start time, or a LIVE / FEED badge), the logo,
 * the event and where it's from, and on the right how long until it starts or since it started.
 * Drawn as cheaply as the channel rows.
 */
@Composable
internal fun EventRow(
    row: ChannelRow,
    card: EventCard,
    modifier: Modifier,
    moving: Boolean,
    onLongClick: () -> Unit,
    onClick: () -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    val fg = ColorProducer { if (focused) FocusedText else Color.White }
    val dim = ColorProducer { if (focused) FocusedDim else Dim }
    val upcoming = card.badgeKind == BadgeKind.SOON || card.badgeKind == BadgeKind.LATER
    val left = remember(row) {
        buildAnnotatedString {
            append(row.leftTop)
            row.leftBottom?.let { withStyle(SpanStyle(fontSize = 14.sp)) { append("\n" + it) } }
        }
    }
    Row(
        modifier
            .clearAndSetSemantics {
                contentDescription = listOfNotNull(
                    row.title,
                    row.subtitle,
                    card.badge,
                    card.line1,
                    card.line2,
                ).joinToString(", ")
                role = Role.Button
                onClick {
                    onClick()
                    true
                }
            }
            .onFocusChanged { focused = it.isFocused }
            .drawBehind {
                drawRoundRect(
                    if (focused) FocusedBackground else CardBackground,
                    cornerRadius = CornerRadius(12.dp.toPx()),
                )
            }
            .drawWithContent {
                drawContent()
                if (moving) drawRoundRect(Amber, cornerRadius = CornerRadius(12.dp.toPx()), style = Stroke(3.dp.toPx()))
            }
            .selectKeys(onClick, onLongClick)
            // A long press on a touch screen is Select held (Oct 3: it only worked upright).
            .combinedClickable(onLongClick = onLongClick, onClick = onClick)
            .padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.width(72.dp)) {
            if (upcoming) BasicText(left, style = LeftStyle, color = dim) else Badge(card)
        }
        ChannelIcon(row.channel)
        Spacer(Modifier.width(16.dp))
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                BasicText(
                    row.title,
                    Modifier.weight(1f, fill = false),
                    style = TitleStyle,
                    color = fg,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (row.favorite) FavoriteHeart()
            }
            row.subtitle?.let {
                BasicText(
                    it,
                    style = SubtitleStyle,
                    color = dim,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Spacer(Modifier.width(16.dp))
        if (upcoming) {
            Badge(card)
        } else {
            BasicText(
                listOfNotNull(card.line1, card.line2).joinToString(" · "),
                style = SubtitleStyle,
                color = dim,
                maxLines = 1,
            )
        }
    }
}

@Composable
internal fun Badge(card: EventCard) {
    val (background, text) = when (card.badgeKind) {
        BadgeKind.LIVE -> LiveRed to Color.White
        BadgeKind.SOON -> Amber to FocusedText
        BadgeKind.LATER, BadgeKind.FEED -> Slate to Color.White
    }
    BasicText(
        card.badge,
        Modifier.background(background, RoundedCornerShape(4.dp)).padding(horizontal = 8.dp, vertical = 3.dp),
        style = BadgeStyle,
        color = { text },
    )
}

private val BadgeStyle = TextStyle(fontSize = 12.sp, fontWeight = FontWeight.Bold, letterSpacing = 0.5.sp)

/**
 * One channel-list row. Deliberately plain: the TV ListItem animated scale, colour and glow on every
 * focus change, and with an accessibility service on (Projectivy and button remappers use one)
 * Compose also rebuilt a dozen semantics nodes per row every frame. Measured on the Onn box
 * (Sep 27) this left nearly every scrolling frame over budget. So: a static highlight, and the
 * whole row is a single accessibility node carrying its full description.
 */
@Composable
internal fun ChannelListRow(
    row: ChannelRow,
    modifier: Modifier,
    moving: Boolean,
    onLongClick: () -> Unit,
    onClick: () -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    val description = listOfNotNull(
        row.title,
        row.leftTop.takeIf { row.leftBottom != null },
        row.leftBottom,
        row.subtitle,
    )
        .joinToString(", ")
    // Focus only changes colours, and they are read at draw time (drawBehind, ColorProducer), so
    // moving the highlight repaints two rows without recomposing or re-laying out anything.
    val fg = ColorProducer { if (focused) FocusedText else Color.White }
    val dim = ColorProducer { if (focused) FocusedDim else Dim }
    val left = remember(row) {
        buildAnnotatedString {
            append(row.leftTop)
            row.leftBottom?.let { withStyle(SpanStyle(fontSize = 14.sp)) { append("\n" + it) } }
        }
    }
    Row(
        modifier
            .clearAndSetSemantics {
                contentDescription = description
                role = Role.Button
                onClick {
                    onClick()
                    true
                }
            }
            .fillMaxWidth()
            .onFocusChanged { focused = it.isFocused }
            .drawBehind { if (focused) drawRoundRect(FocusedBackground, cornerRadius = CornerRadius(12.dp.toPx())) }
            .drawWithContent {
                drawContent()
                if (moving) drawRoundRect(Amber, cornerRadius = CornerRadius(12.dp.toPx()), style = Stroke(3.dp.toPx()))
            }
            .selectKeys(onClick, onLongClick)
            // A long press on a touch screen is Select held (Oct 3: it only worked upright).
            .combinedClickable(onLongClick = onLongClick, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        BasicText(left, Modifier.width(56.dp), style = LeftStyle, color = dim)
        ChannelIcon(row.channel)
        Spacer(Modifier.width(16.dp))
        Column {
            // The whole name: wraps onto a second line when there is no line under it.
            Row(verticalAlignment = Alignment.CenterVertically) {
                BasicText(
                    row.title,
                    Modifier.weight(1f, fill = false),
                    style = if (row.subtitleInList == null) WrappedTitleStyle else TitleStyle,
                    color = fg,
                    maxLines = if (row.subtitleInList == null) 3 else 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (row.favorite) FavoriteHeart()
            }
            row.subtitleInList?.let {
                BasicText(
                    it,
                    style = SubtitleStyle,
                    color = dim,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

/** Next to a favourite's name, wherever it's listed. */
@Composable
private fun FavoriteHeart() {
    Icon(
        Icons.Filled.Favorite,
        contentDescription = "Favorite",
        tint = HeartColor,
        modifier = Modifier.padding(start = 8.dp).size(18.dp),
    )
}
