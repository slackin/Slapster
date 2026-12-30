package io.github.slackin.slapster.discovery

private const val HOME_NETWORK = 24

/** VPNs can lead to millions of addresses. Up to this size, all of a network is searched. */
private const val WIDEST_SEARCHED = 22
private const val MAX_ADDRESSES = 1024

/** Addresses that only exist inside of networks. The last ones are what Tailscale uses. */
private val privateNetworks = listOf("10.0.0.0" to 8, "172.16.0.0" to 12, "192.168.0.0" to 16, "100.64.0.0" to 10)
    .map { (address, prefix) -> Subnet(parseAddress(address)!!, prefix) }

/** What Android knows about a VPN that is on. */
data class VpnLink(
    /** This device's addresses in it. */
    val own: List<Long>,
    /** Where it leads. Often that's everywhere. */
    val routes: List<Subnet>,
    val dnsServers: List<Long>,
) {
    /**
     * To recognize it by the next time, as Android doesn't tell apps its name. The own address
     * can change a little each time.
     */
    val name: String
        get() = own.map { Subnet(it, HOME_NETWORK) }.distinct().joinToString(",") + "|" +
            dnsServers.sorted().joinToString(",", transform = ::addressText)

    fun leadsTo(address: Long) = routes.any { address in it }

    /**
     * The networks at the other end where servers can be, the most likely first. Many VPNs
     * only say that they lead everywhere. Then [known] servers show where home is, or else
     * the VPN's DNS server does, which is often the router.
     */
    fun networksToSearch(known: List<Long>): List<Subnet> {
        fun around(addresses: List<Long>) = addresses.map { Subnet(it, HOME_NETWORK) }
            .filter { network -> routes.any { network in it } }

        val candidates = around(known) +
            // In the VPN's own network are mostly the devices that use it.
            routes.filter { it.prefix >= WIDEST_SEARCHED }.flatMap { it.split(HOME_NETWORK) }
                .sortedBy { network -> own.any { it in network } } +
            around(dnsServers) + around(own)
        val networks = candidates.distinct().filter { network -> privateNetworks.any { network in it } }
        var addresses = 0L
        return networks.filter { network -> networks.none { it != network && network in it } }
            .takeWhile { network ->
                addresses += network.hosts.last - network.hosts.first + 1
                addresses <= MAX_ADDRESSES
            }
    }
}
