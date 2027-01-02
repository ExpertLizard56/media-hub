package app.tv.player

import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.ForwardingAudioSink

/**
 * Takes decoded sound only, so an encoded stream (AC-3) goes through a decoder first. The formats in
 * [passThrough] may also come in still encoded, but only where the sink below says the HDMI output
 * takes them; anywhere else they're decoded like the rest.
 */
internal class PcmOnlyAudioSink(
    sink: AudioSink,
    private val passThrough: Set<String> = emptySet(),
) : ForwardingAudioSink(sink) {
    override fun supportsFormat(format: Format) = format.allowed() && super.supportsFormat(format)

    override fun getFormatSupport(format: Format) = if (format.allowed()) {
        super.getFormatSupport(
            format,
        )
    } else {
        AudioSink.SINK_FORMAT_UNSUPPORTED
    }

    private fun Format.allowed() = sampleMimeType == MimeTypes.AUDIO_RAW || sampleMimeType in passThrough
}
