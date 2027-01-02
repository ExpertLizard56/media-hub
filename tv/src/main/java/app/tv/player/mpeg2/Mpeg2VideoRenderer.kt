package app.tv.player.mpeg2

import android.os.Handler
import android.view.Surface
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.decoder.CryptoConfig
import androidx.media3.decoder.VideoDecoderOutputBuffer
import androidx.media3.exoplayer.RendererCapabilities
import androidx.media3.exoplayer.video.DecoderVideoRenderer
import androidx.media3.exoplayer.video.VideoRendererEventListener

/**
 * Antenna channels' MPEG-2 video, decoded by the app itself (Mpeg2Decoder) on devices that have no
 * MPEG-2 decoder of their own: a Samsung phone played antenna channels' sound over a black
 * picture (Oct 3). It's listed after the device's own video renderer (LivePlayer), so a device
 * that can decode MPEG-2 (the Onn boxes, in hardware) still does.
 */
@OptIn(UnstableApi::class)
internal class Mpeg2VideoRenderer(eventHandler: Handler?, eventListener: VideoRendererEventListener?) :
    DecoderVideoRenderer(ALLOWED_JOINING_MS, eventHandler, eventListener, MAX_DROPPED_FRAMES_TO_NOTIFY) {

    private var decoder: Mpeg2Decoder? = null

    override fun getName() = "Mpeg2VideoRenderer"

    override fun supportsFormat(format: Format): Int = when {
        format.sampleMimeType != MimeTypes.VIDEO_MPEG2 || !Mpeg2Library.isAvailable ->
            RendererCapabilities.create(C.FORMAT_UNSUPPORTED_TYPE)

        format.cryptoType != C.CRYPTO_TYPE_NONE -> RendererCapabilities.create(C.FORMAT_UNSUPPORTED_DRM)

        else -> RendererCapabilities.create(
            C.FORMAT_HANDLED,
            RendererCapabilities.ADAPTIVE_SEAMLESS,
            RendererCapabilities.TUNNELING_NOT_SUPPORTED,
        )
    }

    override fun createDecoder(format: Format, cryptoConfig: CryptoConfig?) = Mpeg2Decoder(format).also { decoder = it }

    override fun renderOutputBufferToSurface(outputBuffer: VideoDecoderOutputBuffer, surface: Surface) {
        val decoder = decoder ?: throw Mpeg2DecoderException("No decoder to draw with")
        decoder.renderToSurface(outputBuffer, surface)
        outputBuffer.release()
    }

    override fun setDecoderOutputMode(outputMode: Int) {
        decoder?.setOutputMode(outputMode)
    }

    private companion object {
        /** As Media3's own: how long to keep showing video while joining. */
        const val ALLOWED_JOINING_MS = 5_000L
        const val MAX_DROPPED_FRAMES_TO_NOTIFY = 50
    }
}
