package io.github.slackin.slapster.discovery

import java.io.ByteArrayOutputStream

const val NETBIOS_NAME_PORT = 137

private const val HEADER_LENGTH = 12
private const val ENCODED_NAME_LENGTH = 34
private const val NAME_ENTRY_LENGTH = 18
private const val GROUP_FLAG = 0x80

/** A NetBIOS "node status" request, which asks a machine for its own names. */
fun netBiosNameQuery(): ByteArray = ByteArrayOutputStream().apply {
    write(byteArrayOf(0x53, 0x4C, 0, 0, 0, 1, 0, 0, 0, 0, 0, 0))
    write(32)
    // The wildcard name "*", padded with zeros, in NetBIOS half-byte encoding.
    write("CK".toByteArray())
    repeat(30) { write('A'.code) }
    write(0)
    write(byteArrayOf(0, 0x21, 0, 1))
}.toByteArray()

/** The computer name in a node status reply, or null if there isn't a usable one. */
fun parseNetBiosName(reply: ByteArray, length: Int = reply.size): String? {
    // After the header and name: type, class, TTL and data length (10 bytes).
    val countAt = HEADER_LENGTH + ENCODED_NAME_LENGTH + 10
    if (length <= countAt) return null
    val count = reply[countAt].toInt() and 0xFF
    for (i in 0 until count) {
        val at = countAt + 1 + i * NAME_ENTRY_LENGTH
        if (at + NAME_ENTRY_LENGTH > length) return null
        val suffix = reply[at + 15].toInt()
        val isGroup = reply[at + 16].toInt() and GROUP_FLAG != 0
        if (suffix == 0 && !isGroup) {
            return String(reply, at, 15, Charsets.ISO_8859_1).trim { it <= ' ' }.ifEmpty { null }
        }
    }
    return null
}
