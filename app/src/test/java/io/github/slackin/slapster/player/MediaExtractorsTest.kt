@file:OptIn(UnstableApi::class)

package io.github.slackin.slapster.player

import android.os.Build
import androidx.annotation.OptIn
import androidx.media3.common.DataReader
import androidx.media3.common.Format
import androidx.media3.common.ParserException
import androidx.media3.common.util.ParsableByteArray
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.DefaultExtractorInput
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.TrackOutput
import androidx.media3.extractor.flac.FlacExtractor
import java.io.ByteArrayOutputStream
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import sun.misc.Unsafe

class MediaExtractorsTest {
    private val tone = checkNotNull(javaClass.getResourceAsStream("/tone.flac")).readBytes()

    /** Where the tags end and the music starts. */
    private val start = generateSequence(4) { block ->
        val length = (1..3).fold(0) { sum, i -> sum * 256 + (tone[block + i].toInt() and 0xFF) }
        (block + 4 + length).takeIf { tone[block] >= 0 }
    }.last().let { last -> last + 4 + (1..3).fold(0) { sum, i -> sum * 256 + (tone[last + i].toInt() and 0xFF) } }

    /** Media3 asks for this when it starts, and outside of Android it's null. */
    @Before
    fun nameDevice() {
        val unsafe = Unsafe::class.java.getDeclaredField("theUnsafe").apply { isAccessible = true }.get(null) as Unsafe
        val field = Build::class.java.getField("FINGERPRINT")
        unsafe.putObject(unsafe.staticFieldBase(field), unsafe.staticFieldOffset(field), "test")
    }

    private fun withGap(gap: ByteArray) = tone.copyOf(start) + gap + tone.copyOfRange(start, tone.size)

    /** Collects the sound of a file, still encoded. */
    private class Output : ExtractorOutput, TrackOutput {
        val sound = ByteArrayOutputStream()
        var seekMap: SeekMap? = null
        var samples = 0

        override fun track(id: Int, type: Int): TrackOutput = this
        override fun endTracks() = Unit
        override fun seekMap(seekMap: SeekMap) {
            this.seekMap = seekMap
        }

        override fun format(format: Format) = Unit
        override fun sampleData(input: DataReader, length: Int, allowEndOfInput: Boolean, part: Int): Int = error("Not used")
        override fun sampleData(data: ParsableByteArray, length: Int, part: Int) {
            val bytes = ByteArray(length)
            data.readBytes(bytes, 0, length)
            sound.write(bytes)
        }

        override fun sampleMetadata(timeUs: Long, flags: Int, size: Int, offset: Int, crypto: TrackOutput.CryptoData?) {
            samples++
        }
    }

    private fun read(extractor: Extractor, file: ByteArray): Output {
        val output = Output()
        val stream = file.inputStream()
        val input = DefaultExtractorInput({ buffer, offset, length -> stream.read(buffer, offset, length) }, 0, file.size.toLong())
        assertTrue(extractor.sniff(input))
        input.resetPeekPosition()
        extractor.init(output)
        val position = PositionHolder()
        do {
            val result = extractor.read(input, position)
        } while (result == Extractor.RESULT_CONTINUE)
        return output
    }

    @Test
    fun `FLAC files with empty bytes before the music play like any other`() {
        val normal = read(FlacWithGapExtractor(FlacExtractor()), tone)
        assertTrue(normal.samples > 1)
        for (gap in listOf(1, 484, 100_000)) {
            val file = withGap(ByteArray(gap))
            assertThrows(ParserException::class.java) { read(FlacExtractor(), file) }
            val output = read(FlacWithGapExtractor(FlacExtractor()), file)
            assertArrayEquals(normal.sound.toByteArray(), output.sound.toByteArray())
            assertEquals(normal.samples, output.samples)
            // Jumping to the start has to land on the music too.
            assertEquals(start.toLong() + gap, output.seekMap!!.getSeekPoints(0).first.position)
        }
    }

    @Test
    fun `other damage is still an error`() {
        for (gap in listOf(byteArrayOf(1, 2, 3), byteArrayOf(0, 0, 7), byteArrayOf(0, 0xFF.toByte(), 0))) {
            assertThrows(ParserException::class.java) { read(FlacWithGapExtractor(FlacExtractor()), withGap(gap)) }
        }
        assertThrows(ParserException::class.java) {
            read(FlacWithGapExtractor(FlacExtractor()), tone.copyOf(start) + ByteArray(5_000))
        }
    }
}
