package io.github.slackin.slapster.source.nfs

import java.io.Closeable
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.ByteBuffer
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutionException
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

private const val CONNECT_TIMEOUT_MS = 5_000
private const val REPLY_TIMEOUT_S = 15L
private const val MAX_REPLY = 16 * 1024 * 1024
private const val LAST_FRAGMENT = 1 shl 31
private const val CALL = 0
private const val RPC_VERSION = 2
private const val AUTH_NONE = 0
private const val AUTH_SYS = 1

/** The first user on most home servers, whose files are most likely the music. */
private const val USER = 1000

/** The server answered, but refused the call itself. */
internal class RpcRefusedException : IOException("Refused")

/** A connection for remote procedure calls (ONC RPC, RFC 5531). Calls can overlap. */
internal class RpcConnection(address: String, port: Int) : Closeable {
    private val socket = Socket().apply {
        connect(InetSocketAddress(address, port), CONNECT_TIMEOUT_MS)
        tcpNoDelay = true
        keepAlive = true
    }
    private val output = DataOutputStream(socket.getOutputStream().buffered())
    private val waiting = ConcurrentHashMap<Int, CompletableFuture<XdrReader>>()
    private val nextId = AtomicInteger(System.nanoTime().toInt())

    @Volatile
    var isOpen = true
        private set

    init {
        thread(isDaemon = true, name = "RPC replies from $address") { readReplies() }
    }

    /** Sends a call. Pass the result to [await]. */
    fun send(program: Int, version: Int, procedure: Int, arguments: XdrWriter.() -> Unit = {}): Future<XdrReader> {
        val id = nextId.incrementAndGet()
        val credentials = XdrWriter().int(0).string("slapster").int(USER).int(USER).int(1).int(USER).toByteArray()
        val call = XdrWriter()
            .int(id).int(CALL).int(RPC_VERSION).int(program).int(version).int(procedure)
            .int(AUTH_SYS).opaque(credentials)
            .int(AUTH_NONE).int(0)
            .apply(arguments)
            .toByteArray()
        val reply = CompletableFuture<XdrReader>()
        waiting[id] = reply
        if (!isOpen) reply.completeExceptionally(IOException("Closed"))
        try {
            synchronized(output) {
                output.writeInt(call.size or LAST_FRAGMENT)
                output.write(call)
                output.flush()
            }
        } catch (e: IOException) {
            fail(e)
        }
        return reply
    }

    fun call(program: Int, version: Int, procedure: Int, arguments: XdrWriter.() -> Unit = {}): XdrReader =
        await(send(program, version, procedure, arguments))

    private fun readReplies() {
        try {
            val input = DataInputStream(socket.getInputStream().buffered(64 * 1024))
            while (true) {
                var message = ByteArray(0)
                do {
                    val header = input.readInt()
                    val size = header and LAST_FRAGMENT.inv()
                    if (message.size + size > MAX_REPLY) throw IOException("Reply too long")
                    val start = message.size
                    message = message.copyOf(start + size)
                    input.readFully(message, start, size)
                } while (header and LAST_FRAGMENT == 0)
                handle(XdrReader(ByteBuffer.wrap(message)))
            }
        } catch (e: IOException) {
            fail(e)
        }
    }

    private fun handle(reply: XdrReader) {
        val call = waiting.remove(reply.int()) ?: return
        reply.int() // Says that it's a reply.
        val isAccepted = reply.int() == 0
        if (isAccepted) {
            reply.int()
            reply.opaque() // The server's credentials.
        }
        if (isAccepted && reply.int() == 0) call.complete(reply) else call.completeExceptionally(RpcRefusedException())
    }

    private fun fail(cause: IOException) {
        close()
        for (id in waiting.keys.toList()) waiting.remove(id)?.completeExceptionally(cause)
    }

    override fun close() {
        isOpen = false
        try {
            socket.close()
        } catch (_: IOException) {
            // It was already closed.
        }
    }

    companion object {
        fun await(reply: Future<XdrReader>): XdrReader = try {
            reply.get(REPLY_TIMEOUT_S, TimeUnit.SECONDS)
        } catch (e: ExecutionException) {
            throw e.cause as? IOException ?: IOException(e)
        } catch (e: TimeoutException) {
            throw IOException("No reply", e)
        }
    }
}
