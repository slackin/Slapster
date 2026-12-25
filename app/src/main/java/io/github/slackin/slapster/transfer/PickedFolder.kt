package io.github.slackin.slapster.transfer

import android.content.ContentResolver
import android.net.Uri
import android.os.Environment
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import io.github.slackin.slapster.source.SourceException
import java.io.FileOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.io.SyncFailedException
import kotlinx.coroutines.CancellationException

/** Whose folders have IDs like "ABCD-1234:Music", starting with the volume. */
const val DEVICE_STORAGE = "com.android.externalstorage.documents"
const val INTERNAL_VOLUME = "primary"

private const val NEARLY_FULL = 1024 * 1024

/**
 * A folder the user picked with Android's folder picker, or one inside it. This
 * works for SD cards and needs no storage permission.
 */
class PickedFolder private constructor(
    private val resolver: ContentResolver,
    private val uri: Uri,
) : DeviceFolder {
    private class Child(val uri: Uri, val entry: TargetEntry) {
        /** Kept once opened, because listing a folder is slow. */
        var folder: PickedFolder? = null
    }

    private val children: MutableMap<String, Child> by lazy(::loadChildren)

    override val id: String = folderId(uri.authority.orEmpty(), DocumentsContract.getDocumentId(uri))

    // Other apps can offer the device's own files too.
    override val hasUniqueId: Boolean = uri.authority == DEVICE_STORAGE

    @Synchronized
    override fun entries(): List<TargetEntry> = children.values.map { it.entry }

    @Synchronized
    override fun find(name: String): TargetEntry? = children[name.lowercase()]?.entry

    @Synchronized
    override fun existingFolder(name: String): PickedFolder? {
        val child = children[name.lowercase()]?.takeIf { it.entry.isFolder } ?: return null
        return child.folder ?: PickedFolder(resolver, child.uri).also { child.folder = it }
    }

    @Synchronized
    override fun folder(name: String): PickedFolder {
        existingFolder(name)?.let { return it }
        if (find(name) != null) throw StorageException() // A file is in the way.
        storage { add(create(Document.MIME_TYPE_DIR, name), TargetEntry(name, isFolder = true, 0)) }
        return checkNotNull(existingFolder(name))
    }

    override suspend fun writeFile(name: String, sizeBytes: Long, write: suspend (OutputStream) -> Unit) {
        val partName = name + PART_SUFFIX
        // Left behind if the app was killed during an earlier download.
        synchronized(this) { children.remove(partName.lowercase()) }?.let { discard(it.uri) }

        val part = storage { create("application/octet-stream", partName) }
        var isFinished = false
        try {
            storage {
                resolver.openFileDescriptor(part, "w")!!.use { file ->
                    // Android can accept writes to a full card and only fail when syncing.
                    if (sizeBytes > file.freeSpace()) throw StorageException(isFull = true)
                    FileOutputStream(file.fileDescriptor).use { output ->
                        write(output)
                        // Catches late write errors, and stops power loss from leaving a
                        // complete-looking file full of zeros.
                        try {
                            file.fileDescriptor.sync()
                        } catch (e: SyncFailedException) {
                            // Files copied at the same time can use up the space between them.
                            throw StorageException(isFull = file.freeSpace() < NEARLY_FULL, e)
                        }
                        val size = file.statSize
                        val finished = DocumentsContract.renameDocument(resolver, part, name) ?: part
                        isFinished = true
                        add(finished, TargetEntry(name, isFolder = false, size))
                    }
                }
            }
        } finally {
            if (!isFinished) discard(part)
        }
    }

    /** For small files, such as playlists. Null if there is no such file. */
    fun read(name: String): ByteArray? {
        val child = synchronized(this) { children[name.lowercase()] }?.takeUnless { it.entry.isFolder } ?: return null
        return storage { resolver.openInputStream(child.uri)?.use { it.readBytes() } }
    }

    /** Creates a small file, or replaces what's in it. */
    @Synchronized
    fun write(name: String, content: ByteArray) = storage {
        val file = children[name.lowercase()]?.uri ?: create("application/octet-stream", name)
        resolver.openFileDescriptor(file, "wt")!!.use { descriptor ->
            FileOutputStream(descriptor.fileDescriptor).use {
                it.write(content)
                descriptor.fileDescriptor.sync()
            }
        }
        add(file, TargetEntry(name, isFolder = false, content.size.toLong()))
    }

    override fun openFile(name: String): InputStream {
        val child = child(name)?.takeUnless { it.entry.isFolder } ?: throw StorageException()
        return storage { resolver.openInputStream(child.uri) ?: throw StorageException() }
    }

    @Synchronized
    override fun rename(name: String, newName: String) {
        val child = child(name) ?: throw StorageException()
        if (name == newName) return
        if (name.equals(newName, ignoreCase = true)) {
            // To Android the new name is taken, by the same file, so it gets another one in between.
            val between = generateSequence(1) { it + 1 }.map { "$newName~$it" }.first { find(it) == null }
            rename(name, between)
            rename(between, newName)
            return
        }
        if (find(newName) != null) throw StorageException()
        val renamed = storage { DocumentsContract.renameDocument(resolver, child.uri, newName) } ?: child.uri
        children.remove(name.lowercase())
        add(renamed, child.entry.copy(name = newName))
    }

    @Synchronized
    override fun delete(name: String) {
        val child = child(name) ?: return
        storage { if (!DocumentsContract.deleteDocument(resolver, child.uri)) throw StorageException() }
        children.remove(name.lowercase())
    }

    override fun deleteIfEmpty(name: String) {
        // Not from memory, as this deletes whatever else is in there.
        val isEmpty = child(name)?.let { PickedFolder(resolver, it.uri).entries().isEmpty() } ?: return
        if (isEmpty) delete(name)
    }

    override fun moveHere(from: DeviceFolder, name: String): Boolean {
        if (from !is PickedFolder || find(name) != null) return false
        val child = from.child(name) ?: return false
        val moved = try {
            DocumentsContract.moveDocument(resolver, child.uri, from.uri, uri)
        } catch (_: Exception) {
            null // Providers fail with all sorts of exceptions. Copying still works then.
        } ?: return false
        synchronized(from) { from.children.remove(name.lowercase()) }
        add(DocumentsContract.buildDocumentUriUsingTree(uri, DocumentsContract.getDocumentId(moved)), child.entry)
        return true
    }

    /** The same folder, to be read again. */
    fun reread() = PickedFolder(resolver, uri)

    /** For opening a file in another app. */
    fun uriOf(name: String): Uri? = child(name)?.uri

    @Synchronized
    private fun child(name: String): Child? = children[name.lowercase()]

    @Synchronized
    private fun add(uri: Uri, entry: TargetEntry) {
        children[entry.name.lowercase()] = Child(uri, entry)
    }

    private fun create(mimeType: String, name: String): Uri =
        DocumentsContract.createDocument(resolver, uri, mimeType, name) ?: throw StorageException()

    private fun discard(document: Uri) {
        try {
            DocumentsContract.deleteDocument(resolver, document)
        } catch (_: Exception) {
            // Best effort: the storage may be gone, and the name shows it's incomplete.
        }
    }

    private fun loadChildren(): MutableMap<String, Child> = storage {
        val found = mutableMapOf<String, Child>()
        val columns = arrayOf(
            Document.COLUMN_DOCUMENT_ID,
            Document.COLUMN_DISPLAY_NAME,
            Document.COLUMN_MIME_TYPE,
            Document.COLUMN_SIZE,
        )
        val query = DocumentsContract.buildChildDocumentsUriUsingTree(uri, DocumentsContract.getDocumentId(uri))
        val cursor = resolver.query(query, columns, null, null, null) ?: throw StorageException()
        cursor.use {
            while (it.moveToNext()) {
                val name = it.getString(1) ?: continue
                val isFolder = it.getString(2) == Document.MIME_TYPE_DIR
                found[name.lowercase()] = Child(
                    DocumentsContract.buildDocumentUriUsingTree(uri, it.getString(0)),
                    TargetEntry(name, isFolder, if (it.isNull(3)) 0 else it.getLong(3)),
                )
            }
        }
        found
    }

    companion object {
        fun open(resolver: ContentResolver, tree: Uri): PickedFolder = PickedFolder(
            resolver,
            DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree)),
        )
    }
}

private fun ParcelFileDescriptor.freeSpace(): Long =
    Os.fstatvfs(fileDescriptor).let { it.f_bavail * it.f_frsize }

/** Document providers report failures with all sorts of exceptions. */
private inline fun <T> storage(action: () -> T): T = try {
    action()
} catch (e: CancellationException) {
    throw e
} catch (e: SourceException) {
    throw e
} catch (e: StorageException) {
    throw e
} catch (e: Exception) {
    val isFull = generateSequence<Throwable>(e) { it.cause }
        .any { it is ErrnoException && it.errno == OsConstants.ENOSPC }
    throw StorageException(isFull, e)
}

/**
 * An ID that is the same for the same folder. The device's storage ignores case, so an
 * ID from before a folder was renamed can still work, and "home" is another name for Documents.
 */
internal fun folderId(authority: String, documentId: String): String {
    if (authority != DEVICE_STORAGE) return "$authority/$documentId"
    val id = documentId.lowercase()
    return if (id.startsWith("home:")) "$INTERNAL_VOLUME:documents/${id.substringAfter(':')}".trimEnd('/') else id
}

/** The path of a folder the user picked, if it is on the device's own storage. */
fun devicePath(tree: Uri): String? {
    if (tree.authority != DEVICE_STORAGE) return null
    val id = DocumentsContract.getTreeDocumentId(tree)
    val volume = id.substringBefore(':')
    @Suppress("DEPRECATION") // Only to compare paths and write them in playlists, not to open files.
    val storage = if (volume == INTERNAL_VOLUME) Environment.getExternalStorageDirectory().path else "/storage/$volume"
    return "$storage/${id.substringAfter(':')}".trimEnd('/')
}
