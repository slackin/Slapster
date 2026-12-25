package io.github.slackin.slapster.source

import io.github.slackin.slapster.login.Login
import java.io.Closeable
import java.io.IOException
import java.io.InputStream

enum class Protocol(val label: String) {
    SMB("SMB / Samba"),
    NFS("NFS"),
    DLNA("DLNA"),
}

data class Server(
    val protocol: Protocol,
    val address: String,
    val name: String? = null,
) {
    val displayName get() = name ?: address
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

private val musicExtensions =
    setOf("aac", "aif", "aiff", "ape", "dff", "dsf", "flac", "m4a", "mp3", "oga", "ogg", "opus", "wav", "wma", "wv")

val SourceEntry.isMusic: Boolean
    get() = !isFolder && name.substringAfterLast('.', "").lowercase() in musicExtensions

/** The only exception a [MusicSource] throws, whatever its protocol. */
class SourceException(val reason: Reason, cause: Throwable? = null) : IOException(reason.name, cause) {
    enum class Reason {
        WRONG_LOGIN,
        GUEST_REFUSED,
        ACCOUNT_BLOCKED,
        UNREACHABLE,

        /** The login worked, but the server won't say which shares it has. */
        SHARES_HIDDEN,
        ACCESS_DENIED,
        NOT_FOUND,
        FILE_CHANGED,
        SERVER_ERROR,
    }

    val isAboutLogin
        get() = reason in setOf(Reason.WRONG_LOGIN, Reason.GUEST_REFUSED, Reason.ACCOUNT_BLOCKED)

    /** True when other files on the same server may still be fine. */
    val isAboutOneItem
        get() = reason in setOf(
            Reason.ACCESS_DENIED,
            Reason.NOT_FOUND,
            Reason.FILE_CHANGED,
            Reason.SERVER_ERROR,
        )
}

/**
 * A music server. Browsing and transfers use only this interface, so they work
 * the same for every [Protocol].
 *
 * It connects when first used and reconnects if the connection was lost. Calls
 * block, so keep them off the main thread, but several threads can call at once,
 * for example to read different files. Failures, including those while
 * reading a file, are [SourceException]s.
 */
interface MusicSource : Closeable {
    /** Lists a folder, or the top level when [folderId] is null. */
    fun list(folderId: String? = null): List<SourceEntry>

    /** Opens a file starting at [offset], so interrupted transfers can resume. */
    fun open(fileId: String, offset: Long = 0): InputStream
}

/** [beforeConnect] runs before each new connection, to pick the network to use. */
fun Server.open(login: Login, beforeConnect: () -> Unit): MusicSource = when (protocol) {
    Protocol.SMB -> SmbSource(address, login, beforeConnect = beforeConnect)
    Protocol.NFS, Protocol.DLNA -> throw UnsupportedOperationException("$protocol isn't supported yet")
}
