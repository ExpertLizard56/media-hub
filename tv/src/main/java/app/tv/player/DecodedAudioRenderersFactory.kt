package app.tv.player

import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.annotation.OptIn
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.decoder.ffmpeg.FfmpegAudioRenderer
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.audio.AudioRendererEventListener
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.text.TextOutput
import androidx.media3.exoplayer.video.MediaCodecVideoRenderer
import androidx.media3.exoplayer.video.VideoRendererEventListener
import app.tv.BuildConfig
import app.tv.player.mpeg2.Mpeg2VideoRenderer

/**
 * Sound is always decoded here (the box has AC-3 and E-AC-3 decoders) and sent out as plain audio,
 * never passed through still encoded. Antenna channels are AC-3, and passed through, the box's
 * Dolby output was heard as choppy sound on channels whose stream arrived intact (Sep 30).
 *
 * [ownSoundDecoders]: also bring the app's own sound decoders (FFmpeg's, src/main/cpp/ffmpeg), for
 * the formats films come in that a device may have none for: TrueHD on every one, DTS on a phone.
 * [passThrough]: formats sent out still encoded where the HDMI output takes them (TrueHD on a
 * 2026 Onn 4K Pro with its lossless sound module), decoded as above where it doesn't.
 * [felVideo]: a disc's Dolby Vision is shown in full, through [FelAdapterFactory] ([Fel]).
 * [subtitlesLaterUs]: how much later than the file says its subtitles are shown.
 */
@OptIn(UnstableApi::class)
internal class DecodedAudioRenderersFactory(
    context: Context,
    private val ownSoundDecoders: Boolean = false,
    private val passThrough: Set<String> = emptySet(),
    private val felVideo: Boolean = false,
    private val subtitlesLaterUs: (() -> Long)? = null,
) : DefaultRenderersFactory(context) {
    override fun buildAudioSink(
        context: Context,
        enableFloatOutput: Boolean,
        enableAudioTrackPlaybackParams: Boolean,
    ): AudioSink = PcmOnlyAudioSink(
        super.buildAudioSink(context, enableFloatOutput, enableAudioTrackPlaybackParams)!!,
        passThrough,
    )

    /** The app's own decoders after the device's: used only for a format the device has none for. */
    override fun buildAudioRenderers(
        context: Context,
        extensionRendererMode: Int,
        mediaCodecSelector: MediaCodecSelector,
        enableDecoderFallback: Boolean,
        audioSink: AudioSink,
        eventHandler: Handler,
        eventListener: AudioRendererEventListener,
        out: ArrayList<Renderer>,
    ) {
        super.buildAudioRenderers(
            context,
            extensionRendererMode,
            mediaCodecSelector,
            enableDecoderFallback,
            audioSink,
            eventHandler,
            eventListener,
            out,
        )
        if (ownSoundDecoders) out.add(FfmpegAudioRenderer(eventHandler, eventListener, audioSink))
    }

    override fun buildTextRenderers(
        context: Context,
        output: TextOutput,
        outputLooper: Looper,
        extensionRendererMode: Int,
        out: ArrayList<Renderer>,
    ) {
        val subtitles = ArrayList<Renderer>()
        super.buildTextRenderers(context, output, outputLooper, extensionRendererMode, subtitles)
        out += if (subtitlesLaterUs == null) subtitles else subtitles.map { ShiftedTextRenderer(it, subtitlesLaterUs) }
    }

    /**
     * The app's own MPEG-2 decoder after the device's: used only where the device has none
     * (Mpeg2VideoRenderer). A test build can hide the device's (HIDE_DEVICE_MPEG2), to be
     * like a Samsung phone on the emulator or a box.
     */
    override fun buildVideoRenderers(
        context: Context,
        extensionRendererMode: Int,
        mediaCodecSelector: MediaCodecSelector,
        enableDecoderFallback: Boolean,
        eventHandler: Handler,
        eventListener: VideoRendererEventListener,
        allowedVideoJoiningTimeMs: Long,
        out: ArrayList<Renderer>,
    ) {
        val selector = if (!BuildConfig.HIDE_DEVICE_MPEG2) {
            mediaCodecSelector
        } else {
            MediaCodecSelector {
                    mime,
                    secure,
                    tunneling,
                ->
                if (mime == MimeTypes.VIDEO_MPEG2) {
                    emptyList()
                } else {
                    mediaCodecSelector.getDecoderInfos(
                        mime,
                        secure,
                        tunneling,
                    )
                }
            }
        }
        val first = out.size
        super.buildVideoRenderers(
            context,
            extensionRendererMode,
            selector,
            enableDecoderFallback,
            eventHandler,
            eventListener,
            allowedVideoJoiningTimeMs,
            out,
        )
        if (felVideo) {
            // The device's video decoders, made the same way but through the FEL player's adapter.
            val at = (first until out.size).first { out[it] is MediaCodecVideoRenderer }
            out[at] = FelVideoRenderer(
                MediaCodecVideoRenderer.Builder(context)
                    .setCodecAdapterFactory(FelAdapterFactory(codecAdapterFactory))
                    .setMediaCodecSelector(selector)
                    .setAllowedJoiningTimeMs(allowedVideoJoiningTimeMs)
                    .setEnableDecoderFallback(enableDecoderFallback)
                    .setEventHandler(eventHandler)
                    .setEventListener(eventListener)
                    .setMaxDroppedFramesToNotify(MAX_DROPPED_VIDEO_FRAME_COUNT_TO_NOTIFY),
            )
        }
        out.add(Mpeg2VideoRenderer(eventHandler, eventListener))
    }
}
