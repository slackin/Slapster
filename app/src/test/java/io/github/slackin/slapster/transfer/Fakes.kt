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

/** Names ignore case, as on SD cards. */
internal class FakeFolder(
    override val id: String = "card:",
    private val storage: String = "card",
    override val hasUniqueId: Boolean = true,
) : DeviceFolder {
    var files = sortedMapOf<String, ByteArray>(String.CASE_INSENSITIVE_ORDER)
        private set
    val folders = sortedMapOf<String, FakeFolder>(String.CASE_INSENSITIVE_ORDER)

    /** The same files, but with another ID, as another app could offer them. */
    fun alias(id: String): FakeFolder = FakeFolder(id, id, hasUniqueId = false).also { copy ->
        copy.files = files
        for ((name, folder) in folders) copy.folders[name] = folder.alias("$id/$name")
    }
    var isFull = false

    /** Loses half of what is written, without saying so. */
    var isCutShort = false
    var moves = 0

    override fun entries() = (folders.keys + files.keys).mapNotNull(::find)

    override fun find(name: String) =
        files.entries.firstOrNull { it.key.equals(name, true) }?.let { TargetEntry(it.key, false, it.value.size.toLong()) }
            ?: folders.keys.firstOrNull { it.equals(name, true) }?.let { TargetEntry(it, true, 0) }

    override fun existingFolder(name: String) = folders[name]

    override fun folder(name: String) = folders.getOrPut(name) { FakeFolder("$id/$name", storage) }

    override suspend fun writeFile(name: String, sizeBytes: Long, write: suspend (OutputStream) -> Unit) {
        if (isFull) throw StorageException(isFull = true)
        check(find(name) == null) { "$name would be replaced" }
        val content = ByteArrayOutputStream().also { write(it) }.toByteArray()
        files[name] = if (isCutShort) content.copyOf(content.size / 2) else content
    }

    /** Called whenever a file in here is read. */
    var onRead: (String) -> Unit = {}

    override fun openFile(name: String): InputStream {
        onRead(name)
        return files.getValue(name).inputStream()
    }

    override fun rename(name: String, newName: String) {
        files.remove(name)?.let { files[newName] = it } ?: folders.remove(name)?.let { folders[newName] = it }
    }

    override fun delete(name: String) {
        files.remove(name) ?: folders.remove(name)
    }

    override fun deleteIfEmpty(name: String) {
        if (folders[name]?.entries()?.isEmpty() == true) delete(name)
    }

    override fun moveHere(from: DeviceFolder, name: String): Boolean {
        if (from !is FakeFolder || from.storage != storage) return false
        check(find(name) == null) { "$name would be replaced" }
        from.files.remove(name)?.let { files[name] = it } ?: from.folders.remove(name)?.let { folders[name] = it }
        moves++
        return true
    }
}
