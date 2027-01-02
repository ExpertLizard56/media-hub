package app.tv.player

import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ForwardingRenderer
import androidx.media3.exoplayer.Renderer

/** Media3's subtitles, shown [laterUs] after the time the file gives them (before it, if negative). */
@OptIn(UnstableApi::class)
internal class ShiftedTextRenderer(subtitles: Renderer, private val laterUs: () -> Long) : ForwardingRenderer(subtitles) {
    override fun render(positionUs: Long, elapsedRealtimeUs: Long) = super.render(positionUs - laterUs(), elapsedRealtimeUs)
}
