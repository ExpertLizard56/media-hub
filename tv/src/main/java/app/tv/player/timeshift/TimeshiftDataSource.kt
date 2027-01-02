package app.tv.player.timeshift

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorInput
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.ForwardingExtractorOutput
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.SeekPoint
import java.io.RandomAccessFile

/**
 * The player's view of a [TimeshiftRecording]: reads from anywhere in it, and at the live edge
 * waits for the next bytes as they arrive (up to [STALL_MS], as the stream's own read timeout was).
 */
@OptIn(UnstableApi::class)
class TimeshiftDataSource(private val recording: TimeshiftRecording) : BaseDataSource(/* isNetwork = */ false) {
    private var uri: Uri? = null
    private var position = 0L
    private var file: RandomAccessFile? = null
    private var fileChunk = -1L

    override fun open(dataSpec: DataSpec): Long {
        transferInitializing(dataSpec)
        uri = dataSpec.uri
        position = dataSpec.position
        recording.ensureRunning()
        transferStarted(dataSpec)
        return C.LENGTH_UNSET.toLong()
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        val available = recording.available(position, STALL_MS)
        val chunk = position / TimeshiftRecording.CHUNK_BYTES
        if (chunk != fileChunk) {
            file?.close()
            file = RandomAccessFile(recording.chunkFile(chunk), "r")
            fileChunk = chunk
        }
        val source = file!!
        source.seek(position % TimeshiftRecording.CHUNK_BYTES)
        val read = source.read(buffer, offset, minOf(length, available))
        if (read > 0) {
            position += read
            bytesTransferred(read)
        }
        return read
    }

    override fun getUri(): Uri? = uri

    override fun close() {
        file?.close()
        file = null
        fileChunk = -1
        if (uri != null) {
            uri = null
            transferEnded()
        }
    }

    private companion object {
        const val STALL_MS = 8_000L
    }
}

/**
 * The TS extractor, with the recording's keyframes as its seek map: without one, a stream of
 * unknown length can't be seeked at all.
 */
@OptIn(UnstableApi::class)
class TimeshiftExtractor(private val ts: Extractor, private val recording: TimeshiftRecording) : Extractor by ts {
    override fun init(output: ExtractorOutput) {
        ts.init(object : ForwardingExtractorOutput(output) {
            override fun seekMap(seekMap: SeekMap) = output.seekMap(KeyframeSeekMap(recording))
        })
    }

    override fun read(input: ExtractorInput, seekPosition: PositionHolder): Int = ts.read(input, seekPosition)
}

@OptIn(UnstableApi::class)
private class KeyframeSeekMap(private val recording: TimeshiftRecording) : SeekMap {
    override fun isSeekable() = true

    // Unknown: it's still being recorded.
    override fun getDurationUs() = C.TIME_UNSET

    override fun getSeekPoints(timeUs: Long): SeekMap.SeekPoints {
        val (time, offset) = recording.seekPoint(timeUs)
        return SeekMap.SeekPoints(SeekPoint(time, offset))
    }
}
