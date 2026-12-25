package io.github.slackin.slapster.source.nfs

import io.github.slackin.slapster.source.MusicSource
import io.github.slackin.slapster.source.SourceEntry
import io.github.slackin.slapster.source.SourceException
import io.github.slackin.slapster.source.SourceException.Reason
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Future

private const val PORTMAPPER = 100000
private const val PORTMAPPER_PORT = 111
private const val GET_PORT = 3
private const val TCP = 6

private const val MOUNT = 100005
private const val MOUNT_FOLDER = 1
private const val MOUNT_LIST = 5

private const val NFS = 100003
private const val LOOKUP = 3
private const val READ = 6
private const val READ_FOLDER = 17
private const val SERVER_INFO = 19

private const val VERSION = 3
private const val ATTRIBUTES_SIZE = 84
private const val TYPE_FILE = 1
private const val TYPE_FOLDER = 2
private const val FOLDER_REPLY_SIZE = 256 * 1024
private const val MAX_READ = 512 * 1024

/** How many parts of a file are asked for ahead, so that the distance to the server matters less. */
private const val READS_AHEAD = 4

private const val PERMISSION = 1
private const val NOT_FOUND = 2
private const val ACCESS = 13
private const val NOT_A_FOLDER = 20
private const val STALE = 70
private const val BAD_HANDLE = 10001

/**
 * A server with NFS version 3 (RFC 1813). IDs are paths on the server.
 *
 * Servers on Linux only accept clients that use a port below 1024 by default,
 * which Android apps can't. They need the "insecure" option for the folder.
 */
class NfsSource(
    private val address: String,
    private val beforeConnect: () -> Unit = {},
    private val portmapperPort: Int = PORTMAPPER_PORT,
) : MusicSource {
    private class Session(val nfs: RpcConnection, val mountPort: Int) {
        val handles = ConcurrentHashMap<String, ByteArray>()

        @Volatile
        var exports: List<String>? = null

        @Volatile
        var readSize = 0
    }

    private var session: Session? = null

    override fun list(folderId: String?): List<SourceEntry> = onServer { session ->
        if (folderId == null) {
            exports(session).map { SourceEntry(it, it, isFolder = true) }
        } else {
            listFolder(session, folderId).sortedWith(compareBy({ !it.isFolder }, { it.name.lowercase() }))
        }
    }

    override fun open(fileId: String, offset: Long): InputStream = onServer { session ->
        val handle = handle(session, fileId)
        if (session.readSize == 0) session.readSize = findReadSize(session, handle)
        Content(session, handle, offset).apply { readAhead() }
    }

    @Synchronized
    override fun close() {
        session?.nfs?.close()
        session = null
    }

    // Finding things

    private fun exports(session: Session): List<String> = session.exports ?: mountCall(session, MOUNT_LIST).let { reply ->
        buildList {
            while (reply.boolean()) {
                add(reply.string())
                while (reply.boolean()) reply.string() // Who it is for.
            }
        }.distinct().sortedBy { it.lowercase() }.also { session.exports = it }
    }

    /** What NFS calls a file or folder, found by its path if it isn't known yet. */
    private fun handle(session: Session, path: String): ByteArray {
        session.handles[path]?.let { return it }
        val export = exports(session).filter { path == it || path.startsWith(it.trimEnd('/') + "/") }.maxByOrNull { it.length }
            ?: throw SourceException(Reason.NOT_FOUND)
        var current = export
        var handle = session.handles.getOrPut(export) { mount(session, export) }
        for (name in path.removePrefix(export).split('/').filter { it.isNotEmpty() }) {
            current = child(current, name)
            handle = session.handles[current] ?: lookUp(session, handle, name).also { session.handles[current] = it }
        }
        return handle
    }

    private fun mount(session: Session, export: String): ByteArray {
        val reply = mountCall(session, MOUNT_FOLDER) { string(export) }
        return when (reply.int()) {
            0 -> reply.opaque()
            PERMISSION, ACCESS -> throw SourceException(Reason.NFS_REFUSED)
            NOT_FOUND, NOT_A_FOLDER -> throw SourceException(Reason.NOT_FOUND)
            else -> throw SourceException(Reason.SERVER_ERROR)
        }
    }

    private fun lookUp(session: Session, folder: ByteArray, name: String): ByteArray {
        val reply = session.nfs.call(NFS, VERSION, LOOKUP) { opaque(folder).string(name) }
        checkStatus(reply.int())
        return reply.opaque()
    }

    private fun listFolder(session: Session, path: String): List<SourceEntry> {
        val handle = handle(session, path)
        val entries = mutableListOf<SourceEntry>()
        var cookie = 0L
        var verifier = ByteArray(8)
        while (true) {
            val reply = session.nfs.call(NFS, VERSION, READ_FOLDER) {
                opaque(handle).long(cookie).fixed(verifier).int(FOLDER_REPLY_SIZE / 8).int(FOLDER_REPLY_SIZE)
            }
            checkStatus(reply.int())
            reply.attributes()
            verifier = reply.fixed(8)
            val before = cookie
            while (reply.boolean()) {
                reply.long()
                val name = reply.string()
                cookie = reply.long()
                val attributes = reply.attributes()
                val file = if (reply.boolean()) reply.opaque() else null
                if (name.startsWith(".")) continue
                val id = child(path, name)
                if (file != null) session.handles[id] = file
                when (attributes?.type) {
                    TYPE_FOLDER -> entries += SourceEntry(id, name, isFolder = true)
                    TYPE_FILE -> entries += SourceEntry(id, name, isFolder = false, attributes.size)
                    // Links and devices are left out.
                }
            }
            if (reply.boolean() || cookie == before) return entries
        }
    }

    private fun child(path: String, name: String) = "${path.trimEnd('/')}/$name"

    private fun findReadSize(session: Session, handle: ByteArray): Int {
        val reply = session.nfs.call(NFS, VERSION, SERVER_INFO) { opaque(handle) }
        checkStatus(reply.int())
        reply.attributes()
        val largest = reply.int()
        return if (largest <= 0) MAX_READ else largest.coerceIn(4096, MAX_READ)
    }

    // Reading

    private inner class Content(
        private val session: Session,
        private val handle: ByteArray,
        private var position: Long,
    ) : InputStream() {
        private val asked = ArrayDeque<Future<XdrReader>>()
        private var nextToAsk = position
        private var part = ByteArray(0)
        private var used = 0
        private var isAtEnd = false

        fun readAhead() {
            while (asked.size < READS_AHEAD) {
                val from = nextToAsk
                asked += session.nfs.send(NFS, VERSION, READ) { opaque(handle).long(from).int(session.readSize) }
                nextToAsk += session.readSize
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

        private fun nextPart() = reading(session) {
            readAhead()
            val reply = RpcConnection.await(asked.removeFirst())
            checkStatus(reply.int())
            reply.attributes()
            reply.int()
            isAtEnd = reply.boolean()
            part = reply.opaque()
            used = 0
            position += part.size
            if (part.isEmpty()) isAtEnd = true
            if (!isAtEnd && part.size < session.readSize) {
                // The server sent less than asked, so the rest was asked for from the wrong place.
                asked.clear()
                nextToAsk = position
            }
        }

        override fun close() = asked.clear()
    }

    // The connection

    /** Runs [action], once more on a new connection if an idle one turned out to be dead. */
    private fun <T> onServer(action: (Session) -> T): T {
        val existing = synchronized(this) { session?.takeIf { it.nfs.isOpen } }
        if (existing != null) {
            try {
                return reading(existing) { action(existing) }
            } catch (e: SourceException) {
                if (e.reason != Reason.UNREACHABLE) throw e
            }
        }
        val session = try {
            connect()
        } catch (e: IOException) {
            throw e as? SourceException ?: SourceException(Reason.UNREACHABLE, e)
        }
        return reading(session) { action(session) }
    }

    private fun <T> reading(session: Session, action: () -> T): T = try {
        action()
    } catch (e: SourceException) {
        if (e.reason == Reason.UNREACHABLE) session.nfs.close()
        throw e
    } catch (e: RpcRefusedException) {
        throw SourceException(Reason.NFS_REFUSED, e)
    } catch (e: IOException) {
        session.nfs.close()
        throw SourceException(Reason.UNREACHABLE, e)
    }

    @Synchronized
    private fun connect(): Session {
        session?.takeIf { it.nfs.isOpen }?.let { return it }
        beforeConnect()
        val (mountPort, nfsPort) = RpcConnection(address, portmapperPort).use { ports ->
            portOf(ports, MOUNT) to portOf(ports, NFS)
        }
        if (mountPort == 0 || nfsPort == 0) throw SourceException(Reason.NFS_VERSION)
        return Session(RpcConnection(address, nfsPort), mountPort).also { session = it }
    }

    private fun portOf(portmapper: RpcConnection, program: Int): Int =
        portmapper.call(PORTMAPPER, 2, GET_PORT) { int(program).int(VERSION).int(TCP).int(0) }.int()

    /** Mounting is a service of its own, and only needed now and then. */
    private fun mountCall(session: Session, procedure: Int, arguments: XdrWriter.() -> Unit = {}): XdrReader =
        RpcConnection(address, session.mountPort).use { it.call(MOUNT, VERSION, procedure, arguments) }

    private fun checkStatus(status: Int) {
        throw SourceException(
            when (status) {
                0 -> return
                PERMISSION, ACCESS -> Reason.ACCESS_DENIED
                NOT_FOUND, NOT_A_FOLDER -> Reason.NOT_FOUND
                // The server restarted, or the file was replaced. A new connection looks it up again.
                STALE, BAD_HANDLE -> Reason.UNREACHABLE
                else -> Reason.SERVER_ERROR
            },
        )
    }
}

private class Attributes(val type: Int, val size: Long)

private fun XdrReader.attributes(): Attributes? {
    if (!boolean()) return null
    val type = int()
    skip(16) // Permissions and owner.
    val size = long()
    skip(ATTRIBUTES_SIZE - 4 - 16 - 8)
    return Attributes(type, size)
}
