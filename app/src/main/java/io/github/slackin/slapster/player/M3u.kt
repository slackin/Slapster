package io.github.slackin.slapster.player

import java.net.URLDecoder
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset

/** One song in a playlist file. [song] is null if it isn't on the device. */
data class PlaylistEntry(val line: String, val song: Song?)

/** The songs that an .m3u or .m3u8 file in [folder] lists. */
fun parseM3u(content: ByteArray, folder: String, library: MusicLibrary): List<PlaylistEntry> =
    decode(content).lines()
        .map { it.trim().removePrefix("\uFEFF") }
        .filter { it.isNotEmpty() && !it.startsWith("#") }
        .map { PlaylistEntry(it, findSong(it, folder, library)) }

/** .m3u8 is always UTF-8. Older .m3u files are often in the encoding of old Windows versions. */
private fun decode(content: ByteArray): String = try {
    Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(content)).toString()
} catch (_: CharacterCodingException) {
    String(content, Charset.forName("windows-1252"))
}

private fun findSong(line: String, folder: String, library: MusicLibrary): Song? {
    val path = (if (line.startsWith("file://")) decodeUrl(line.removePrefix("file://")) else line).replace('\\', '/')
    val full = if (path.startsWith("/")) path else "$folder/$path"
    library.songAt(normalize(full))?.let { return it }

    // The playlist or the songs were moved, or it was made on another device.
    val end = path.split('/').filter { it.isNotEmpty() && it != ".." && it != "." }
    val sameName = library.songsNamed(end.lastOrNull() ?: return null)
    return sameName.singleOrNull() ?: sameName.maxByOrNull { it.sharedEnd(end) }?.takeIf { it.sharedEnd(end) > 1 }
}

private fun decodeUrl(text: String): String = try {
    URLDecoder.decode(text.replace("+", "%2B"), "UTF-8")
} catch (_: IllegalArgumentException) {
    text
}

/** How many path parts, counted from the end, are the same. */
private fun Song.sharedEnd(end: List<String>): Int =
    path.split('/').asReversed().zip(end.asReversed()).takeWhile { (a, b) -> a.equals(b, ignoreCase = true) }.size

/** Works out "." and "..". */
private fun normalize(path: String): String {
    val parts = ArrayDeque<String>()
    for (part in path.split('/')) {
        when (part) {
            "", "." -> Unit
            ".." -> parts.removeLastOrNull()
            else -> parts += part
        }
    }
    return parts.joinToString("/", prefix = "/")
}

/** An .m3u8 file for [folder]. Entries that aren't on the device now are kept as they were. */
fun writeM3u(entries: List<PlaylistEntry>, folder: String?): ByteArray = buildString {
    append("#EXTM3U\n")
    for (entry in entries) {
        val song = entry.song
        if (song != null) {
            val name = listOfNotNull(song.artist, song.title).joinToString(" - ").replace('\n', ' ')
            append("#EXTINF:${song.durationMs / 1000},$name\n")
        }
        append(if (song == null) entry.line else relativePath(song.path, folder)).append('\n')
    }
}.toByteArray()

/** The way from [folder] to [path], so that the playlist also works when the card is in another device. */
internal fun relativePath(path: String, folder: String?): String {
    if (folder == null || storageOf(path) != storageOf(folder)) return path
    val from = folder.split('/')
    val to = path.split('/')
    val shared = from.zip(to).takeWhile { (a, b) -> a == b }.size
    return (List(from.size - shared) { ".." } + to.drop(shared)).joinToString("/")
}

private fun storageOf(path: String): String = path.removeSuffix("/" + folderOf("$path/x")).removeSuffix("/")
