package io.github.slackin.slapster.discovery

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkAddress
import android.net.NetworkCapabilities
import java.net.Inet4Address

class LocalNetwork(context: Context) {
    private val connectivity = context.getSystemService(ConnectivityManager::class.java)

    /**
     * Sends all of the app's traffic over Wi-Fi (or Ethernet), even when a phone
     * would prefer mobile data. Returns the device's address on that network, or
     * null when it isn't connected to one.
     */
    @Suppress("DEPRECATION") // allNetworks: a one-off lookup needs no callback.
    fun use(): LinkAddress? {
        val network = connectivity.allNetworks.firstOrNull { network ->
            val capabilities = connectivity.getNetworkCapabilities(network)
            capabilities != null &&
                !capabilities.hasTransport(NetworkCapabilities.TRANSPORT_VPN) &&
                (capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
                    capabilities.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET))
        }
        connectivity.bindProcessToNetwork(network)
        return network
            ?.let(connectivity::getLinkProperties)
            ?.linkAddresses
            ?.firstOrNull { it.address is Inet4Address }
    }
}
