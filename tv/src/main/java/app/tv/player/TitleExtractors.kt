package app.tv.player

import android.content.Context
import android.hardware.display.DisplayManager
import android.media.MediaCodecInfo.CodecProfileLevel
import android.net.Uri
import android.view.Display
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.mediacodec.MediaCodecUtil
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.ForwardingExtractor
import androidx.media3.extractor.ForwardingExtractorOutput
import androidx.media3.extractor.ForwardingExtractorsFactory
import androidx.media3.extractor.ForwardingTrackOutput
import androidx.media3.extractor.TrackOutput
import androidx.media3.extractor.ts.DefaultTsPayloadReaderFactory
import androidx.media3.extractor.ts.TsExtractor

/** On a picture's format ([Format.customData]): a disc's Dolby Vision, given to the player as its HDR10. */
internal const val DOLBY_VISION_AS_HDR10 = "dolby_vision_as_hdr10"

/** How much of a Blu-ray's stream file is looked through for its length: its times can be far apart. */
private const val TS_SEARCH_PACKETS = 1_500

/**
 * How On Demand's files are taken apart: Media3's way, with three things films need.
 * - A Blu-ray's own stream files (.m2ts) are read ([M2tsExtractor]), and their DTS sound, which is marked in
 *   a way that's ignored unless asked for.
 * - A disc's Dolby Vision (profile 7) that this device can't show is played as the HDR10 inside it; with
 *   the FEL player ([Fel]) it's left as it is and shown in full.
 * - The times of the first pictures, for [FrameRateMatch]: most films don't say their rate.
 *
 * [onRate] and [onPictureTime] are called on the loading thread; [onStart] when reading starts at a new place.
 */
@OptIn(UnstableApi::class)
internal class TitleExtractors(
    private val context: Context,
    private val onStart: () -> Unit,
    private val onRate: (Float) -> Unit,
    private val onPictureTime: (Long) -> Unit,
) : ForwardingExtractorsFactory(
    DefaultExtractorsFactory()
        .setTsExtractorFlags(DefaultTsPayloadReaderFactory.FLAG_ENABLE_HDMV_DTS_AUDIO_STREAMS)
        .setTsExtractorTimestampSearchBytes(TS_SEARCH_PACKETS * TsExtractor.TS_PACKET_SIZE),
) {
    private val showsDiscDolbyVision by lazy { showsDiscDolbyVision(context) }

    override fun createExtractors(): Array<Extractor> = wrap(super.createExtractors())

    override fun createExtractors(uri: Uri, responseHeaders: Map<String, List<String>>): Array<Extractor> =
        wrap(super.createExtractors(uri, responseHeaders))

    private fun wrap(extractors: Array<Extractor>) = Array<Extractor>(extractors.size) { 
        val extractor = extractors[it]
        Reader(if (extractor is TsExtractor) M2tsExtractor(extractor) else extractor)
    }

    private inner class Reader(extractor: Extractor) : ForwardingExtractor(extractor) {
        override fun init(output: ExtractorOutput) {
            onStart()
            super.init(Output(output))
        }

        override fun seek(position: Long, timeUs: Long) {
            onStart()
            super.seek(position, timeUs)
        }
    }

    private inner class Output(output: ExtractorOutput) : ForwardingExtractorOutput(output) {
        /** The picture whose times are told: the first, where a file has two. */
        private var picture: Int? = null

        override fun track(id: Int, type: Int): TrackOutput {
            val track = super.track(id, type)
            if (type != C.TRACK_TYPE_VIDEO) return track
            if (picture == null) picture = id
            return Picture(track, timed = picture == id)
        }
    }

    private inner class Picture(track: TrackOutput, private val timed: Boolean) : ForwardingTrackOutput(track) {
        override fun format(format: Format) {
            if (timed && format.frameRate > 0) onRate(format.frameRate)
            super.format(if (isDiscDolbyVision(format) && !showsDiscDolbyVision) asHdr10(format) else format)
        }

        override fun sampleMetadata(timeUs: Long, flags: Int, size: Int, offset: Int, cryptoData: TrackOutput.CryptoData?) {
            if (timed) onPictureTime(timeUs)
            super.sampleMetadata(timeUs, flags, size, offset, cryptoData)
        }
    }
}

/**
 * Profile 7, only found on 4K Blu-rays and full copies of them: an HDR10 picture with Dolby Vision's
 * additions beside it, which players without it skip. Media3 has no way back from this one by itself, as it
 * has from profile 8. (Profile 5 has no ordinary picture inside: its colours would be wrong.)
 */
@OptIn(UnstableApi::class)
private fun isDiscDolbyVision(format: Format): Boolean =
    format.sampleMimeType == MimeTypes.VIDEO_DOLBY_VISION && format.codecs.orEmpty().let { it.startsWith("dvhe.07") || it.startsWith("dvh1.07") }

@OptIn(UnstableApi::class)
private fun asHdr10(format: Format): Format = format.buildUpon()
    .setSampleMimeType(MimeTypes.VIDEO_H265)
    .setCodecs(null)
    .setCustomData(DOLBY_VISION_AS_HDR10)
    .build()

/**
 * Whether this device has a screen for Dolby Vision and a way to show profile 7: a decoder for it, or the
 * FEL player ([Fel], the 2026 Onn 4K Pro with kushmint's module).
 */
@OptIn(UnstableApi::class)
@Suppress("DEPRECATION") // Its replacement needs Android 14.
private fun showsDiscDolbyVision(context: Context): Boolean {
    val screen = context.getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY)
    if (screen?.hdrCapabilities?.supportedHdrTypes?.contains(Display.HdrCapabilities.HDR_TYPE_DOLBY_VISION) != true) return false
    val decoders = MediaCodecUtil.getDecoderInfos(MimeTypes.VIDEO_DOLBY_VISION, /* secure = */ false, /* tunneling = */ false)
    // The FEL player uses the box's hardware Dolby Vision decoder whatever profiles it lists (FelVideoRenderer).
    if (Fel.available && decoders.any { it.hardwareAccelerated }) return true
    return decoders.any { decoder -> decoder.profileLevels.any { it.profile == CodecProfileLevel.DolbyVisionProfileDvheDtb } }
}
