package io.github.slackin.slapster.transfer

import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

data class TargetEntry(val name: String, val isFolder: Boolean, val sizeBytes: Long)

/** The device's storage failed, as opposed to the server. */
class StorageException(val isFull: Boolean = false, cause: Throwable? = null) :
    IOException("Storage failed", cause)

/**
 * A folder on this device that downloads go into. Names ignore case, as on SD
 * cards. Safe to use from several threads.
 */
interface TargetFolder {
    fun entries(): List<TargetEntry>

    fun find(name: String): TargetEntry?

    /** Opens a subfolder, or returns null if there isn't one. */
    fun existingFolder(name: String): TargetFolder?

    /** Opens a subfolder, creating it if needed. */
    fun folder(name: String): TargetFolder

    /**
     * Creates a file with whatever [write] writes. The file only gets its real
     * name after [write] succeeds, so a half-finished one never looks complete.
     * Fails right away if there isn't room for [sizeBytes].
     */
    suspend fun writeFile(name: String, sizeBytes: Long, write: suspend (OutputStream) -> Unit)
}

/** A folder on this device whose contents can also be read and rearranged. */
interface DeviceFolder : TargetFolder {
    /** Tells folders apart. The ID of a folder inside this one starts with this one's and a slash. */
    val id: String

    /** False if the same files could also be in a folder with another [id]. */
    val hasUniqueId: Boolean

    override fun existingFolder(name: String): DeviceFolder?

    override fun folder(name: String): DeviceFolder

    fun openFile(name: String): InputStream

    /** Fails if something else is called [newName]. */
    fun rename(name: String, newName: String)

    /** Deletes a file, or a folder with everything in it. */
    fun delete(name: String)

    /** Deletes a folder, unless something is in it by now, such as a new download. */
    fun deleteIfEmpty(name: String)

    /**
     * Moves something here from another folder without copying it. Returns false if
     * that isn't possible, for example between two storages. Then nothing has changed.
     */
    fun moveHere(from: DeviceFolder, name: String): Boolean
}
