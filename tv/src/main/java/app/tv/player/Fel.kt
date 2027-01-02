package app.tv.player

import android.media.MediaCodec
import android.os.Build
import androidx.annotation.Keep
import androidx.annotation.OptIn
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DecoderReuseEvaluation
import androidx.media3.exoplayer.mediacodec.ForwardingMediaCodecAdapter
import androidx.media3.exoplayer.mediacodec.MediaCodecAdapter
import androidx.media3.exoplayer.mediacodec.MediaCodecInfo
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.mediacodec.SynchronousMediaCodecAdapter
import androidx.media3.exoplayer.video.MediaCodecVideoRenderer
import app.hub.diagnostics.EventLog
import java.nio.ByteBuffer

/**
 * A 4K Blu-ray's Dolby Vision in full (profile 7 with its enhancement layer, FEL) on the 2026 Onn 4K Pro:
 * each picture's enhancement layer is taken out and given to the box's Dolby Vision core beside the base
 * layer's decoder, by Felo's FEL player (src/main/cpp/fel). Only with kushmint's Dolby Vision FEL module
 * on the box, which loads the kernel side and makes /dev/dvfel; without it [available] is false and a
 * disc's Dolby Vision plays as its HDR10 ([TitleExtractors]).
 */
@Keep
@OptIn(UnstableApi::class)
internal object Fel {
    private const val DEVICE = "jarvis2"

    val available: Boolean by lazy {
        if (Build.DEVICE != DEVICE) return@lazy false
        val loaded = runCatching { System.loadLibrary("feljni") }
        loaded.exceptionOrNull()?.let { EventLog.error("fel_library_missing", it) }
        val ready = loaded.isSuccess && nativeAvailable()
        EventLog.event("fel_available", "ready" to ready)
        ready
    }

    /** A disc's Dolby Vision, unencrypted, that this player can show in full. */
    fun handles(format: Format): Boolean {
        val codecs = format.codecs ?: return false
        return format.drmInitData == null && format.sampleMimeType == MimeTypes.VIDEO_DOLBY_VISION &&
            (codecs.startsWith("dvhe.07.") || codecs.startsWith("dvh1.07.")) && available
    }

    external fun nativeAvailable(): Boolean
    external fun nativeCreate(width: Int, height: Int): Long
    external fun nativePrepare(handle: Long, data: ByteBuffer, offset: Int, size: Int, levels: IntArray?): Int
    external fun nativeCommit(handle: Long, pts: Long): Int
    external fun nativeFlush(handle: Long)
    external fun nativeClose(handle: Long)

    /** What nativeCommit says the film's enhancement layer is (dvfelplay.h). */
    const val LAYER_MEL = 1
    const val LAYER_FEL = 2
}

/**
 * The device's video decoders, with two changes for a disc's Dolby Vision ([Fel.handles]): its decoder is
 * the box's own hardware Dolby Vision one, whatever profiles it lists (Media3 has no other for profile 7,
 * and the box doesn't list 7), and a decoder isn't kept across a change between FEL and anything else.
 */
@OptIn(UnstableApi::class)
internal class FelVideoRenderer(builder: MediaCodecVideoRenderer.Builder) : MediaCodecVideoRenderer(builder) {
    override fun getDecoderInfos(
        mediaCodecSelector: MediaCodecSelector,
        format: Format,
        requiresSecureDecoder: Boolean,
    ): List<MediaCodecInfo> {
        if (!requiresSecureDecoder && Fel.handles(format)) {
            return mediaCodecSelector.getDecoderInfos(MimeTypes.VIDEO_DOLBY_VISION, false, false)
                .filter { it.hardwareAccelerated }
        }
        return super.getDecoderInfos(mediaCodecSelector, format, requiresSecureDecoder)
    }

    override fun canReuseCodec(
        codecInfo: MediaCodecInfo,
        oldFormat: Format,
        newFormat: Format,
        isAdaptiveFormatChange: Boolean,
    ): DecoderReuseEvaluation {
        if (Fel.handles(oldFormat) != Fel.handles(newFormat)) {
            return DecoderReuseEvaluation(
                codecInfo.name,
                oldFormat,
                newFormat,
                DecoderReuseEvaluation.REUSE_RESULT_NO,
                DecoderReuseEvaluation.DISCARD_REASON_APP_OVERRIDE,
            )
        }
        return super.canReuseCodec(codecInfo, oldFormat, newFormat, isAdaptiveFormatChange)
    }
}

/** Gives a disc's Dolby Vision decoder to [FelAdapter]; every other decoder is made as before. */
@OptIn(UnstableApi::class)
internal class FelAdapterFactory(private val delegate: MediaCodecAdapter.Factory) : MediaCodecAdapter.Factory {
    override fun createAdapter(configuration: MediaCodecAdapter.Configuration): MediaCodecAdapter {
        if (!Fel.handles(configuration.format)) return delegate.createAdapter(configuration)
        check(configuration.codecInfo.mimeType == MimeTypes.VIDEO_DOLBY_VISION)
        val format = configuration.format
        val adapter = SynchronousMediaCodecAdapter.Factory().createAdapter(configuration)
        try {
            return FelAdapter(adapter, Fel.nativeCreate(format.width, format.height), "${format.width}x${format.height}")
        } catch (failure: Throwable) {
            adapter.release()
            throw failure
        }
    }
}

/**
 * Each picture's data goes through the FEL player before the decoder: the base layer, with its Dolby
 * Vision data, goes on to the decoder, and the enhancement layer is paired with it once it's in.
 */
@OptIn(UnstableApi::class)
private class FelAdapter(
    delegate: MediaCodecAdapter,
    private var handle: Long,
    private val size: String,
) : ForwardingMediaCodecAdapter(delegate) {
    private var told = false

    @Synchronized
    override fun queueInputBuffer(index: Int, offset: Int, size: Int, presentationTimeUs: Long, flags: Int) {
        val sample = size > 0 && flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0
        try {
            val bytes = if (sample) {
                Fel.nativePrepare(handle, checkNotNull(getInputBuffer(index)), offset, size, null)
            } else {
                size
            }
            super.queueInputBuffer(index, offset, bytes, presentationTimeUs, flags)
            // The enhancement layer is paired only once the base layer's picture is in the decoder.
            if (sample) tell(Fel.nativeCommit(handle, presentationTimeUs))
        } catch (failure: Exception) {
            Fel.nativeFlush(handle)
            EventLog.error("dolby_vision_fel_failed", failure, "size" to this.size)
            throw failure
        }
    }

    /** Once per film: whether its enhancement layer is a full one (FEL) or the lighter kind (MEL). */
    private fun tell(layer: Int) {
        if (told || layer == 0) return
        told = true
        EventLog.event("dolby_vision_fel", "size" to size, "layer" to if (layer == Fel.LAYER_FEL) "fel" else "mel")
    }

    @Synchronized
    override fun flush() {
        super.flush()
        Fel.nativeFlush(handle)
    }

    @Synchronized
    override fun release() {
        try {
            super.release()
        } finally {
            if (handle != 0L) Fel.nativeClose(handle)
            handle = 0L
        }
    }
}
