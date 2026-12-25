package io.github.slackin.slapster.source

import java.io.Closeable
import java.io.InputStream

enum class Protocol(val label: String) {
    SMB("SMB / Samba"),
    NFS("NFS"),
    DLNA("DLNA"),
}

/**
 * A file or folder on a server.
 *
 * [id] is opaque outside the source that produced it: a path for SMB and NFS,
 * an object ID for DLNA, which has no paths.
 */
data class SourceEntry(
    val id: String,
    val name: String,
    val isFolder: Boolean,
    val sizeBytes: Long? = null,
)

/**
 * A connected music server. Browsing and transfers use only this interface, so
 * they work the same for every [Protocol]. Calls block; keep them off the main
 * thread.
 */
interface MusicSource : Closeable {
    val protocol: Protocol

    /** Lists a folder, or the top level when [folderId] is null. */
    fun list(folderId: String? = null): List<SourceEntry>

    /** Opens a file starting at [offset], so interrupted transfers can resume. */
    fun open(fileId: String, offset: Long = 0): InputStream
}
