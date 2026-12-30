package io.github.slackin.slapster.discovery

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkAddress
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.RouteInfo
import android.os.Build
import io.github.slackin.slapster.source.Server
import java.io.IOException
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

private const val TRY_TIMEOUT_MS = 1_500

/** Addresses to look for servers at, and the network that leads to them. */
class ScanArea(
    private val network: Network,
    val hosts: List<String>,
    val isVpn: Boolean,
    /** Some VPNs don't let apps pick Wi-Fi. Android still does, for what the VPN doesn't lead to. */
    private val isPickedByAndroid: Boolean = false,
    /** Whether servers can be called all at once, for DLNA. */
    val hasMulticast: Boolean = !isVpn,
) {
    /** Whether something answers at a port. */
    fun reaches(host: String, port: Int, timeoutMs: Int) =
        if (isPickedByAndroid) answers(host, port, timeoutMs) else network.reaches(host, port, timeoutMs)

    /** Fails if the network is gone, as another one could lead to somebody else. */
    fun bind(socket: DatagramSocket) {
        if (!isPickedByAndroid) network.bindSocket(socket)
    }
}

/** Picks the network that leads to a server: Wi-Fi (or Ethernet), or a VPN that is on. */
class LocalNetwork(context: Context) {
    private val connectivity = context.getSystemService(ConnectivityManager::class.java)

    /** Where a server was found, if it could be in either network. */
    private val found = ConcurrentHashMap<Pair<String, List<Network>>, Network>()

    /**
     * For what is on the internet: over Wi-Fi, even when a phone would prefer mobile data.
     * Whoever uses a VPN wants that to go through it.
     */
    fun useForInternet() {
        bindTo(if (vpn() == null) wifi() else null)
    }

    /** Sends what the app does next to the network that [server] is in. Can take some seconds. */
    fun useFor(server: Server) {
        bindTo(networkOf(server))
    }

    private fun bindTo(network: Network?) {
        // Some VPNs don't let apps go around them. Then Android decides, which often works too.
        if (!connectivity.bindProcessToNetwork(network)) connectivity.bindProcessToNetwork(null)
    }

    private fun networkOf(server: Server): Network? {
        val wifi = wifi()
        val vpn = vpn() ?: return wifi
        val address = parseAddress(server.address) ?: return wifi
        val isNear = wifi?.let(::ownAddress)?.let { Subnet(it.address.address.toAddress()!!, it.prefixLength) }
            ?.contains(address) == true
        val leadsThere = linkOf(vpn)?.leadsTo(address) == true
        // The network of a café can have the same addresses as the one at home, so it's tried out.
        val possible = listOfNotNull(wifi.takeIf { isNear }, vpn.takeIf { leadsThere }, wifi).distinct()
        if (possible.size < 2) return possible.firstOrNull()
        val key = server.address to possible
        return found[key]
            ?: possible.firstOrNull { it.reaches(server.address, server.port, TRY_TIMEOUT_MS) }?.also { found[key] = it }
            ?: possible.first()
    }

    /**
     * The Wi-Fi network that the device is in. Null if there is none. Without hosts if a VPN
     * keeps apps away from it. Trying anyway would search the network behind the VPN, which
     * the user may not want.
     */
    fun nearby(): ScanArea? {
        val wifi = wifi() ?: return null
        val own = ownAddress(wifi) ?: return null
        bindTo(wifi)
        val hosts = hostsToScan(own.address.address, own.prefixLength)
        val vpn = vpnLink()
        if (vpn == null || wifi.isAllowed()) return ScanArea(wifi, hosts, isVpn = false)
        return ScanArea(
            wifi,
            hosts.filterNot { vpn.leadsTo(parseAddress(it)!!) },
            isVpn = false,
            isPickedByAndroid = true,
            hasMulticast = !vpn.leadsTo(parseAddress(SSDP_ADDRESS)!!),
        )
    }

    /** What a VPN leads to. Servers in [known] come first. */
    fun behindVpn(networks: List<Subnet>, known: List<Long>): ScanArea? {
        val vpn = vpn() ?: return null
        val own = linkOf(vpn)?.own.orEmpty()
        val hosts = networks.flatMap { it.hosts }
        val first = known.filter { address -> networks.any { address in it } }
        return ScanArea(vpn, (first + hosts).distinct().minus(own.toSet()).map(::addressText), isVpn = true)
    }

    fun vpnLink(): VpnLink? = vpn()?.let(::linkOf)

    /** The VPN each time it changes, starting with the current one. Null while there is none. */
    val vpnChanges: Flow<VpnLink?> = callbackFlow {
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) = report()
            override fun onLinkPropertiesChanged(network: Network, properties: LinkProperties) = report()
            override fun onLost(network: Network) = report()

            private fun report() {
                trySend(Unit)
            }
        }
        connectivity.registerDefaultNetworkCallback(callback)
        awaitClose { connectivity.unregisterNetworkCallback(callback) }
    }.conflate().map { vpnLink() }.distinctUntilChanged()

    @Suppress("DEPRECATION") // allNetworks: a one-off lookup needs no callback.
    private fun wifi(): Network? = connectivity.allNetworks.firstOrNull { network ->
        val capabilities = connectivity.getNetworkCapabilities(network)
        capabilities != null &&
            !capabilities.hasTransport(NetworkCapabilities.TRANSPORT_VPN) &&
            (capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
                capabilities.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET))
    }

    /** The VPN that is on. Null if the user left this app out of it. */
    private fun vpn(): Network? = connectivity.activeNetwork?.takeIf {
        connectivity.getNetworkCapabilities(it)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true
    }

    private fun ownAddress(network: Network): LinkAddress? =
        connectivity.getLinkProperties(network)?.linkAddresses?.firstOrNull { it.address is Inet4Address }

    private fun linkOf(vpn: Network): VpnLink? {
        val properties = connectivity.getLinkProperties(vpn) ?: return null
        return VpnLink(
            own = properties.linkAddresses.mapNotNull { it.address.address.toAddress() },
            routes = properties.routes.filter { it.isUsable }.mapNotNull { route ->
                route.destination.rawAddress.toAddress()?.let { Subnet(it, route.destination.prefixLength) }
            },
            dnsServers = properties.dnsServers.mapNotNull { it.address.toAddress() },
        )
    }

    /** VPNs can also list what they leave out. */
    private val RouteInfo.isUsable
        get() = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU || type == RouteInfo.RTN_UNICAST
}

/** Some VPNs don't let apps go around them. */
private fun Network.isAllowed(): Boolean = try {
    Socket().use(::bindSocket)
    true
} catch (_: IOException) {
    false
}

private fun Network.reaches(host: String, port: Int, timeoutMs: Int) = answers(host, port, timeoutMs, ::bindSocket)

/** Whether something answers at a port. False too if [bind] fails. */
private fun answers(host: String, port: Int, timeoutMs: Int, bind: (Socket) -> Unit = {}): Boolean = try {
    Socket().use { socket ->
        bind(socket)
        socket.connect(InetSocketAddress(host, port), timeoutMs)
    }
    true
} catch (_: IOException) {
    false
}
