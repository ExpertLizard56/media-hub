package app.tv.player

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorInput
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.ForwardingExtractor
import androidx.media3.extractor.ForwardingExtractorOutput
import androidx.media3.extractor.ForwardingSeekMap
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.SeekPoint

/** A transport stream's packet, and what a Blu-ray's stream files (.m2ts) put before each one: a time. */
private const val PACKET = 188
private const val PREFIX = 4
private const val PREFIXED = PREFIX + PACKET

private const val SYNC: Byte = 0x47
private const val SNIFFED_PACKETS = 5

/**
 * Media3's transport stream reader, which knows only plain ones, given a Blu-ray's with what's before
 * each packet left out. A plain stream goes to it untouched. Places in the file are Media3's outside
 * this class and the plain stream's inside it.
 */
@OptIn(UnstableApi::class)
internal class M2tsExtractor(private val transportStream: Extractor) : ForwardingExtractor(transportStream) {
    private var prefixed = false
    private val place = PositionHolder()
    private var scratch = ByteArray(PREFIXED * 64)

    override fun sniff(input: ExtractorInput): Boolean {
        val start = ByteArray(PREFIXED * SNIFFED_PACKETS)
        prefixed = input.peekFully(start, 0, start.size, /* allowEndOfInput = */ true) &&
            (0 until SNIFFED_PACKETS).all { start[it * PREFIXED + PREFIX] == SYNC }
        input.resetPeekPosition()
        return prefixed || super.sniff(input)
    }

    override fun init(output: ExtractorOutput) = super.init(if (prefixed) Output(output) else output)

    override fun read(input: ExtractorInput, seekPosition: PositionHolder): Int {
        if (!prefixed) return super.read(input, seekPosition)
        val result = super.read(Input(input), place)
        if (result == Extractor.RESULT_SEEK) seekPosition.position = inFile(place.position)
        return result
    }

    override fun seek(position: Long, timeUs: Long) = super.seek(if (prefixed) inStream(position) else position, timeUs)

    private class Output(output: ExtractorOutput) : ForwardingExtractorOutput(output) {
        override fun seekMap(seekMap: SeekMap) = super.seekMap(
            object : ForwardingSeekMap(seekMap) {
                override fun getSeekPoints(timeUs: Long): SeekMap.SeekPoints = super.getSeekPoints(timeUs).let {
                    SeekMap.SeekPoints(inFile(it.first), inFile(it.second))
                }
            },
        )
    }

    /** [file] without the prefixes. Where it's got to is told from [file]'s own place, so a reload can start anywhere. */
    private inner class Input(private val file: ExtractorInput) : ExtractorInput {
        override fun getPosition() = inStream(file.position)

        override fun getPeekPosition() = inStream(file.peekPosition)

        override fun getLength() = file.length.let { if (it == C.LENGTH_UNSET.toLong()) it else inStream(it) }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int = some(length, file::getPosition) { from, count ->
            room(count)
            file.read(scratch, 0, count).also { if (it > 0) strip(from, it, buffer, offset) }
        }

        override fun peek(buffer: ByteArray, offset: Int, length: Int): Int = some(length, file::getPeekPosition) { from, count ->
            room(count)
            file.peek(scratch, 0, count).also { if (it > 0) strip(from, it, buffer, offset) }
        }

        override fun skip(length: Int): Int = some(length, file::getPosition) { _, count -> file.skip(count) }

        override fun readFully(target: ByteArray, offset: Int, length: Int, allowEndOfInput: Boolean): Boolean {
            val from = file.position
            val count = span(from, length)
            room(count)
            return file.readFully(scratch, 0, count, allowEndOfInput).also { if (it) strip(from, count, target, offset) }
        }

        override fun readFully(target: ByteArray, offset: Int, length: Int) {
            readFully(target, offset, length, /* allowEndOfInput = */ false)
        }

        override fun peekFully(target: ByteArray, offset: Int, length: Int, allowEndOfInput: Boolean): Boolean {
            val from = file.peekPosition
            val count = span(from, length)
            room(count)
            return file.peekFully(scratch, 0, count, allowEndOfInput).also { if (it) strip(from, count, target, offset) }
        }

        override fun peekFully(target: ByteArray, offset: Int, length: Int) {
            peekFully(target, offset, length, /* allowEndOfInput = */ false)
        }

        override fun skipFully(length: Int, allowEndOfInput: Boolean) = file.skipFully(span(file.position, length), allowEndOfInput)

        override fun skipFully(length: Int) = file.skipFully(span(file.position, length))

        override fun advancePeekPosition(length: Int, allowEndOfInput: Boolean) =
            file.advancePeekPosition(span(file.peekPosition, length), allowEndOfInput)

        override fun advancePeekPosition(length: Int) = file.advancePeekPosition(span(file.peekPosition, length))

        override fun resetPeekPosition() = file.resetPeekPosition()

        override fun <E : Throwable> setRetryPosition(position: Long, e: E) = file.setRetryPosition(inFile(position), e)

        /** Up to [length] bytes of the stream, however many the file has ready: at least one, or the end. */
        private inline fun some(length: Int, place: () -> Long, take: (from: Long, count: Int) -> Int): Int {
            if (length == 0) return 0
            while (true) {
                val from = place()
                val taken = take(from, span(from, length))
                if (taken == C.RESULT_END_OF_INPUT) return taken
                val got = (inStream(from + taken) - inStream(from)).toInt()
                if (got > 0) return got // Else it was all prefix.
            }
        }

        private fun room(count: Int) {
            if (scratch.size < count) scratch = ByteArray(count)
        }

        /** Copies what's of the stream among the [count] bytes in [scratch], which are from [from] on in the file. */
        private fun strip(from: Long, count: Int, to: ByteArray, offset: Int) {
            var at = 0
            var into = offset
            while (at < count) {
                val inPacket = ((from + at) % PREFIXED).toInt()
                if (inPacket < PREFIX) {
                    at += PREFIX - inPacket
                    continue
                }
                val run = minOf(PREFIXED - inPacket, count - at)
                System.arraycopy(scratch, at, to, into, run)
                at += run
                into += run
            }
        }
    }
}

/** Where in the file the stream's byte [place] is; for a packet's first, where its prefix starts. */
private fun inFile(place: Long): Long {
    val inPacket = place % PACKET
    return place / PACKET * PREFIXED + if (inPacket == 0L) 0 else PREFIX + inPacket
}

private fun inFile(point: SeekPoint) = SeekPoint(point.timeUs, inFile(point.position))

private fun inStream(place: Long): Long = place / PREFIXED * PACKET + (place % PREFIXED - PREFIX).coerceAtLeast(0)

/** How many bytes of the file from [from] on hold the next [length] of the stream. */
private fun span(from: Long, length: Int): Int = (inFile(inStream(from) + length) - from).toInt().coerceAtLeast(0)
