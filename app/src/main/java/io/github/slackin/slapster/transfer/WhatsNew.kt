package io.github.slackin.slapster.transfer

import io.github.slackin.slapster.Folder
import io.github.slackin.slapster.forEachAtOnce
import io.github.slackin.slapster.source.Server
import io.github.slackin.slapster.source.SourceEntry
import io.github.slackin.slapster.source.SourceException
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.File
import java.io.IOException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

private const val FOLDERS_READ_AT_ONCE = 4
private const val MAX_FOLDERS = 10_000

/** A file on a server, and the folders it is in, share first. */
class FoundFile(val entry: SourceEntry, val parents: List<Folder>)

/** Finds all files below a folder, or returns null if there are too many folders to go through. */
suspend fun filesBelow(
    folders: List<Folder>,
    list: suspend (folderId: String) -> List<SourceEntry>,
    onProgress: (foldersRead: Int) -> Unit = {},
): List<FoundFile>? {
    val files = mutableListOf<FoundFile>()
    var read = 0
    var level = listOf(folders)
    while (level.isNotEmpty()) {
        if (read + level.size > MAX_FOLDERS) return null
        val next = mutableListOf<List<Folder>>()
        level.forEachAtOnce(FOLDERS_READ_AT_ONCE) { path ->
            currentCoroutineContext().ensureActive()
            val entries = try {
                list(path.last().id)
            } catch (e: SourceException) {
                if (e.isAboutOneItem && path != folders) emptyList() else throw e
            }
            synchronized(files) {
                for (entry in entries) {
                    if (entry.isFolder) next += path + Folder(entry.id, entry.name) else files += FoundFile(entry, path)
                }
                onProgress(++read)
            }
        }
        level = next
    }
    return files
}

/**
 * Remembers which files were in a server's folder, to tell later which are new.
 * What is on the device doesn't say that: some files were left out on purpose.
 * Nor do dates, because copying a file to a server often keeps its old one.
 */
class SeenFiles(private val directory: File) {
    /** Null if this folder was never looked at. */
    fun load(server: Server, folderId: String): Set<Long>? = try {
        DataInputStream(fileFor(server, folderId).inputStream().buffered()).use { input ->
            buildSet {
                try {
                    while (true) add(input.readLong())
                } catch (_: EOFException) {
                    // That was all of them.
                }
            }
        }
    } catch (_: IOException) {
        null
    }

    fun save(server: Server, folderId: String, files: List<FoundFile>) {
        directory.mkdirs()
        val file = fileFor(server, folderId)
        val temporary = File(file.path + PART_SUFFIX)
        DataOutputStream(temporary.outputStream().buffered()).use { output ->
            files.forEach { output.writeLong(fingerprint(it.entry.id)) }
        }
        temporary.renameTo(file)
    }

    private fun fileFor(server: Server, folderId: String) =
        File(directory, java.lang.Long.toHexString(fingerprint("${server.protocol}/${server.address}/$folderId")))

    companion object {
        /** FNV-1a. Much smaller than the paths, and long enough not to mix up files. */
        fun fingerprint(id: String): Long =
            id.toByteArray().fold(-0x340d631b7bdddcdbL) { hash, byte -> (hash xor (byte.toLong() and 0xFF)) * 0x100000001b3L }
    }
}
