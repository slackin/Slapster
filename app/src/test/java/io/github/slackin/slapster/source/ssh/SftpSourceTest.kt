package io.github.slackin.slapster.source.ssh

import io.github.slackin.slapster.login.Login
import io.github.slackin.slapster.source.DroppingProxy
import io.github.slackin.slapster.source.SourceException
import io.github.slackin.slapster.source.SourceException.Reason
import io.github.slackin.slapster.source.readAll
import java.io.File
import java.io.InputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test

private fun failure(action: () -> Unit): SourceException =
    assertThrows(SourceException::class.java) { action() }

class SftpSourceTest {
    @Test
    fun `nothing listening is unreachable`() = assertEquals(
        Reason.UNREACHABLE,
        failure { SftpSource("127.0.0.1", Login.Account("sam", "x"), { null }, port = 1).list() }.reason,
    )

    @Test
    fun `guests aren't let in`() = assertEquals(
        Reason.GUEST_REFUSED,
        failure { SftpSource("127.0.0.1", Login.Guest, { null }, port = 1).list() }.reason,
    )

    @Test
    fun `a server that hangs up at once turned us away`() {
        ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { server ->
            thread(isDaemon = true) {
                server.accept().use { it.getOutputStream().write("Not allowed at this time\r\n".toByteArray()) }
            }
            val source = SftpSource("127.0.0.1", Login.Account("sam", "x"), { null }, server.localPort)
            assertEquals(Reason.TURNED_AWAY, failure { source.list() }.reason)
        }
    }

    @Test
    fun `other files aren't keys`() {
        assertFalse(isPrivateKey(""))
        assertFalse(isPrivateKey("#EXTM3U\n01.flac"))
        assertFalse(isPrivateKey("ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAIB sam@home"))
        assertFalse(isPrivateKey("-----BEGIN OPENSSH PRIVATE KEY-----\nbm90IGEga2V5\n-----END OPENSSH PRIVATE KEY-----\n"))
    }

    /**
     * Needs OpenSSH on 127.0.0.1 with user "sam" and password "correct". Its home folder
     * has a folder "Music" with
     * - `Ärtist/Album? *[1] \ "x"`, holding 01.flac (3,000,000 bytes, byte n is n % 251),
     *   even.flac (its first 65,536 bytes) and empty.flac
     * - many/, holding 000.mp3 to 499.mp3, which have as many bytes as their name says
     * - .hidden, and locked/, a folder sam can't open
     * - "link to album", "link to song.flac" and "link to nothing"
     *
     * SLAPSTER_TEST_SSH_KEYS is a folder with keys that sam can log in with: ed25519, rsa and
     * ecdsa, and ed25519_locked and rsa_pem_locked with the passphrase "open sesame". The key
     * "stranger" doesn't work.
     *
     * The other ports are for servers that only accept keys, that ask for the password as a
     * question (keyboard-interactive), without SFTP, and with only outdated encryption. They
     * can be left out.
     */
    class RealServer {
        private val sam = Login.Account("sam", "correct")
        private val album = """Ärtist/Album? *[1] \ "x""""
        private val expected = ByteArray(3_000_000) { (it % 251).toByte() }
        private var port = 0

        @Before
        fun findServer() {
            port = port("SSH")
        }

        private fun port(name: String): Int {
            val setting = System.getenv("SLAPSTER_TEST_${name}_PORT")?.toInt()
            assumeTrue(setting != null)
            return setting!!
        }

        /** Trusts whatever is there, as the user would when asked. */
        private fun keyOf(port: Int): HostKey =
            failure { SftpSource("127.0.0.1", sam, { null }, port).list() }.hostKey!!

        private fun source(login: Login = sam, port: Int = this.port): SftpSource {
            val key = keyOf(port)
            return SftpSource("127.0.0.1", login, { key }, port)
        }

        private fun reason(login: Login, port: Int = this.port) = failure { source(login, port).use { it.list() } }.reason

        private fun InputStream.readAll() = use { it.readBytes() }

        @Test
        fun `lists and reads`() = source().use { source ->
            val (home, root) = source.list()
            assertEquals("/", root.id)
            assertTrue(source.list(root.id).any { it.name == "usr" && it.isFolder })
            assertTrue(source.list(root.id).none { it.name == "proc" || it.name == "etc" })
            val music = source.list(home.id).single()
            assertEquals("Music", music.name)

            val entries = source.list(music.id)
            assertEquals(
                listOf("link to album", "locked", "many", "Ärtist", "link to song.flac"),
                entries.map { it.name },
            )
            assertEquals(3_000_000L, entries.last().sizeBytes)
            assertEquals(listOf("01.flac", "empty.flac", "even.flac"), source.list(entries.first().id).map { it.name })
            assertArrayEquals(expected, source.open(entries.last().id).readAll())

            val songs = source.list("${music.id}/$album")
            assertEquals(listOf(3_000_000L, 0L, 65_536L), songs.map { it.sizeBytes })
            assertArrayEquals(expected, source.open(songs[0].id).readAll())
            assertEquals(0, source.open(songs[1].id).readAll().size)
            assertArrayEquals(expected.copyOf(65_536), source.open(songs[2].id).readAll())
            for (offset in listOf(1, 65_535, 2_345_678, 2_999_999, 3_000_000, 4_000_000)) {
                val rest = source.open(songs[0].id, offset.toLong()).readAll()
                assertArrayEquals(expected.copyOfRange(minOf(offset, 3_000_000), 3_000_000), rest)
            }
            val many = source.list("${music.id}/many")
            assertEquals((0L..499L).toList(), many.map { it.sizeBytes })
        }

        @Test
        fun `several reads at once survive dropped connections`() {
            val key = keyOf(port)
            DroppingProxy(port, dropAfterBytes = 7_000_000).use { proxy ->
                SftpSource("127.0.0.1", sam, { key }, proxy.port).use { source ->
                    val id = "${source.list().first().id}/Music/$album/01.flac"
                    val readers = Executors.newFixedThreadPool(4)
                    val results = (1..24).map { readers.submit(Callable { source.readAll(id) }) }
                    results.forEach { assertArrayEquals(expected, it.get(60, TimeUnit.SECONDS)) }
                    readers.shutdown()
                }
                assertTrue("dropped ${proxy.drops}", proxy.drops >= 5)
            }
        }

        @Test
        fun `a server that restarted is found again, and open files say so`() = source().use { source ->
            val music = "${source.list().first().id}/Music"
            val content = source.open("$music/$album/01.flac")
            assertEquals(0, content.read())
            source.close()
            assertEquals(Reason.UNREACHABLE, failure { content.readAll() }.reason)
            assertEquals(5, source.list(music).size)
        }

        @Test
        fun `stopping halfway leaves the connection usable`() = source().use { source ->
            val music = "${source.list().first().id}/Music"
            repeat(300) {
                source.open("$music/$album/01.flac", it * 1000L).use { content ->
                    assertEquals((it * 1000) % 251, content.read())
                }
            }
            assertEquals(5, source.list(music).size)
        }

        @Test
        fun `reports what went wrong`() {
            assertEquals(Reason.WRONG_LOGIN, reason(Login.Account("sam", "wrong")))
            assertEquals(Reason.WRONG_LOGIN, reason(Login.Account("sam", "")))
            assertEquals(Reason.WRONG_LOGIN, reason(Login.Account("nobody here", "correct")))
            source().use { source ->
                val music = "${source.list().first().id}/Music"
                assertEquals(Reason.NOT_FOUND, failure { source.list("$music/nope") }.reason)
                assertEquals(Reason.NOT_FOUND, failure { source.open("$music/nope.flac") }.reason)
                assertEquals(Reason.ACCESS_DENIED, failure { source.list("$music/locked") }.reason)
                assertEquals(5, source.list(music).size)
            }
        }

        @Test
        fun `only sends the login to a server that is trusted`() {
            val first = failure { SftpSource("127.0.0.1", sam, { null }, port).list() }
            assertEquals(Reason.HOST_KEY_NEW, first.reason)
            assertEquals("ssh-ed25519", first.hostKey!!.type)
            assertTrue(Regex("SHA256:[A-Za-z0-9+/]{43}").matches(first.hostKey!!.fingerprint))
            val other = HostKey(first.hostKey!!.bytes.also { it[it.size - 1] = (it[it.size - 1] + 1).toByte() })
            val changed = failure { SftpSource("127.0.0.1", sam, { other }, port).list() }
            assertEquals(Reason.HOST_KEY_CHANGED, changed.reason)
            assertEquals(first.hostKey, changed.hostKey)
            assertNull(failure { source(Login.Account("sam", "wrong")).list() }.hostKey)
        }

        @Test
        fun `logs in with keys`() {
            val folder = System.getenv("SLAPSTER_TEST_SSH_KEYS")
            assumeTrue(folder != null)
            fun key(name: String, passphrase: String = "") =
                Login.Key("sam", File(folder, name).readText().also { assertTrue(name, isPrivateKey(it)) }, passphrase)
            for (name in listOf("ed25519", "rsa", "ecdsa")) {
                assertEquals(name, 2, source(key(name)).use { it.list() }.size)
            }
            for (name in listOf("ed25519_locked", "rsa_pem_locked")) {
                assertEquals(name, 2, source(key(name, "open sesame")).use { it.list() }.size)
                assertEquals(name, Reason.WRONG_PASSPHRASE, reason(key(name, "wrong")))
                assertEquals(name, Reason.WRONG_PASSPHRASE, reason(key(name)))
            }
            assertEquals(Reason.KEY_REFUSED, reason(key("stranger")))
            assertEquals(Reason.KEY_REFUSED, reason(Login.Key("sam", "not a key", "")))
            assertFalse(isPrivateKey(File(folder, "ed25519.pub").readText()))
        }

        @Test
        fun `passwords can be refused altogether`() =
            assertEquals(Reason.KEY_NEEDED, reason(sam, port("SSH_KEYS_ONLY")))

        @Test
        fun `answers a server that asks for the password as a question`() {
            val port = port("SSH_QUESTION")
            assertEquals(2, source(sam, port).use { it.list() }.size)
            assertEquals(Reason.WRONG_LOGIN, reason(Login.Account("sam", "wrong"), port))
        }

        @Test
        fun `says if there is no SFTP`() = assertEquals(Reason.SFTP_MISSING, reason(sam, port("SSH_NO_SFTP")))

        @Test
        fun `says if a server is too old`() = assertEquals(
            Reason.SSH_OUTDATED,
            failure { SftpSource("127.0.0.1", sam, { null }, port("SSH_OUTDATED")).list() }.reason,
        )
    }
}
