package io.github.slackin.slapster.discovery

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VpnLinkTest {
    private fun ip(text: String) = parseAddress(text)!!

    private fun subnet(text: String) = Subnet(ip(text.substringBefore('/')), text.substringAfter('/', "32").toInt())

    private fun vpn(own: String, routes: String, dns: String = "") = VpnLink(
        own.split(' ').map(::ip),
        routes.split(' ').map(::subnet),
        dns.split(' ').filter { it.isNotEmpty() }.map(::ip),
    )

    private fun VpnLink.found(vararg known: String) = networksToSearch(known.map(::ip)).map { it.toString() }

    @Test
    fun `addresses are read and written`() {
        assertEquals("192.168.1.10", addressText(ip(" 192.168.1.10 ")))
        for (wrong in listOf("", "192.168.1", "192.168.1.256", "192.168.1.-1", "1.2.3.4.5", "nas.local", "1..2.3", "::1")) {
            assertNull(wrong, parseAddress(wrong))
        }
    }

    @Test
    fun `networks know what is in them`() {
        val home = subnet("192.168.1.77/24")
        assertEquals("192.168.1.0/24", home.toString())
        assertTrue(ip("192.168.1.0") in home && ip("192.168.1.255") in home)
        assertFalse(ip("192.168.2.0") in home)
        assertEquals(254, home.hosts.count())
        assertEquals(listOf(ip("10.0.0.7")), subnet("10.0.0.7").hosts.toList())
        assertTrue(subnet("192.168.1.128/25") in home && home !in subnet("192.168.1.128/25"))
        assertTrue(subnet("203.0.113.9") in subnet("0.0.0.0/0"))
    }

    @Test
    fun `a VPN that only leads home says where that is`() =
        assertEquals(listOf("192.168.77.0/24"), vpn("10.9.0.2", "192.168.77.0/24").found())

    @Test
    fun `its own network comes last`() = assertEquals(
        listOf("192.168.77.0/24", "10.9.0.0/24"),
        vpn("10.9.0.2", "10.9.0.0/24 192.168.77.0/24").found(),
    )

    @Test
    fun `one that leads everywhere is searched where servers were before, then around its DNS server and itself`() {
        val everywhere = vpn("10.6.0.2", "0.0.0.0/0", "192.168.1.1 1.1.1.1")
        assertEquals(listOf("192.168.1.0/24", "10.6.0.0/24"), everywhere.found())
        assertEquals(listOf("192.168.50.0/24", "192.168.1.0/24", "10.6.0.0/24"), everywhere.found("192.168.50.10"))
    }

    @Test
    fun `where it doesn't lead isn't searched`() =
        assertEquals(listOf("192.168.77.0/24"), vpn("10.9.0.2", "192.168.77.0/24", "192.168.1.1").found("192.168.1.10"))

    @Test
    fun `nothing on the internet is searched`() {
        assertEquals(emptyList<String>(), vpn("203.0.113.7", "203.0.113.0/24", "8.8.8.8").found("198.51.100.4"))
        assertEquals(listOf("10.2.0.0/24"), vpn("10.2.0.2", "0.0.0.0/0", "10.2.0.1").found("198.51.100.4"))
    }

    @Test
    fun `Tailscale leads to single devices, which are not searched around`() = assertEquals(
        listOf("100.70.1.2", "100.81.3.4", "192.168.1.0/24", "100.100.100.100"),
        vpn("100.64.9.9", "100.70.1.2 100.81.3.4 192.168.1.0/24 100.100.100.100", "100.100.100.100").found(),
    )

    @Test
    fun `large networks are only searched near something known`() {
        val company = vpn("10.20.30.40", "10.0.0.0/8 172.16.0.0/12")
        assertEquals(listOf("10.20.30.0/24"), company.found())
        val large = vpn("192.168.4.9", "192.168.4.0/22")
        assertEquals(4, large.found().size)
        assertEquals("192.168.6.0/24", large.found("192.168.6.3").first())
    }

    @Test
    fun `there is an end to it`() {
        val many = vpn("10.0.0.2", (1..40).joinToString(" ") { "192.168.$it.0/24" })
        assertEquals(4, many.found("192.168.33.1").size)
        assertEquals("192.168.33.0/24", many.found("192.168.33.1").first())
    }

    @Test
    fun `it's recognized with another address, but isn't confused with others`() {
        val home = vpn("10.9.0.2", "0.0.0.0/0", "192.168.1.1")
        assertEquals(home.name, vpn("10.9.0.7", "192.168.1.0/24", "192.168.1.1").name)
        assertNotEquals(home.name, vpn("10.9.0.2", "0.0.0.0/0", "10.1.1.1").name)
        assertNotEquals(home.name, vpn("10.8.0.2", "0.0.0.0/0", "192.168.1.1").name)
    }
}
