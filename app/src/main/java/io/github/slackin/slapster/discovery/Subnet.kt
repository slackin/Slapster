package io.github.slackin.slapster.discovery

/** Larger networks are cut down to the 256 addresses around the device. */
private const val WIDEST_SCANNED_PREFIX = 24

/** Null if it isn't an IPv4 address. */
fun parseAddress(text: String): Long? {
    val parts = text.trim().split('.')
    if (parts.size != 4 || parts.any { it.length !in 1..3 }) return null
    return parts.fold(0L) { acc, part -> (acc shl 8) or (part.toLongOrNull()?.takeIf { it in 0..255 } ?: return null) }
}

/** Null if it isn't an IPv4 address. */
fun ByteArray.toAddress(): Long? = if (size != 4) null else fold(0L) { acc, byte -> (acc shl 8) or (byte.toLong() and 0xFF) }

fun addressText(address: Long): String = listOf(24, 16, 8, 0).joinToString(".") { ((address shr it) and 0xFF).toString() }

/** IPv4 addresses that begin the same, such as 192.168.1.0/24. */
class Subnet(address: Long, val prefix: Int) {
    private val size = 1L shl (32 - prefix)
    private val first = address - address % size

    operator fun contains(address: Long) = address in first until first + size

    operator fun contains(other: Subnet) = other.prefix >= prefix && other.first in this

    /** The addresses that a computer can have. */
    val hosts: LongRange
        get() = if (prefix >= 31) first until first + size else first + 1 until first + size - 1

    fun split(intoPrefix: Int): List<Subnet> =
        if (prefix >= intoPrefix) listOf(this) else (first until first + size step (1L shl (32 - intoPrefix))).map { Subnet(it, intoPrefix) }

    override fun equals(other: Any?) = other is Subnet && other.first == first && other.prefix == prefix

    override fun hashCode() = 31 * first.hashCode() + prefix

    override fun toString() = if (prefix == 32) addressText(first) else "${addressText(first)}/$prefix"
}

/** Every other usable IPv4 address on the same network as [address]. */
fun hostsToScan(address: ByteArray, prefixLength: Int): List<String> {
    val own = requireNotNull(address.toAddress()) { "IPv4 only" }
    if (prefixLength >= 31) return emptyList()
    return Subnet(own, maxOf(prefixLength, WIDEST_SCANNED_PREFIX)).hosts.filter { it != own }.map(::addressText)
}
