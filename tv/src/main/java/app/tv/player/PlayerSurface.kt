package app.tv.player

import android.content.Context
import android.graphics.Typeface
import android.view.SurfaceView
import android.view.accessibility.CaptioningManager
import androidx.annotation.OptIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.CaptionStyleCompat
import androidx.media3.ui.PlayerView
import androidx.media3.ui.SubtitleView

/**
 * Video output for [LivePlayer], so UI code never imports Media3. The app has one for channels (MainActivity):
 * full screen while watching, the small picture otherwise. Resized rather than replaced, so the
 * picture never blinks.
 */
@OptIn(UnstableApi::class)
@Composable
fun PlayerSurface(player: LivePlayer, modifier: Modifier = Modifier) {
    // A new view, and so a new surface, whenever the player asks for one (LivePlayer.surfaceGeneration).
    val generation by player.surfaceGeneration.collectAsState()
    key(generation) {
        AndroidView(
            modifier = modifier,
            factory = { context ->
                PlayerView(context).apply {
                    useController = false
                    resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
                    keepScreenOn = true
                    isFocusable = false
                    this.player = player.exoPlayer
                }
            },
            onRelease = { it.player = null },
        )
    }
}

/** Subtitles this far up, as a part of the picture's height, clear the controls along the bottom. */
private const val RAISED_SUBTITLES = 0.27f

/**
 * Video output for On Demand's [TitlePlayer], with its subtitles, [raised] while the controls are
 * under them and as big as [subtitleSize]. The screen may sleep while it's [paused].
 */
@OptIn(UnstableApi::class)
@Composable
fun TitleSurface(
    player: TitlePlayer,
    paused: Boolean,
    raised: Boolean,
    subtitleSize: SubtitleSize,
    modifier: Modifier = Modifier,
) {
    key(player) {
        AndroidView(
            modifier = modifier,
            factory = { context ->
                PlayerView(context).apply {
                    useController = false
                    resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
                    isFocusable = false
                    this.player = player.exoPlayer
                    subtitleView?.let(::styleSubtitles)
                    (videoSurfaceView as? SurfaceView)?.let(player::attach)
                }
            },
            update = {
                it.keepScreenOn = !paused
                it.subtitleView?.setFractionalTextSize(
                    SubtitleView.DEFAULT_TEXT_SIZE_FRACTION * subtitleSize.scale * ownSubtitleScale(it.context),
                )
                it.subtitleView?.setBottomPaddingFraction(
                    if (raised) RAISED_SUBTITLES else SubtitleView.DEFAULT_BOTTOM_PADDING_FRACTION,
                )
            },
            onRelease = {
                player.detach()
                it.player = null
            },
        )
    }
}

private fun captions(context: Context): CaptioningManager? =
    context.getSystemService(CaptioningManager::class.java)?.takeIf { it.isEnabled }

/** The size set in the device's own caption settings, if they're on. */
private fun ownSubtitleScale(context: Context): Float = captions(context)?.fontScale ?: 1f

/**
 * White letters with a black edge, as discs have them, instead of Android's white on black boxes. The
 * device's own caption settings are kept to where they're on. A file's colours and slants are kept, but not
 * its letter sizes, or the size chosen here would do nothing.
 */
@OptIn(UnstableApi::class)
private fun styleSubtitles(view: SubtitleView) {
    view.setApplyEmbeddedFontSizes(false)
    view.setStyle(
        captions(view.context)?.let { CaptionStyleCompat.createFromCaptionStyle(it.userStyle) } ?: CaptionStyleCompat(
            android.graphics.Color.WHITE,
            android.graphics.Color.TRANSPARENT,
            android.graphics.Color.TRANSPARENT,
            CaptionStyleCompat.EDGE_TYPE_OUTLINE,
            android.graphics.Color.BLACK,
            Typeface.DEFAULT_BOLD,
        ),
    )
}
