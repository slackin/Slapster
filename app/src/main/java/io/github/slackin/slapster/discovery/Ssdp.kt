package io.github.slackin.slapster.discovery

import java.net.URI

const val SSDP_ADDRESS = "239.255.255.250"
const val SSDP_PORT = 1900

private const val MEDIA_SERVER = "urn:schemas-upnp-org:device:MediaServer:1"

/** The multicast question that DLNA media servers answer. */
val mediaServerSearch: ByteArray = listOf(
    "M-SEARCH * HTTP/1.1",
    "HOST: $SSDP_ADDRESS:$SSDP_PORT",
    "MAN: \"ssdp:discover\"",
    "MX: 2",
    "ST: $MEDIA_SERVER",
    "",
    "",
).joinToString("\r\n").toByteArray()

/**
 * Where the media server that sent [reply] describes itself. Returns null for
 * other kinds of device, and for a URL that points at a different machine than
 * the one that answered ([sender]).
 */
fun parseMediaServerLocation(reply: String, sender: String): String? {
    val lines = reply.lines()
    if (!lines.first().startsWith("HTTP/1.1 200")) return null
    val headers = lines.drop(1).filter { ':' in it }.associate {
        it.substringBefore(':').trim().lowercase() to it.substringAfter(':').trim()
    }
    if (headers["st"]?.startsWith(MEDIA_SERVER.dropLast(1)) != true) return null
    val location = headers["location"] ?: return null
    val uri = runCatching { URI(location) }.getOrNull() ?: return null
    return location.takeIf { uri.scheme.equals("http", ignoreCase = true) && uri.host == sender }
}
