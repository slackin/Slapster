package io.github.slackin.slapster.source.ssh

import com.jcraft.jsch.ChannelSubsystem
import com.jcraft.jsch.HostKeyRepository
import com.jcraft.jsch.JSch
import com.jcraft.jsch.JSchAlgoNegoFailException
import com.jcraft.jsch.JSchException
import com.jcraft.jsch.JSchHostKeyException
import com.jcraft.jsch.KeyPair
import com.jcraft.jsch.Session
import com.jcraft.jsch.UIKeyboardInteractive
import com.jcraft.jsch.UserInfo
import io.github.slackin.slapster.login.Login
import io.github.slackin.slapster.source.SourceException
import io.github.slackin.slapster.source.SourceException.Reason
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.DataOutputStream
import java.io.IOException
import java.io.OutputStream
import java.nio.ByteBuffer
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutionException
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicInteger

private const val TIMEOUT_MS = 15_000
private const val PACKET_SIZE = 32 * 1024
private const val WINDOW_SIZE = 64 * PACKET_SIZE
private const val MAX_REPLY = 1024 * 1024

private const val HELLO = 1
private const val VERSION_REPLY = 2
private const val VERSION = 3

/** Whether this is the text of a private key, with or without a passphrase. */
fun isPrivateKey(text: String): Boolean = try {
    KeyPair.load(JSch(), text.toByteArray(), null).dispose()
    true
} catch (_: JSchException) {
    false
} catch (_: RuntimeException) {
    false // Damaged ones make the library stumble in all kinds of ways.
}

/**
 * Transfers files over SSH (SFTP version 3, draft-ietf-secsh-filexfer-02), which is also what
 * the "scp" command uses. Requests can overlap.
 *
 * JSch does the SSH part. Its own SFTP client isn't used: when a connection is lost halfway a
 * file, it can report the end of the file, or pass on bytes that never came from the server.
 */
internal class SftpConnection(address: String, port: Int, login: Login, trusted: HostKey?) : Closeable {
    private val hostKeys = HostKeyCheck(trusted)
    private val session: Session
    private val output: OutputStream
    private val waiting = ConcurrentHashMap<Int, CompletableFuture<SftpReply>>()
    private val nextId = AtomicInteger()

    /** The server's version doesn't have an ID, unlike every other reply. */
    private val greeting = CompletableFuture<SftpReply>()

    @Volatile
    private var isClosed = false

    val isOpen get() = !isClosed && session.isConnected

    init {
        session = logIn(address, port, login)
        try {
            val channel = session.openChannel("subsystem") as ChannelSubsystem
            channel.setSubsystem("sftp")
            channel.setLocalPacketSize(PACKET_SIZE)
            channel.setLocalWindowSizeMax(WINDOW_SIZE)
            channel.outputStream = Replies()
            output = channel.getOutputStream()
            channel.connect(TIMEOUT_MS)
            write(HELLO) { writeInt(VERSION) }
            if (await(greeting).type != VERSION_REPLY) throw IOException("Not SFTP")
        } catch (e: Exception) {
            val isLost = !session.isConnected || e.cause is TimeoutException || "timeout" in e.message.orEmpty()
            close()
            if (e !is JSchException && e !is IOException) throw e
            throw SourceException(if (isLost) Reason.UNREACHABLE else Reason.SFTP_MISSING, e)
        }
    }

    private fun logIn(address: String, port: Int, login: Login): Session {
        val jsch = JSch()
        jsch.hostKeyRepository = hostKeys
        if (login is Login.Key) jsch.use(login)
        val session = jsch.getSession(login.username, address, port)
        session.setConfig("StrictHostKeyChecking", "yes")
        // Certificates for servers would need the key of whoever signs them.
        session.setConfig("server_host_key", plainOnly(session.getConfig("server_host_key")))
        // Otherwise a wrong password would be sent twice, and some servers block who gets it wrong.
        session.setConfig("MaxAuthTries", "1")
        if (login is Login.Account) {
            session.setConfig("PreferredAuthentications", "password,keyboard-interactive")
            session.setPassword(login.password)
            session.userInfo = PasswordPrompt(login.password)
        } else {
            session.setConfig("PreferredAuthentications", "publickey")
        }
        session.setDaemonThread(true)
        try {
            // The time limit is only for logging in, as the connection may be idle for hours.
            session.connect(TIMEOUT_MS)
        } catch (e: JSchException) {
            throw e.toSourceException(login)
        }
        return session
    }

    private fun JSch.use(login: Login.Key) = try {
        val key = login.key.toByteArray()
        val passphrase = login.passphrase.toByteArray()
        val pair = KeyPair.load(this, key, null)
        val isUsable = !pair.isEncrypted || pair.decrypt(passphrase)
        pair.dispose()
        if (!isUsable) throw SourceException(Reason.WRONG_PASSPHRASE)
        addIdentity(login.username, key, null, passphrase)
    } catch (e: JSchException) {
        throw SourceException(Reason.KEY_REFUSED, e)
    }

    private fun JSchException.toSourceException(login: Login): SourceException {
        val text = message.orEmpty()
        val reason = when {
            this is JSchHostKeyException -> if (hostKeys.trusted == null) Reason.HOST_KEY_NEW else Reason.HOST_KEY_CHANGED
            this is JSchAlgoNegoFailException -> Reason.SSH_OUTDATED
            text.startsWith("Auth") -> when {
                login is Login.Key -> Reason.KEY_REFUSED
                // The message lists what the server would accept.
                "password" !in text && "keyboard-interactive" !in text -> Reason.KEY_NEEDED
                else -> Reason.WRONG_LOGIN
            }
            text.startsWith("connection is closed by foreign host") -> Reason.TURNED_AWAY
            else -> Reason.UNREACHABLE
        }
        return SourceException(reason, this, hostKeys.seen.takeIf { this is JSchHostKeyException })
    }

    /** Asks the server for something. Pass the result to [await]. */
    fun send(type: Int, content: DataOutputStream.() -> Unit): Future<SftpReply> {
        val id = nextId.incrementAndGet()
        val reply = CompletableFuture<SftpReply>()
        waiting[id] = reply
        // Also after the connection was lost just now, as then nobody else will.
        if (!isOpen) fail(IOException("Closed"))
        try {
            write(type) {
                writeInt(id)
                content()
            }
        } catch (e: IOException) {
            fail(e)
        }
        return reply
    }

    fun call(type: Int, content: DataOutputStream.() -> Unit): SftpReply = await(send(type, content))

    private fun write(type: Int, content: DataOutputStream.() -> Unit) {
        val body = ByteArrayOutputStream()
        DataOutputStream(body).apply { writeByte(type) }.content()
        val packet = ByteBuffer.allocate(4 + body.size()).putInt(body.size()).put(body.toByteArray()).array()
        synchronized(output) {
            output.write(packet)
            output.flush()
        }
    }

    private fun handle(packet: ByteArray) {
        val reply = SftpReply(ByteBuffer.wrap(packet))
        if (!greeting.isDone) {
            greeting.complete(reply)
        } else {
            waiting.remove(reply.int())?.complete(reply)
        }
    }

    private fun fail(cause: IOException) {
        isClosed = true
        greeting.completeExceptionally(cause)
        for (id in waiting.keys) waiting.remove(id)?.completeExceptionally(cause)
    }

    override fun close() {
        fail(IOException("Closed"))
        session.disconnect()
    }

    /** Puts the replies back together. JSch calls this from its own thread, so nothing here may wait. */
    private inner class Replies : OutputStream() {
        private val size = ByteBuffer.allocate(4)
        private var packet: ByteBuffer? = null

        override fun write(byte: Int) = write(byteArrayOf(byte.toByte()), 0, 1)

        override fun write(bytes: ByteArray, start: Int, length: Int) {
            val input = ByteBuffer.wrap(bytes, start, length)
            while (input.hasRemaining()) {
                val target = packet ?: size
                val count = minOf(input.remaining(), target.remaining())
                input.get(target.array(), target.position(), count)
                target.position(target.position() + count)
                if (target.hasRemaining()) return
                if (target === size) {
                    size.clear()
                    val next = size.getInt(0)
                    // Also what comes from servers that greet everyone with a text.
                    if (next !in 1..MAX_REPLY) throw IOException("Not SFTP")
                    packet = ByteBuffer.allocate(next)
                } else {
                    packet = null
                    handle(target.array())
                }
            }
        }

        /** The server ended it, or the connection was lost. */
        override fun close() = fail(IOException("Connection lost"))
    }

    companion object {
        fun await(reply: Future<SftpReply>): SftpReply = try {
            reply.get(TIMEOUT_MS.toLong(), TimeUnit.MILLISECONDS)
        } catch (e: ExecutionException) {
            throw e.cause as? IOException ?: IOException(e)
        } catch (e: TimeoutException) {
            throw IOException("No reply", e)
        }

        private fun plainOnly(types: String) = types.split(',').filterNot { "-cert-" in it }.joinToString(",")
    }
}

/** Remembers which key the server showed. JSch refuses all but the trusted one. */
private class HostKeyCheck(val trusted: HostKey?) : HostKeyRepository {
    @Volatile
    var seen: HostKey? = null
        private set

    override fun check(host: String?, key: ByteArray): Int {
        val shown = HostKey(key).also { seen = it }
        return when (trusted) {
            null -> HostKeyRepository.NOT_INCLUDED
            shown -> HostKeyRepository.OK
            else -> HostKeyRepository.CHANGED
        }
    }

    /** JSch looks here to ask for the kind of key that is known, as servers have several. */
    override fun getHostKey(host: String?, type: String?): Array<com.jcraft.jsch.HostKey> =
        listOfNotNull(trusted).filter { type == null || type == it.type }
            .map { com.jcraft.jsch.HostKey(host, it.bytes) }.toTypedArray()

    override fun getHostKey(): Array<com.jcraft.jsch.HostKey> = emptyArray()
    override fun getKnownHostsRepositoryID() = "Slapster"
    override fun add(hostKey: com.jcraft.jsch.HostKey?, userInfo: UserInfo?) = Unit
    override fun remove(host: String?, type: String?) = Unit
    override fun remove(host: String?, type: String?, key: ByteArray?) = Unit
}

/** Some servers ask for the password as a question, in their own language. */
private class PasswordPrompt(private val password: String) : UserInfo, UIKeyboardInteractive {
    private var wasAsked = false

    override fun promptKeyboardInteractive(
        destination: String?,
        name: String?,
        instruction: String?,
        prompt: Array<out String>,
        echo: BooleanArray,
    ): Array<String>? = when {
        prompt.isEmpty() -> emptyArray()
        // Anything else is a second question, such as for a code, that the password can't answer.
        prompt.size > 1 || echo[0] || wasAsked -> null
        else -> arrayOf(password).also { wasAsked = true }
    }

    override fun getPassphrase(): String? = null
    override fun getPassword(): String? = null
    override fun promptPassword(message: String?) = false
    override fun promptPassphrase(message: String?) = false
    override fun promptYesNo(message: String?) = false
    override fun showMessage(message: String?) = Unit
}

/** What the server answered, after the ID. Everything can fail, because servers can send anything. */
internal class SftpReply(private val content: ByteBuffer) {
    val type = read { content.get().toInt() and 0xFF }

    fun int(): Int = read { content.getInt() }

    fun long(): Long = read { content.getLong() }

    /** Without reading it. */
    fun nextInt(): Int = read { content.getInt(content.position()) }

    fun bytes(): ByteArray {
        val size = int()
        if (size !in 0..content.remaining()) throw IOException("Broken reply")
        return ByteArray(size).also(content::get)
    }

    private inline fun <T> read(value: () -> T): T = try {
        value()
    } catch (e: RuntimeException) {
        throw IOException("Broken reply", e)
    }
}
