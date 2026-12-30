package io.github.slackin.slapster.discovery

import android.net.LinkAddress
import android.util.Xml
import io.github.slackin.slapster.source.Protocol
import io.github.slackin.slapster.source.Server
import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import java.net.URL
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserException

private const val CONNECT_TIMEOUT_MS = 1_000
private const val NAME_TIMEOUT_MS = 1_500
private const val DLNA_LISTEN_MS = 4_000
private const val PARALLEL_CHECKS = 96

private val portsToCheck = mapOf(445 to Protocol.SMB, 2049 to Protocol.NFS, 22 to Protocol.SSH)

/**
 * Looks for servers on the local network. SMB, NFS and SSH servers are found by
 * trying their port on every address; DLNA servers answer a multicast search.
 *
 * A server can be emitted twice: at once without a name, then with one.
 */
class NetworkScanner {
    fun scan(own: LinkAddress): Flow<Server> = channelFlow {
        launch { findDlnaServers { send(it) } }
        for (host in hostsToScan(own.address.address, own.prefixLength)) {
            for ((port, protocol) in portsToCheck) {
                launch {
                    if (!isOpen(host, port)) return@launch
                    val server = Server(protocol, host)
                    send(server)
                    lookUpName(host)?.let { send(server.copy(name = it)) }
                }
            }
        }
    }.flowOn(Dispatchers.IO.limitedParallelism(PARALLEL_CHECKS))

    private fun isOpen(host: String, port: Int): Boolean = try {
        Socket().use { it.connect(InetSocketAddress(host, port), CONNECT_TIMEOUT_MS) }
        true
    } catch (_: IOException) {
        false
    }

    private fun lookUpName(host: String): String? =
        netBiosName(host) ?: InetAddress.getByName(host).canonicalHostName.takeIf { it != host }

    private fun netBiosName(host: String): String? = try {
        DatagramSocket().use { socket ->
            socket.soTimeout = NAME_TIMEOUT_MS
            socket.connect(InetSocketAddress(host, NETBIOS_NAME_PORT))
            val query = netBiosNameQuery()
            socket.send(DatagramPacket(query, query.size))
            val reply = DatagramPacket(ByteArray(1024), 1024)
            socket.receive(reply)
            parseNetBiosName(reply.data, reply.length)
        }
    } catch (_: IOException) {
        null
    }

    private suspend fun findDlnaServers(onFound: suspend (Server) -> Unit) {
        val seen = mutableSetOf<String>()
        try {
            DatagramSocket().use { socket ->
                val target = InetSocketAddress(SSDP_ADDRESS, SSDP_PORT)
                // Sent twice because Wi-Fi often drops multicast.
                repeat(2) {
                    socket.send(DatagramPacket(mediaServerSearch, mediaServerSearch.size, target))
                }
                val deadline = System.nanoTime() + DLNA_LISTEN_MS * 1_000_000L
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val remaining = (deadline - System.nanoTime()) / 1_000_000L
                    if (remaining <= 0) break
                    socket.soTimeout = remaining.toInt()
                    val packet = DatagramPacket(ByteArray(2048), 2048)
                    socket.receive(packet)
                    val sender = packet.address.hostAddress ?: continue
                    val reply = String(packet.data, 0, packet.length)
                    val location = parseMediaServerLocation(reply, sender) ?: continue
                    if (seen.add(sender)) {
                        onFound(Server(Protocol.DLNA, sender, friendlyName(location), location))
                    }
                }
            }
        } catch (_: SocketTimeoutException) {
            // Everyone who was going to answer has.
        } catch (_: IOException) {
            // No multicast on this network; the port checks still run.
        }
    }

    private fun friendlyName(location: String): String? = try {
        val connection = URL(location).openConnection().apply {
            connectTimeout = NAME_TIMEOUT_MS
            readTimeout = NAME_TIMEOUT_MS
        }
        connection.getInputStream().use { stream ->
            val xml = Xml.newPullParser().apply { setInput(stream, null) }
            while (xml.next() != XmlPullParser.END_DOCUMENT) {
                if (xml.eventType == XmlPullParser.START_TAG && xml.name == "friendlyName") {
                    return xml.nextText().trim().ifEmpty { null }
                }
            }
            null
        }
    } catch (_: IOException) {
        null
    } catch (_: XmlPullParserException) {
        null
    }
}
