package io.github.slackin.slapster.source

import com.hierynomus.security.Mac
import com.hierynomus.security.SecurityProvider
import com.hierynomus.security.bc.BCSecurityProvider
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Checks SMB signatures with the system's crypto, which uses the processor's
 * AES and SHA instructions. smbj's own choice is plain Java code, which limits
 * a music player to about 0.2 MB/s.
 */
internal class NativeCrypto(
    private val fallback: SecurityProvider = BCSecurityProvider(),
) : SecurityProvider by fallback {
    override fun getMac(name: String): Mac = when (name.uppercase()) {
        "AESCMAC" -> AesCmac() // SMB 3
        "HMACSHA256" -> SystemMac("HmacSHA256") // SMB 2
        else -> fallback.getMac(name)
    }
}

private class SystemMac(private val name: String) : Mac {
    private val mac = javax.crypto.Mac.getInstance(name)

    override fun init(key: ByteArray) = mac.init(SecretKeySpec(key, name))
    override fun update(b: Byte) = mac.update(b)
    override fun update(array: ByteArray) = mac.update(array)
    override fun update(array: ByteArray, offset: Int, length: Int) = mac.update(array, offset, length)
    override fun doFinal(): ByteArray = mac.doFinal()
    override fun reset() = mac.reset()
}

private const val BLOCK = 16
private const val CHUNK = 64 * 1024

/**
 * AES-CMAC (RFC 4493), which Android doesn't offer by itself. It is the last
 * block of an AES-CBC encryption, after mixing a derived key into the final block.
 */
internal class AesCmac : Mac {
    private val cipher = Cipher.getInstance("AES/CBC/NoPadding")
    private lateinit var key: SecretKeySpec
    private lateinit var fullBlockKey: ByteArray
    private lateinit var paddedBlockKey: ByteArray

    /** The latest 1 to 16 bytes, held back because the final block is special. */
    private val held = ByteArray(BLOCK)
    private var heldCount = 0
    private var discarded = ByteArray(BLOCK)

    override fun init(key: ByteArray) {
        this.key = SecretKeySpec(key, "AES")
        reset()
        fullBlockKey = double(cipher.doFinal(ByteArray(BLOCK)))
        paddedBlockKey = double(fullBlockKey)
        reset()
    }

    override fun update(b: Byte) = update(byteArrayOf(b))

    override fun update(array: ByteArray) = update(array, 0, array.size)

    override fun update(array: ByteArray, offset: Int, length: Int) {
        var from = offset
        val end = offset + length
        if (heldCount + length > BLOCK) {
            val missing = BLOCK - heldCount
            array.copyInto(held, heldCount, from, from + missing)
            from += missing
            encrypt(held, 0, BLOCK)
            heldCount = 0

            var wholeBlocks = (end - from - 1) / BLOCK * BLOCK
            while (wholeBlocks > 0) {
                val count = minOf(wholeBlocks, CHUNK)
                encrypt(array, from, count)
                from += count
                wholeBlocks -= count
            }
        }
        array.copyInto(held, heldCount, from, end)
        heldCount += end - from
    }

    override fun doFinal(): ByteArray {
        val last = held.copyOf(heldCount).copyOf(BLOCK)
        if (heldCount < BLOCK) last[heldCount] = 0x80.toByte()
        val mask = if (heldCount == BLOCK) fullBlockKey else paddedBlockKey
        for (i in last.indices) last[i] = (last[i].toInt() xor mask[i].toInt()).toByte()
        return cipher.doFinal(last).also { reset() }
    }

    override fun reset() {
        cipher.init(Cipher.ENCRYPT_MODE, key, IvParameterSpec(ByteArray(BLOCK)))
        heldCount = 0
    }

    /** Only the cipher's internal state matters, not what it puts out. */
    private fun encrypt(array: ByteArray, offset: Int, count: Int) {
        if (discarded.size < count) discarded = ByteArray(count)
        cipher.update(array, offset, count, discarded, 0)
    }

    /** Multiplies by two in the field that CMAC derives its keys in. */
    private fun double(block: ByteArray): ByteArray {
        val result = ByteArray(BLOCK) { i ->
            val next = if (i + 1 < BLOCK) (block[i + 1].toInt() and 0xFF) shr 7 else 0
            ((block[i].toInt() shl 1) or next).toByte()
        }
        if (block[0] < 0) result[BLOCK - 1] = (result[BLOCK - 1].toInt() xor 0x87).toByte()
        return result
    }
}
