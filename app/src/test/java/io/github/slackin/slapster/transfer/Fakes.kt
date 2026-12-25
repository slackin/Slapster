package io.github.slackin.slapster.transfer

import io.github.slackin.slapster.source.MusicSource
import io.github.slackin.slapster.source.SourceEntry
import io.github.slackin.slapster.source.SourceException
import io.github.slackin.slapster.source.SourceException.Reason
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream

/** A server with [files] by path. Reading fails once at each offset in [dropAt]. */
internal class FakeSource(val files: Map<String, ByteArray>) : MusicSource {
    val dropAt = mutableListOf<Long>()
    val denied = mutableSetOf<String>()
    var isDown = false
    val offsets = mutableListOf<Long>()
    val lists = mutableListOf<String?>()

    override fun list(folderId: String?): List<SourceEntry> {
        lists += folderId
        if (isDown) throw SourceException(Reason.UNREACHABLE)
        if (folderId in denied) throw SourceException(Reason.ACCESS_DENIED)
        val prefix = "$folderId/"
        return files.keys.filter { it.startsWith(prefix) }
            .map { it.removePrefix(prefix) }
            .groupBy { it.substringBefore('/') }
            .map { (name, paths) ->
                val isFolder = paths.any { '/' in it }
                SourceEntry(prefix + name, name, isFolder, files[prefix + name]?.size?.toLong())
            }
    }

    override fun open(fileId: String, offset: Long): InputStream {
        if (isDown) throw SourceException(Reason.UNREACHABLE)
        if (fileId in denied) throw SourceException(Reason.ACCESS_DENIED)
        offsets += offset
        val content = files.getValue(fileId)
        var position = offset.toInt()
        return object : InputStream() {
            override fun read() = throw UnsupportedOperationException()

            override fun read(buffer: ByteArray, start: Int, length: Int): Int {
                if (position == content.size) return -1
                if (dropAt.remove(position.toLong())) throw SourceException(Reason.UNREACHABLE)
                val stop = dropAt.filter { it > position }.minOrNull()?.toInt() ?: content.size
                val count = minOf(length, stop - position)
                content.copyInto(buffer, start, position, position + count)
                position += count
                return count
            }
        }
    }

    override fun close() = Unit
}

internal class FakeFolder : TargetFolder {
    val files = mutableMapOf<String, ByteArray>()
    val folders = mutableMapOf<String, FakeFolder>()
    var isFull = false

    override fun entries() = (files.keys + folders.keys).mapNotNull(::find)

    override fun find(name: String) =
        files[name]?.let { TargetEntry(name, false, it.size.toLong()) }
            ?: folders[name]?.let { TargetEntry(name, true, 0) }

    override fun existingFolder(name: String) = folders[name]

    override fun folder(name: String) = folders.getOrPut(name) { FakeFolder() }

    override suspend fun writeFile(name: String, sizeBytes: Long, write: suspend (OutputStream) -> Unit) {
        if (isFull) throw StorageException(isFull = true)
        files[name] = ByteArrayOutputStream().also { write(it) }.toByteArray()
    }
}
