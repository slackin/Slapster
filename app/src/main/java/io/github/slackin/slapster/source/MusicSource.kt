package io.github.slackin.slapster.source

import io.github.slackin.slapster.login.HostKeys
import io.github.slackin.slapster.login.Login
import io.github.slackin.slapster.source.nfs.NfsSource
import io.github.slackin.slapster.source.ssh.HostKey
import io.github.slackin.slapster.source.ssh.SftpSource
import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.net.URL

enum class Protocol(val label: String, val needsLogin: Boolean, /** Null if each server picks its own. */ val port: Int?) {
    SMB("SMB / Samba", needsLogin = true, port = 445),
    NFS("NFS", needsLogin = false, port = 2049),
    DLNA("DLNA", needsLogin = false, port = null),

    /** Files are read through SFTP, as SCP can't list folders. */
    SSH("SSH (SFTP/SCP)", needsLogin = true, port = 22),
}

data class Server(
    val protocol: Protocol,
    val address: String,
    val name: String? = null,
    /** Where a DLNA server describes itself. */
    val location: String? = null,
) {
    val displayName get() = name ?: address

    val port: Int get() = protocol.port ?: location?.let { URL(it).port }?.takeIf { it > 0 } ?: 80

    /** One machine can offer several protocols, each with its own folders and logins. */
    fun isSameAs(other: Server) = protocol == other.protocol && address == other.address
}

/**
 * A file or folder on a server.
 *
 * [id] is opaque outside the source that produced it: a path for SMB, NFS and SSH,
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
    get() = !isFolder && isMusicFile(name)

fun isMusicFile(name: String) = name.substringAfterLast('.', "").lowercase() in musicExtensions

private val videoExtensions = setOf("3gp", "avi", "flv", "m4v", "mkv", "mov", "mp4", "mpeg", "mpg", "ts", "webm")

val SourceEntry.isVideo: Boolean
    get() = !isFolder && isVideoFile(name)

fun isVideoFile(name: String) = name.substringAfterLast('.', "").lowercase() in videoExtensions

fun isPlaylistFile(name: String) = name.substringAfterLast('.', "").lowercase() in setOf("m3u", "m3u8")

/** The only exception a [MusicSource] throws, whatever its protocol. */
class SourceException(
    val reason: Reason,
    cause: Throwable? = null,
    /** What the server showed, if the reason is that the user doesn't trust it yet. */
    val hostKey: HostKey? = null,
) : IOException(reason.name, cause) {
    enum class Reason {
        WRONG_LOGIN,
        GUEST_REFUSED,
        ACCOUNT_BLOCKED,
        UNREACHABLE,

        /** The login worked, but the server won't say which shares it has. */
        SHARES_HIDDEN,

        /** Usually because the server doesn't allow apps, see [NfsSource]. */
        NFS_REFUSED,

        /** The server doesn't offer the version of NFS that is needed. */
        NFS_VERSION,

        /** An SSH server that the user hasn't said to trust yet. */
        HOST_KEY_NEW,

        /** Another SSH server than last time, or the same one after it was set up again. */
        HOST_KEY_CHANGED,

        /** The server only lets people in who have a key. */
        KEY_NEEDED,
        KEY_REFUSED,
        WRONG_PASSPHRASE,

        /** It hung up before saying anything, as SSH servers do after several wrong logins. */
        TURNED_AWAY,

        /** The server only knows encryption that isn't safe any more. */
        SSH_OUTDATED,

        /** The login worked, but the server doesn't do file transfers. */
        SFTP_MISSING,
        ACCESS_DENIED,
        NOT_FOUND,
        FILE_CHANGED,
        SERVER_ERROR,
    }

    val isAboutLogin
        get() = reason in setOf(
            Reason.WRONG_LOGIN,
            Reason.GUEST_REFUSED,
            Reason.ACCOUNT_BLOCKED,
            Reason.HOST_KEY_NEW,
            Reason.HOST_KEY_CHANGED,
            Reason.KEY_NEEDED,
            Reason.KEY_REFUSED,
            Reason.WRONG_PASSPHRASE,
        )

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
fun Server.open(login: Login, hostKeys: HostKeys, beforeConnect: () -> Unit): MusicSource = when (protocol) {
    Protocol.SMB -> SmbSource(address, login, beforeConnect = beforeConnect)
    Protocol.NFS -> NfsSource(address, beforeConnect)
    Protocol.DLNA -> DlnaSource(address, location.orEmpty(), beforeConnect)
    Protocol.SSH -> SftpSource(address, login, trustedKey = { hostKeys.find(this) }, beforeConnect = beforeConnect)
}
