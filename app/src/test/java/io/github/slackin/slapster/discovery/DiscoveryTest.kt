package io.github.slackin.slapster.discovery

import io.github.slackin.slapster.source.Protocol
import io.github.slackin.slapster.source.Server
import io.github.slackin.slapster.with
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DiscoveryTest {
    private fun ip(vararg parts: Int) = parts.map { it.toByte() }.toByteArray()

    @Test
    fun `a home network scans every address but our own`() {
        val hosts = hostsToScan(ip(192, 168, 1, 58), 24)
        assertEquals(253, hosts.size)
        assertEquals("192.168.1.1", hosts.first())
        assertEquals("192.168.1.254", hosts.last())
        assertFalse("192.168.1.58" in hosts)
    }

    @Test
    fun `small and huge networks are handled`() {
        assertEquals(listOf("10.0.0.5"), hostsToScan(ip(10, 0, 0, 6), 30))
        assertEquals(emptyList<String>(), hostsToScan(ip(10, 0, 0, 6), 32))
        val huge = hostsToScan(ip(10, 200, 3, 4), 8)
        assertEquals(253, huge.size)
        assertTrue(huge.all { it.startsWith("10.200.3.") })
    }

    @Test
    fun `NetBIOS query has the standard length`() = assertEquals(50, netBiosNameQuery().size)

    @Test
    fun `NetBIOS reply gives the computer name, not the workgroup`() {
        fun entry(name: String, suffix: Int, flags: Int) =
            name.padEnd(15).toByteArray() + byteArrayOf(suffix.toByte(), flags.toByte(), 0)
        val reply = ByteArray(56) + byteArrayOf(2) +
            entry("WORKGROUP", 0, 0x84) + entry("MUSICBOX", 0, 0x04)
        assertEquals("MUSICBOX", parseNetBiosName(reply))
        assertNull(parseNetBiosName(reply.copyOf(80)))
        assertNull(parseNetBiosName(ByteArray(3)))
    }

    private fun ssdpReply(type: String, location: String) =
        "HTTP/1.1 200 OK\r\nLocation: $location\r\nST: $type\r\n\r\n"

    @Test
    fun `only media servers describing themselves are accepted`() {
        val server = "urn:schemas-upnp-org:device:MediaServer:1"
        val url = "http://192.168.1.9:8200/rootDesc.xml"
        assertEquals(url, parseMediaServerLocation(ssdpReply(server, url), "192.168.1.9"))
        assertNull(parseMediaServerLocation(ssdpReply(server, url), "192.168.1.10"))
        assertNull(parseMediaServerLocation(ssdpReply("upnp:rootdevice", url), "192.168.1.9"))
        assertNull(parseMediaServerLocation(ssdpReply(server, "file:///etc/hosts"), "192.168.1.9"))
        assertNull(parseMediaServerLocation("", "192.168.1.9"))
    }

    @Test
    fun `a server's name replaces its unnamed entry and order is numeric`() {
        val servers = emptyList<Server>()
            .with(Server(Protocol.SMB, "10.0.0.20"))
            .with(Server(Protocol.SMB, "10.0.0.3"))
            .with(Server(Protocol.SMB, "10.0.0.20", "NAS"))
        assertEquals(listOf("10.0.0.3", "10.0.0.20"), servers.map { it.address })
        assertEquals("NAS", servers.last().name)
    }
}
