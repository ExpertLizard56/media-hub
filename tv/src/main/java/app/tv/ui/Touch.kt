package app.tv.ui

import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput

/**
 * A tap does what Select does, and a long press what holding Select does. TV Material's Button,
 * Surface and ListItem only answer the remote, so on a touch screen (the app on a phone, Oct 1) they
 * did nothing. The app's own rows use `clickable`, which
 * answers both already.
 */
fun Modifier.onTap(onLongPress: (() -> Unit)? = null, onTap: () -> Unit): Modifier = pointerInput(onTap, onLongPress) {
    detectTapGestures(onTap = { onTap() }, onLongPress = onLongPress?.let { action -> { action() } })
}

/**
 * A pop-up on a touch screen: a tap anywhere outside its box closes it, as Back does
 * (Nov 1). Goes on the pop-up's full-screen layer; the box itself takes [keepsTaps], so a tap on its
 * title or between its options doesn't count as outside.
 */
fun Modifier.tapOutsideCloses(onClose: () -> Unit): Modifier = onTap(onTap = onClose)

fun Modifier.keepsTaps(): Modifier = pointerInput(Unit) { detectTapGestures { } }
