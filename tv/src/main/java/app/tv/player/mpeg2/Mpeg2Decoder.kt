package app.tv.player.mpeg2

import android.view.Surface
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.util.UnstableApi
import androidx.media3.decoder.DecoderException
import androidx.media3.decoder.DecoderInputBuffer
import androidx.media3.decoder.SimpleDecoder
import androidx.media3.decoder.VideoDecoderOutputBuffer
import java.nio.ByteBuffer
import kotlin.math.roundToInt

/** The native MPEG-2 decoder (src/main/cpp), loaded the first time it's asked for. */
internal object Mpeg2Library {
    val isAvailable: Boolean by lazy {
        try {
            System.loadLibrary("tv_mpeg2")
            true
        } catch (_: UnsatisfiedLinkError) {
            false
        }
    }
}

@OptIn(UnstableApi::class)
internal class Mpeg2DecoderException(message: String) : DecoderException(message)

/**
 * MPEG-2 video decoded by libmpeg2 (mpeg2_jni.cc), for Mpeg2VideoRenderer. Pictures come out in
 * display order, which isn't the order they go in (B-pictures), so each input's time is kept in a
 * slot the decoder hands back with the picture it belongs to. Interlaced pictures (1080i, 480i) are
 * de-interlaced by libmpeg2 itself.
 */
@OptIn(UnstableApi::class)
internal class Mpeg2Decoder(format: Format) :
    SimpleDecoder<DecoderInputBuffer, VideoDecoderOutputBuffer, Mpeg2DecoderException>(
        // SimpleDecoder fills the arrays itself (createInputBuffer, createOutputBuffer).
        @Suppress("UNCHECKED_CAST") (arrayOfNulls<DecoderInputBuffer>(BUFFERS) as Array<DecoderInputBuffer>),
        @Suppress(
            "UNCHECKED_CAST",
        ) (arrayOfNulls<VideoDecoderOutputBuffer>(BUFFERS) as Array<VideoDecoderOutputBuffer>),
    ) {

    private var context: Long
    private var width = format.width.takeIf { it > 0 } ?: DEFAULT_WIDTH
    private var height = format.height.takeIf { it > 0 } ?: DEFAULT_HEIGHT
    private var stride = 0
    private val times = LongArray(SLOTS)
    private var nextSlot = 0

    @Volatile private var outputMode = C.VIDEO_OUTPUT_MODE_NONE

    init {
        if (!Mpeg2Library.isAvailable) throw Mpeg2DecoderException("The MPEG-2 decoder library didn't load")
        context = nativeInit(width, height)
        if (context == 0L) throw Mpeg2DecoderException("The MPEG-2 decoder didn't start (${width}x$height)")
        stride = nativeStride(context)
        setInitialInputBufferSize(format.maxInputSize.takeIf { it > 0 } ?: INPUT_BUFFER_SIZE)
    }

    override fun getName() = NAME

    override fun createInputBuffer() = DecoderInputBuffer(DecoderInputBuffer.BUFFER_REPLACEMENT_MODE_DIRECT)

    override fun createOutputBuffer() = VideoDecoderOutputBuffer { releaseOutputBuffer(it) }

    override fun createUnexpectedDecodeException(error: Throwable) =
        Mpeg2DecoderException("Unexpected decode error: $error")

    // One picture through the native decoder: decode, restart it when it says the picture is bigger,
    // and fill the output buffer. A split here would spread the decoder's return codes and the
    // buffer's state over several functions, with nothing gained.
    @Suppress("CyclomaticComplexMethod")
    override fun decode(
        inputBuffer: DecoderInputBuffer,
        outputBuffer: VideoDecoderOutputBuffer,
        reset: Boolean,
    ): Mpeg2DecoderException? {
        if (reset) nativeReset(context)
        val data = inputBuffer.data ?: return null
        val slot = nextSlot
        nextSlot = (nextSlot + 1) % SLOTS
        times[slot] = inputBuffer.timeUs

        // At most once, the pictures turn out bigger than the decoder was made for (or the channel's
        // size changes): made again at their size, and the same picture decoded again.
        for (attempt in 0..1) {
            outputBuffer.init(inputBuffer.timeUs, outputMode, null)
            val colorspace = if (height >=
                720
            ) {
                VideoDecoderOutputBuffer.COLORSPACE_BT709
            } else {
                VideoDecoderOutputBuffer.COLORSPACE_BT601
            }
            if (!outputBuffer.initForYuvFrame(width, height, stride, stride / 2, colorspace)) {
                return Mpeg2DecoderException("No room for a ${width}x$height picture")
            }
            val result = nativeDecode(context, data, data.limit(), slot, outputBuffer.data!!)
            when {
                result == NEEDS_REINIT && attempt == 0 -> {
                    val wantedWidth = nativeWantedWidth(context)
                    val wantedHeight = nativeWantedHeight(context)
                    if (!nativeReinit(context, wantedWidth, wantedHeight)) {
                        return Mpeg2DecoderException("The MPEG-2 decoder didn't restart (${wantedWidth}x$wantedHeight)")
                    }
                    width = wantedWidth
                    height = wantedHeight
                    stride = nativeStride(context)
                    data.rewind()
                }

                result == FATAL || result == NEEDS_REINIT -> return Mpeg2DecoderException(
                    "MPEG-2 decoding failed ($result)",
                )

                result == NO_PICTURE -> {
                    outputBuffer.shouldBeSkipped = true
                    return null
                }

                else -> {
                    outputBuffer.timeUs = times[result]
                    outputBuffer.shouldBeSkipped = !isAtLeastOutputStartTimeUs(outputBuffer.timeUs)
                    outputBuffer.format = inputBuffer.format
                    // Drawn at the coded width (kept here); the width reported to the player is the
                    // displayed one, so a 720x480 widescreen picture isn't shown squeezed.
                    outputBuffer.decoderPrivate = width.toLong()
                    val ratio = inputBuffer.format?.pixelWidthHeightRatio ?: 1f
                    if (ratio > 0f && ratio != 1f) outputBuffer.width = (width * ratio).roundToInt()
                    return null
                }
            }
        }
        return null
    }

    override fun release() {
        super.release()
        if (context != 0L) nativeClose(context)
        context = 0
    }

    fun setOutputMode(mode: Int) {
        outputMode = mode
    }

    fun renderToSurface(outputBuffer: VideoDecoderOutputBuffer, surface: Surface) {
        val picture = outputBuffer.data ?: return
        if (nativeRender(
                context,
                surface,
                picture,
                outputBuffer.decoderPrivate.toInt(),
                outputBuffer.height,
                outputBuffer.yStride,
            ) != 0
        ) {
            throw Mpeg2DecoderException("Couldn't draw the picture")
        }
    }

    companion object {
        const val NAME = "libmpeg2"

        /** As Media3's own software video decoders: enough to keep up, without holding more pictures than needed. */
        const val BUFFERS = 4

        /** More than the pictures that can be in the decoder at once. */
        const val SLOTS = 32

        /** A start; a bigger picture gets a bigger buffer. */
        const val INPUT_BUFFER_SIZE = 768 * 1024
        const val DEFAULT_WIDTH = 1920
        const val DEFAULT_HEIGHT = 1088

        // nativeDecode's answers besides a picture's slot (mpeg2_jni.cc).
        const val NO_PICTURE = -1
        const val NEEDS_REINIT = -2
        const val FATAL = -3

        @JvmStatic external fun nativeInit(width: Int, height: Int): Long

        @JvmStatic external fun nativeReinit(context: Long, width: Int, height: Int): Boolean

        @JvmStatic external fun nativeStride(context: Long): Int

        @JvmStatic external fun nativeWantedWidth(context: Long): Int

        @JvmStatic external fun nativeWantedHeight(context: Long): Int

        @JvmStatic external fun nativeDecode(context: Long, input: ByteBuffer, size: Int, slot: Int, out: ByteBuffer): Int

        @JvmStatic external fun nativeReset(context: Long)

        @JvmStatic external fun nativeClose(context: Long)

        @JvmStatic external fun nativeRender(
            context: Long,
            surface: Surface,
            picture: ByteBuffer,
            width: Int,
            height: Int,
            stride: Int,
        ): Int
    }
}
