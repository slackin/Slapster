package io.github.slackin.slapster.source

import com.hierynomus.security.AEADBlockCipher
import com.hierynomus.security.Cipher.CryptMode
import com.hierynomus.security.Mac
import com.hierynomus.security.SecurityException
import com.hierynomus.security.SecurityProvider
import com.hierynomus.security.bc.BCSecurityProvider
import com.hierynomus.security.jce.JceSecurityProvider
import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Signs and encrypts SMB with the system's crypto, which uses the processor's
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

    override fun getAEADBlockCipher(name: String): AEADBlockCipher = when (name.uppercase()) {
        "AES/GCM/NOPADDING" -> system.getAEADBlockCipher(name) // SMB 3.1.1
        "AES/CCM/NOPADDING" -> AesCcm() // SMB 3.0, and servers that prefer it
        else -> fallback.getAEADBlockCipher(name)
    }

    private companion object {
        val system = JceSecurityProvider()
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

/**
 * AES-CCM (RFC 3610), which Android doesn't offer by itself either. It encrypts in
 * counter mode, and signs with the last block of an AES-CBC encryption of the lengths,
 * the readable data and the message.
 */
internal class AesCcm : AEADBlockCipher {
    private val counter = Cipher.getInstance("AES/CTR/NoPadding")
    private val signer = Cipher.getInstance("AES/CBC/NoPadding")
    private lateinit var key: SecretKeySpec
    private lateinit var nonce: ByteArray
    private var isEncrypting = false
    private val readable = ByteArrayOutputStream()
    private val received = ByteArrayOutputStream()

    override fun init(mode: CryptMode, key: ByteArray, parameters: GCMParameterSpec) {
        require(parameters.tLen == BLOCK * 8)
        this.key = SecretKeySpec(key, "AES")
        nonce = parameters.iv
        isEncrypting = mode == CryptMode.ENCRYPT
        reset()
    }

    override fun updateAAD(data: ByteArray, offset: Int, length: Int) = readable.write(data, offset, length)

    /** Nothing may be used before the signature is checked, so all of it comes out of [doFinal]. */
    override fun update(data: ByteArray, offset: Int, length: Int): ByteArray {
        received.write(data, offset, length)
        return ByteArray(0)
    }

    override fun doFinal(data: ByteArray, offset: Int, length: Int): ByteArray {
        received.write(data, offset, length)
        val input = received.toByteArray()
        val lengthSize = BLOCK - 1 - nonce.size
        val firstCounter = byteArrayOf((lengthSize - 1).toByte()) + nonce + ByteArray(lengthSize)
        counter.init(Cipher.ENCRYPT_MODE, key, IvParameterSpec(firstCounter))
        val mask = counter.update(ByteArray(BLOCK))
        val result = if (isEncrypting) {
            val signature = signatureOf(input, input.size, mask)
            input.copyOf(input.size + BLOCK).also {
                counter.doFinal(input, 0, input.size, it, 0)
                signature.copyInto(it, input.size)
            }
        } else {
            val messageSize = input.size - BLOCK
            if (messageSize < 0) throw SecurityException("Encrypted message is too short")
            val message = counter.doFinal(input, 0, messageSize)
            val signature = input.copyOfRange(messageSize, input.size)
            if (!MessageDigest.isEqual(signature, signatureOf(message, messageSize, mask))) {
                throw SecurityException("Encrypted message was changed on its way")
            }
            message
        }
        reset()
        return result
    }

    override fun reset() {
        readable.reset()
        received.reset()
    }

    private fun signatureOf(message: ByteArray, size: Int, mask: ByteArray): ByteArray {
        val lengthSize = BLOCK - 1 - nonce.size
        val flags = (if (readable.size() > 0) 0x40 else 0) or ((BLOCK - 2) / 2 shl 3) or (lengthSize - 1)
        val messageLength = ByteArray(lengthSize) { i -> (size.toLong() ushr (8 * (lengthSize - 1 - i))).toByte() }
        var start = byteArrayOf(flags.toByte()) + nonce + messageLength
        if (readable.size() > 0) {
            val length = byteArrayOf((readable.size() shr 8).toByte(), readable.size().toByte())
            start += padded(length + readable.toByteArray())
        }
        signer.init(Cipher.ENCRYPT_MODE, key, IvParameterSpec(ByteArray(BLOCK)))
        var latest = signer.update(start)
        val wholeBlocks = size / BLOCK * BLOCK
        var from = 0
        while (from < wholeBlocks) {
            val count = minOf(wholeBlocks - from, CHUNK)
            latest = signer.update(message, from, count)
            from += count
        }
        if (from < size) latest = signer.update(padded(message.copyOfRange(from, size)))
        return ByteArray(BLOCK) { i -> (latest[latest.size - BLOCK + i].toInt() xor mask[i].toInt()).toByte() }
    }

    private fun padded(data: ByteArray) = data.copyOf((data.size + BLOCK - 1) / BLOCK * BLOCK)
}
