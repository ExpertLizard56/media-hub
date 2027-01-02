package app.tv.player

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import java.util.Locale

/** A sound or subtitle track of the file playing, for the player's menus. */
data class TitleTrack(val id: String, val name: String, val selected: Boolean, val playable: Boolean)

/** What there is to choose between; no subtitle selected means they're off. */
data class TitleTracks(val audio: List<TitleTrack> = emptyList(), val subtitles: List<TitleTrack> = emptyList())

/** How big subtitles are: [scale] times Android's usual size. */
enum class SubtitleSize(val label: String, val scale: Float) {
    SMALL("Small", 0.75f),
    MEDIUM("Medium", 1f),
    LARGE("Large", 1.3f),
    LARGEST("Largest", 1.7f),
}

/** "English, Dolby Digital Plus 5.1": what tells a file's tracks apart, and its own label if it adds something. */
internal fun trackName(format: Format, number: Int): String {
    val language = format.language?.takeIf { it != C.LANGUAGE_UNDETERMINED }
        ?.let { Locale.forLanguageTag(it).displayLanguage.ifBlank { it } }
    val sound = listOfNotNull(
        codecName(format),
        when (format.channelCount) {
            Format.NO_VALUE -> null
            1 -> "mono"
            2 -> "stereo"
            6 -> "5.1"
            8 -> "7.1"
            else -> "${format.channelCount} channels"
        },
    ).joinToString(" ").ifBlank { null }
    val label = format.label?.takeIf { it.isNotBlank() && !it.equals(language, ignoreCase = true) }
    val forced = "forced".takeIf { format.selectionFlags and C.SELECTION_FLAG_FORCED != 0 && label?.contains("forced", true) != true }
    return listOfNotNull(language, sound, label, forced).joinToString(", ").ifBlank { "Track $number" }
}

/** The sound format as people know it; null for a subtitle, or one with no such name. */
internal fun codecName(format: Format): String? = when (format.sampleMimeType) {
    MimeTypes.AUDIO_TRUEHD -> "Dolby TrueHD"
    MimeTypes.AUDIO_E_AC3, MimeTypes.AUDIO_E_AC3_JOC -> "Dolby Digital Plus"
    MimeTypes.AUDIO_AC3 -> "Dolby Digital"
    MimeTypes.AUDIO_AC4 -> "Dolby AC-4"
    MimeTypes.AUDIO_DTS -> "DTS"
    MimeTypes.AUDIO_DTS_HD, MimeTypes.AUDIO_DTS_EXPRESS -> "DTS-HD"
    MimeTypes.AUDIO_DTS_X -> "DTS:X"
    MimeTypes.AUDIO_AAC -> "AAC"
    MimeTypes.AUDIO_FLAC -> "FLAC"
    MimeTypes.AUDIO_OPUS -> "Opus"
    MimeTypes.AUDIO_MPEG -> "MP3"
    MimeTypes.VIDEO_H265 -> "HEVC"
    MimeTypes.VIDEO_H264 -> "H.264"
    MimeTypes.VIDEO_AV1 -> "AV1"
    MimeTypes.VIDEO_DOLBY_VISION -> "Dolby Vision"
    else -> null
}
