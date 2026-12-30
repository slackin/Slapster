package io.github.slackin.slapster.source.ssh

import io.github.slackin.slapster.login.Login
import io.github.slackin.slapster.source.MusicSource
import io.github.slackin.slapster.source.SourceEntry
import io.github.slackin.slapster.source.SourceException
import io.github.slackin.slapster.source.SourceException.Reason
import java.io.DataOutputStream
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.Future

private const val SSH_PORT = 22

private const val OPEN = 3
private const val CLOSE = 4
private const val READ = 5
private const val OPEN_FOLDER = 11
private const val READ_FOLDER = 12
private const val REAL_PATH = 16
private const val ATTRIBUTES = 17

private const val STATUS = 101
private const val HANDLE = 102
private const val DATA = 103
private const val NAMES = 104
private const val ATTRIBUTES_REPLY = 105

private const val AT_END = 1
private const val NO_SUCH_FILE = 2
private const val PERMISSION_DENIED = 3

private const val FOR_READING = 1

private const val HAS_SIZE = 1
private const val HAS_OWNER = 2
private const val HAS_PERMISSIONS = 4
private const val HAS_TIMES = 8
private const val HAS_MORE = 1 shl 31

private const val TYPE_MASK = 0xF000
private const val TYPE_FOLDER = 0x4000
private const val TYPE_FILE = 0x8000
private const val TYPE_LINK = 0xA000

/** Every server has to support reading this much at once. */
private const val PART_SIZE = 32 * 1024

/**
 * How many parts of a file are asked for ahead, so that the distance to the server matters
 * less. It starts with a few, as players often only read a little before they jump.
 */
private const val FIRST_READS_AHEAD = 2
private const val MAX_READS_AHEAD = 16

private const val LINKS_AT_ONCE = 64

/**
 * Parts of the server's system itself. They would only bury the folders with music, and
 * looking through them for what is on the device takes long.
 */
private val systemFolders =
    setOf("bin", "boot", "dev", "etc", "lib", "lib32", "lib64", "libx32", "lost+found", "proc", "sbin", "sys")

/** A server with SSH, which is read through SFTP. IDs are paths on the server. */
class SftpSource(
    private val address: String,
    private val login: Login,
    /** The key that the user trusts for this address, if there is one. */
    private val trustedKey: () -> HostKey?,
    private val port: Int = SSH_PORT,
    private val beforeConnect: () -> Unit = {},
) : MusicSource {
    private var connection: SftpConnection? = null
    private var wasConnected = false

    /** The top level is the user's own folder and "/", as music is often kept outside of the first. */
    override fun list(folderId: String?): List<SourceEntry> = onServer { connection ->
        val home = if (folderId == null) homeOf(connection) else null
        if (home == null || home == "/") {
            listFolder(connection, folderId ?: "/")
                .filterNot { folderId == "/" && it.name in systemFolders }
                .sortedWith(compareBy({ !it.isFolder }, { it.name.lowercase() }))
        } else {
            listOf(home, "/").map { SourceEntry(it, it, isFolder = true) }
        }
    }

    override fun open(fileId: String, offset: Long): InputStream = onServer { connection ->
        val handle = connection.call(OPEN) {
            path(fileId)
            writeInt(FOR_READING)
            writeInt(0) // No attributes.
        }.expect(HANDLE).bytes()
        Content(connection, handle, offset).apply { readAhead() }
    }

    @Synchronized
    override fun close() {
        connection?.close()
        connection = null
    }

    private fun homeOf(connection: SftpConnection): String {
        val reply = connection.call(REAL_PATH) { path(".") }.expect(NAMES)
        reply.int()
        return String(reply.bytes())
    }

    private fun listFolder(connection: SftpConnection, path: String): List<SourceEntry> {
        val handle = connection.call(OPEN_FOLDER) { path(path) }.expect(HANDLE).bytes()
        val entries = mutableListOf<SourceEntry>()
        val links = mutableListOf<SourceEntry>()
        try {
            while (true) {
                val reply = connection.call(READ_FOLDER) { bytes(handle) }.unlessAtEnd(NAMES) ?: break
                repeat(reply.int()) {
                    val name = String(reply.bytes())
                    val description = String(reply.bytes())
                    val attributes = reply.attributes(description)
                    if (name.startsWith(".")) return@repeat
                    val entry = SourceEntry("${path.trimEnd('/')}/$name", name, isFolder = false)
                    if (attributes.type == TYPE_LINK) links += entry else attributes.describe(entry)?.let(entries::add)
                }
            }
        } finally {
            connection.send(CLOSE) { bytes(handle) }
        }
        return entries + links.chunked(LINKS_AT_ONCE).flatMap { followLinks(connection, it) }
    }

    /** What the links lead to. Those that lead nowhere are left out. */
    private fun followLinks(connection: SftpConnection, links: List<SourceEntry>): List<SourceEntry> =
        links.map { it to connection.send(ATTRIBUTES) { path(it.id) } }.mapNotNull { (link, asked) ->
            val reply = SftpConnection.await(asked)
            if (reply.type == ATTRIBUTES_REPLY) reply.attributes().describe(link) else null
        }

    private inner class Content(
        private val connection: SftpConnection,
        private val handle: ByteArray,
        private var nextToAsk: Long,
    ) : InputStream() {
        private inner class Asked(val from: Long, val size: Int) {
            val reply: Future<SftpReply> = connection.send(READ) {
                bytes(handle)
                writeLong(from)
                writeInt(size)
            }
        }

        private val asked = ArrayDeque<Asked>()
        private var readsAhead = FIRST_READS_AHEAD
        private var part = ByteArray(0)
        private var used = 0
        private var isAtEnd = false
        private var isClosed = false

        fun readAhead() {
            while (asked.size < readsAhead) {
                asked += Asked(nextToAsk, PART_SIZE)
                nextToAsk += PART_SIZE
            }
        }

        override fun read(): Int {
            val one = ByteArray(1)
            return if (read(one, 0, 1) < 0) -1 else one[0].toInt() and 0xFF
        }

        override fun read(buffer: ByteArray, start: Int, length: Int): Int {
            if (length == 0) return 0
            while (used == part.size) {
                if (isAtEnd) return -1
                nextPart()
            }
            val count = minOf(length, part.size - used)
            part.copyInto(buffer, start, used, used + count)
            used += count
            return count
        }

        private fun nextPart() = reading(connection) {
            readAhead()
            val next = asked.removeFirst()
            val bytes = SftpConnection.await(next.reply).unlessAtEnd(DATA)?.bytes()
            if (bytes == null || bytes.isEmpty()) {
                isAtEnd = true
                return@reading
            }
            if (bytes.size > next.size) throw IOException("More than was asked for")
            part = bytes
            used = 0
            // Servers may send less than asked, so the rest comes before what follows.
            if (bytes.size < next.size) asked.addFirst(Asked(next.from + bytes.size, next.size - bytes.size))
            if (readsAhead < MAX_READS_AHEAD) readsAhead++
        }

        override fun close() {
            if (isClosed) return
            isClosed = true
            isAtEnd = true
            part = ByteArray(0)
            used = 0
            asked.clear()
            connection.send(CLOSE) { bytes(handle) }
        }
    }

    // The connection

    /** Runs [action], once more on a new connection if an idle one turned out to be dead. */
    private fun <T> onServer(action: (SftpConnection) -> T): T {
        val existing = synchronized(this) { connection?.takeIf { it.isOpen } }
        if (existing != null) {
            try {
                return reading(existing) { action(existing) }
            } catch (e: SourceException) {
                if (e.reason != Reason.UNREACHABLE) throw e
            }
        }
        val connection = connect()
        return reading(connection) { action(connection) }
    }

    private fun <T> reading(connection: SftpConnection, action: () -> T): T = try {
        action()
    } catch (e: SourceException) {
        throw e
    } catch (e: IOException) {
        connection.close()
        throw SourceException(Reason.UNREACHABLE, e)
    }

    @Synchronized
    private fun connect(): SftpConnection {
        connection?.takeIf { it.isOpen }?.let { return it }
        if (login is Login.Guest) throw SourceException(Reason.GUEST_REFUSED)
        beforeConnect()
        return try {
            SftpConnection(address, port, login, trustedKey())
        } catch (e: SourceException) {
            // It let us in before, so it's worth trying again.
            throw if (wasConnected && e.reason == Reason.TURNED_AWAY) SourceException(Reason.UNREACHABLE, e) else e
        }.also {
            connection = it
            wasConnected = true
        }
    }
}

private class Attributes(val type: Int?, val size: Long?) {
    /** Null for what is neither a file nor a folder. */
    fun describe(entry: SourceEntry): SourceEntry? = when (type) {
        TYPE_FOLDER -> entry.copy(isFolder = true)
        TYPE_FILE -> entry.copy(isFolder = false, sizeBytes = size)
        else -> null
    }
}

/** [description] is a line as "ls -l" shows it, for servers that leave out the type. */
private fun SftpReply.attributes(description: String = ""): Attributes {
    val flags = int()
    val size = if (flags and HAS_SIZE != 0) long() else null
    if (flags and HAS_OWNER != 0) long()
    val permissions = if (flags and HAS_PERMISSIONS != 0) int() else null
    if (flags and HAS_TIMES != 0) long()
    if (flags and HAS_MORE != 0) repeat(2 * int()) { bytes() }
    val type = permissions?.and(TYPE_MASK)?.takeIf { it != 0 } ?: when (description.firstOrNull()) {
        'd' -> TYPE_FOLDER
        'l' -> TYPE_LINK
        '-' -> TYPE_FILE
        else -> null
    }
    return Attributes(type, size)
}

private fun SftpReply.expect(expected: Int): SftpReply = when (type) {
    expected -> this
    STATUS -> throw SourceException(
        when (int()) {
            NO_SUCH_FILE -> Reason.NOT_FOUND
            PERMISSION_DENIED -> Reason.ACCESS_DENIED
            else -> Reason.SERVER_ERROR
        },
    )
    else -> throw IOException("Unexpected reply")
}

private fun DataOutputStream.bytes(value: ByteArray) {
    writeInt(value.size)
    write(value)
}

private fun DataOutputStream.path(value: String) = bytes(value.toByteArray())

/** Null if there is nothing more to read. */
private fun SftpReply.unlessAtEnd(expected: Int): SftpReply? =
    if (type == STATUS && nextInt() == AT_END) null else expect(expected)
