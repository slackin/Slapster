package io.github.slackin.slapster.transfer

import java.io.IOException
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
