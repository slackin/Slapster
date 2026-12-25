package io.github.slackin.slapster.source

import com.hierynomus.msdtyp.AccessMask
import com.hierynomus.msfscc.FileAttributes
import com.hierynomus.msfscc.fileinformation.FileIdBothDirectoryInformation
import com.hierynomus.mssmb2.SMB2CreateDisposition
import com.hierynomus.mssmb2.SMB2ShareAccess
import com.hierynomus.mssmb2.SMBApiException
import com.hierynomus.smbj.SMBClient
import com.hierynomus.smbj.SmbConfig
import com.hierynomus.smbj.auth.AuthenticationContext
import com.hierynomus.smbj.session.Session
import com.hierynomus.smbj.share.DiskShare
import com.rapid7.client.dcerpc.mssrvs.ServerService
import com.rapid7.client.dcerpc.transport.SMBTransportFactories
import io.github.slackin.slapster.login.Login
import io.github.slackin.slapster.source.SourceException.Reason
import java.io.IOException
import java.io.InputStream
import java.util.EnumSet
import java.util.concurrent.TimeUnit

private const val SHARE_TYPE_MASK = 0xFFFF
private const val SHARE_TYPE_DISK = 0

// Windows status codes; smbj doesn't have names for all of these.
private val blockedAccountStatuses = setOf(
    0xC000006E, // Account restriction
    0xC0000071, // Password expired
    0xC0000072, // Account disabled
    0xC000015B, // Logon type not granted
    0xC0000234, // Account locked out
)
private val lostSessionStatuses = setOf(
    0xC00000C9, // Network name deleted
    0xC0000203, // User session deleted
    0xC000035C, // Network session expired
)
private val notFoundStatuses = setOf(
    0xC000000F, // No such file
    0xC0000033, // Object name invalid
    0xC0000034, // Object name not found
    0xC000003A, // Object path not found
    0xC0000056, // Delete pending
    0xC00000CC, // Bad network name
    0xC0000103, // Not a directory
)
private const val ACCESS_DENIED_STATUS = 0xC0000022

/** Splits "DOMAIN\user" into domain and user. The domain is usually absent. */
internal fun splitDomain(username: String): Pair<String?, String> =
    if ('\\' in username) {
        username.substringBefore('\\') to username.substringAfter('\\')
    } else {
        null to username
    }

/**
 * SMB doesn't allow these characters in names. Servers set up for it, and Macs,
 * send a stand-in from Unicode's private area instead. (Samba otherwise replaces
 * the whole name with something like "A6CZ2G~9", which can't be undone.)
 */
private const val STAND_IN_OFFSET = 0xF000
private val standIns = "\"*:<>?\\|".associateBy { it + STAND_IN_OFFSET }

internal fun restoreCharacters(name: String) = name.map { standIns[it] ?: it }.joinToString("")

/** IDs are "share/folder/file". Neither share nor file names can contain a slash. */
class SmbSource(
    private val address: String,
    private val login: Login,
    private val port: Int = SMBClient.DEFAULT_PORT,
    private val beforeConnect: () -> Unit = {},
) : MusicSource {
    private val client = SMBClient(
        SmbConfig.builder()
            .withTimeout(15, TimeUnit.SECONDS)
            .withSecurityProvider(NativeCrypto())
            .build(),
    )
    private var session: Session? = null

    override fun list(folderId: String?): List<SourceEntry> {
        val entries = onServer { session ->
            if (folderId == null) listShares(session) else listFolder(session, folderId)
        }
        return entries.sortedWith(compareBy({ !it.isFolder }, { it.name.lowercase() }))
    }

    override fun open(fileId: String, offset: Long): InputStream {
        lateinit var usedSession: Session
        val file = onServer { session ->
            usedSession = session
            session.disk(fileId).openFile(
                fileId.pathInShare(),
                EnumSet.of(AccessMask.GENERIC_READ),
                null,
                SMB2ShareAccess.ALL,
                SMB2CreateDisposition.FILE_OPEN,
                null,
            )
        }
        val content = file.inputStream
        content.skip(offset) // Before the first read this only moves the start position.
        return object : InputStream() {
            override fun read(): Int = reading(usedSession) { content.read() }

            override fun read(buffer: ByteArray, start: Int, length: Int): Int =
                reading(usedSession) { content.read(buffer, start, length) }

            override fun close() {
                content.close()
                file.closeSilently()
            }
        }
    }

    @Synchronized
    override fun close() {
        session?.let(::disconnect)
        client.close()
    }

    private fun listShares(session: Session): List<SourceEntry> = try {
        ServerService(SMBTransportFactories.SRVSVC.getTransport(session)).shares1
            .filter { it.type and SHARE_TYPE_MASK == SHARE_TYPE_DISK && !it.netName.endsWith("$") }
            .map { SourceEntry(id = it.netName, name = it.netName, isFolder = true) }
    } catch (e: IOException) {
        throw if (session.connection.isConnected) SourceException(Reason.SHARES_HIDDEN, e) else e
    } catch (e: SMBApiException) {
        throw SourceException(Reason.SHARES_HIDDEN, e)
    }

    private fun listFolder(session: Session, folderId: String): List<SourceEntry> =
        session.disk(folderId).list(folderId.pathInShare())
            .filterNot { it.fileName.startsWith(".") || it.has(FileAttributes.FILE_ATTRIBUTE_HIDDEN) }
            .map {
                val isFolder = it.has(FileAttributes.FILE_ATTRIBUTE_DIRECTORY)
                SourceEntry(
                    id = "$folderId/${it.fileName}",
                    name = restoreCharacters(it.fileName),
                    isFolder = isFolder,
                    sizeBytes = if (isFolder) null else it.endOfFile,
                )
            }

    /** Runs [action], once more on a new connection if an idle one turned out to be dead. */
    private fun <T> onServer(action: (Session) -> T): T {
        val existing = openSession()
        if (existing != null) {
            try {
                return action(existing)
            } catch (e: Exception) {
                val failure = e.toSourceException()
                if (failure.reason != Reason.UNREACHABLE) throw failure
                disconnect(existing)
            }
        }
        return try {
            val session = connect()
            reading(session) { action(session) }
        } catch (e: Exception) {
            throw e.toSourceException()
        }
    }

    private fun <T> reading(session: Session, read: () -> T): T = try {
        read()
    } catch (e: Exception) {
        val failure = e.toSourceException()
        if (failure.reason == Reason.UNREACHABLE) disconnect(session)
        throw failure
    }

    @Synchronized
    private fun openSession(): Session? = session?.takeIf { it.connection.isConnected }

    @Synchronized
    private fun connect(): Session {
        openSession()?.let { return it }
        beforeConnect()
        val connection = client.connect(address, port)
        val newSession = try {
            connection.authenticate(login.toAuthentication())
        } catch (e: SMBApiException) {
            connection.close(true)
            throw SourceException(
                when {
                    e.statusCode in blockedAccountStatuses -> Reason.ACCOUNT_BLOCKED
                    login is Login.Guest -> Reason.GUEST_REFUSED
                    else -> Reason.WRONG_LOGIN
                },
                e,
            )
        }
        // Samba can quietly turn an unknown user into a guest.
        if (login is Login.Account && newSession.isGuest) {
            connection.close(true)
            throw SourceException(Reason.WRONG_LOGIN)
        }
        session = newSession
        return newSession
    }

    /** Leaves the current session alone if [failed] has already been replaced by another thread. */
    @Synchronized
    private fun disconnect(failed: Session) {
        // Forced: a polite goodbye would wait for a server that may be gone.
        try {
            failed.connection.close(true)
        } catch (_: IOException) {
            // It was already closed.
        }
        if (session === failed) session = null
    }
}

private fun FileIdBothDirectoryInformation.has(attribute: FileAttributes) =
    fileAttributes and attribute.value != 0L

private fun Session.disk(id: String): DiskShare =
    connectShare(id.substringBefore('/')) as? DiskShare ?: throw SourceException(Reason.NOT_FOUND)

private fun String.pathInShare() = substringAfter('/', "").replace('/', '\\')

private fun Login.toAuthentication(): AuthenticationContext = when (this) {
    Login.Guest -> AuthenticationContext.guest()
    is Login.Account -> {
        val (domain, user) = splitDomain(username)
        AuthenticationContext(user, password.toCharArray(), domain)
    }
}

/** Anything the server didn't explicitly answer counts as a connection problem. */
private fun Exception.toSourceException(): SourceException = when (this) {
    is SourceException -> this
    is SMBApiException -> SourceException(
        when (statusCode) {
            ACCESS_DENIED_STATUS -> Reason.ACCESS_DENIED
            in notFoundStatuses -> Reason.NOT_FOUND
            in lostSessionStatuses -> Reason.UNREACHABLE
            else -> Reason.SERVER_ERROR
        },
        this,
    )
    else -> SourceException(Reason.UNREACHABLE, this)
}
