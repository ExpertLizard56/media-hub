package app.tv.ui

import android.view.WindowManager
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.ClipOp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.DialogWindowProvider
import app.hub.ui.LocalUpright
import app.tv.player.LivePlayer
import app.tv.player.PlayerStatus

/*
 * The small picture (Sep 30): Back from a channel goes to the guide with the channel
 * still on, small, at the top right; the same spot on search, the channel pop-ups and Lineup.
 *
 * There is one video window for the whole app (MainActivity), under every screen: full screen while
 * watching, the small picture otherwise. It never moves to another window, so nothing flashes: a
 * screen keeps the small picture's space clear ([MiniPlayerSpace]), and a pop-up dims the screen
 * itself, leaving the picture's spot out ([SmallPictureScrim]). The picture's rounded corners and
 * its label are drawn over it ([MiniPlayerFrame]).
 */

/** The small picture's place on screen: from the top right corner, where the guide's margins put it; upright, across the top. */
@Composable
fun BoxScope.miniPlayerSpot(modifier: Modifier = Modifier) = if (LocalUpright.current) {
    modifier.align(Alignment.TopStart).fillMaxWidth().aspectRatio(16f / 9f)
} else {
    modifier
        .align(Alignment.TopEnd)
        .padding(top = MiniPlayerTop, end = MiniPlayerEnd)
        .size(MiniPlayerWidth, MiniPlayerHeight)
}

/**
 * Drawn over the small picture: rounded corners (the screen's black over the video's square ones),
 * an edge, and "Tuning…" or trouble. No channel label (Sep 30).
 */
@Composable
fun BoxScope.MiniPlayerFrame(player: LivePlayer) {
    val status by player.status.collectAsState()
    val upright = LocalUpright.current
    Box(miniPlayerSpot()) {
        // Upright it runs edge to edge: square corners, no edge.
        if (!upright) {
            Canvas(Modifier.fillMaxSize()) {
                val radius = MiniPlayerCorner.toPx()
                val corners = Path().apply {
                    fillType = PathFillType.EvenOdd
                    addRect(Rect(Offset.Zero, size))
                    addRoundRect(RoundRect(0f, 0f, size.width, size.height, CornerRadius(radius)))
                }
                drawPath(corners, Color.Black)
                drawRoundRect(DetailsEdge, cornerRadius = CornerRadius(radius), style = Stroke(1.dp.toPx()))
            }
        }
        when (status) {
            PlayerStatus.Starting, PlayerStatus.Buffering -> MiniNote("Tuning…", Modifier.align(Alignment.Center))
            is PlayerStatus.Failed -> MiniNote("Can't play this channel", Modifier.align(Alignment.Center))
            else -> {}
        }
    }
}

/**
 * A pop-up's dimming of the screen behind it, with the small picture left out so it stays bright.
 * Call first thing inside the pop-up's Dialog: it turns the window's own dimming off.
 */
@Composable
fun SmallPictureScrim(smallPicture: Boolean) {
    (LocalView.current.parent as? DialogWindowProvider)?.window?.apply {
        setDimAmount(0f)
        // The on-screen keyboard makes room rather than sliding the pop-up (and the hole) up.
        setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
    }
    // The main screen keeps clear of a phone's bars; if this window reaches under them, so must the hole.
    val insets = ScreenInsets
    val upright = LocalUpright.current
    Canvas(Modifier.fillMaxSize()) {
        if (!smallPicture) {
            drawRect(Scrim)
            return@Canvas
        }
        if (upright) {
            // The picture across the top.
            val left = insets.getLeft(this, layoutDirection).toFloat()
            val right = size.width - insets.getRight(this, layoutDirection)
            val top = insets.getTop(this).toFloat()
            clipRect(
                left,
                top,
                right,
                top + (right - left) * 9f / 16f,
                ClipOp.Difference,
            ) { drawRect(Scrim, size = Size(size.width, size.height)) }
            return@Canvas
        }
        val width = MiniPlayerWidth.toPx()
        val left = size.width - insets.getRight(this, layoutDirection) - MiniPlayerEnd.toPx() - width
        val top = insets.getTop(this) + MiniPlayerTop.toPx()
        val hole = Path().apply {
            addRoundRect(
                RoundRect(
                    left,
                    top,
                    left + width,
                    top + MiniPlayerHeight.toPx(),
                    CornerRadius(MiniPlayerCorner.toPx()),
                ),
            )
        }
        clipPath(hole, ClipOp.Difference) { drawRect(Scrim, size = Size(size.width, size.height)) }
    }
}

@Composable
private fun MiniNote(text: String, modifier: Modifier) {
    BasicText(
        text,
        style = MiniLabelStyle,
        color = { Color.White },
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = modifier
            .background(MiniLabelBackground, RoundedCornerShape(6.dp))
            .padding(horizontal = 8.dp, vertical = 3.dp),
    )
}

/** A phone's status and navigation bars and camera cutout; nothing on a TV. */
internal val ScreenInsets: WindowInsets
    @Composable get() = WindowInsets.systemBars.union(WindowInsets.displayCutout)

/** 16:9, a little over a quarter of the screen across. */
internal val MiniPlayerWidth = 272.dp
internal val MiniPlayerHeight = 153.dp
internal val MiniPlayerTop = 24.dp
internal val MiniPlayerEnd = 32.dp

/** Between the small picture and what's beside it. */
internal val MiniPlayerGap = 12.dp

/** The width a screen keeps clear on the right for the small picture. */
internal val MiniPlayerSpace = MiniPlayerEnd + MiniPlayerWidth + MiniPlayerGap
private val MiniPlayerCorner = 12.dp

/** A pop-up's dimming, as Android's own. */
private val Scrim = Color(0x99000000)
private val MiniLabelStyle = TextStyle(fontSize = 13.sp, fontWeight = FontWeight.Medium)
private val MiniLabelBackground = Color(0xCC101418)
