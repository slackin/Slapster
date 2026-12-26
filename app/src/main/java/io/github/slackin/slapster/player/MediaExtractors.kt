@file:OptIn(UnstableApi::class, ExperimentalApi::class)

package io.github.slackin.slapster.player

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.ParserException
import androidx.media3.common.util.ExperimentalApi
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorInput
import androidx.media3.extractor.ExtractorsFactory
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.flac.FlacExtractor
import androidx.media3.extractor.text.SubtitleParser

/** Longer than any gap that a tag editor would leave. */
private const val MAX_GAP = 1024 * 1024

/** Media3's readers for every kind of file, except that FLAC files may have a gap. */
class MediaExtractors(private val all: ExtractorsFactory = DefaultExtractorsFactory()) : ExtractorsFactory {
    override fun createExtractors(): Array<Extractor> = all.createExtractors().allowGaps()

    override fun createExtractors(uri: Uri, responseHeaders: Map<String, List<String>>): Array<Extractor> =
        all.createExtractors(uri, responseHeaders).allowGaps()

    private fun Array<Extractor>.allowGaps(): Array<Extractor> =
        Array(size) { index -> this[index].let { if (it is FlacExtractor) FlacWithGapExtractor(it) else it } }

    // Without these, the player's settings would be lost, such as the ones for subtitles in films.

    override fun setSubtitleParserFactory(subtitleParserFactory: SubtitleParser.Factory) =
        apply { all.setSubtitleParserFactory(subtitleParserFactory) }

    @Deprecated("Deprecated in Java")
    @Suppress("DEPRECATION")
    override fun experimentalSetTextTrackTranscodingEnabled(textTrackTranscodingEnabled: Boolean) =
        apply { all.experimentalSetTextTrackTranscodingEnabled(textTrackTranscodingEnabled) }

    override fun experimentalSetCodecsToParseWithinGopSampleDependencies(codecs: Int) =
        apply { all.experimentalSetCodecsToParseWithinGopSampleDependencies(codecs) }

    override fun setParseHagcMetadata(parseHagcMetadata: Boolean) =
        apply { all.setParseHagcMetadata(parseHagcMetadata) }
}

/**
 * Some tag editors get the length of the empty space after the tags wrong, so that
 * more of it follows where the music should start. Other players don't mind, but
 * [FlacExtractor] refuses such files.
 */
internal class FlacWithGapExtractor(private val flac: Extractor) : Extractor by flac {
    override fun read(input: ExtractorInput, seekPosition: PositionHolder): Int = try {
        flac.read(input, seekPosition)
    } catch (e: ParserException) {
        if (!input.skipGap()) throw e
        Extractor.RESULT_CONTINUE // It tries the same step again, now from the right place.
    }
}

/** Skips empty bytes if the first FLAC frame comes right after them. Otherwise changes nothing. */
private fun ExtractorInput.skipGap(): Boolean {
    val next = ByteArray(1)
    fun peek(): Int = if (peekFully(next, 0, 1, /* allowEndOfInput = */ true)) next[0].toInt() and 0xFF else -1

    resetPeekPosition()
    var length = 0
    var byte = peek()
    while (byte == 0 && length < MAX_GAP) {
        length++
        byte = peek()
    }
    val isFrame = byte == 0xFF && peek() and 0xFC == 0xF8
    resetPeekPosition()
    if (length == 0 || !isFrame) return false
    skipFully(length)
    return true
}
