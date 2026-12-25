package io.github.slackin.slapster.discovery

/** Larger networks are cut down to the 256 addresses around the device. */
private const val WIDEST_SCANNED_PREFIX = 24

/** Every other usable IPv4 address on the same network as [address]. */
fun hostsToScan(address: ByteArray, prefixLength: Int): List<String> {
    require(address.size == 4) { "IPv4 only" }
    if (prefixLength >= 31) return emptyList()

    val own = address.fold(0L) { acc, byte -> (acc shl 8) or (byte.toLong() and 0xFF) }
    val size = 1L shl (32 - maxOf(prefixLength, WIDEST_SCANNED_PREFIX))
    val network = own - own % size
    return (network + 1 until network + size - 1)
        .filter { it != own }
        .map { ip -> listOf(24, 16, 8, 0).joinToString(".") { ((ip shr it) and 0xFF).toString() } }
}
