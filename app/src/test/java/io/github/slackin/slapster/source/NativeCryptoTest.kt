package io.github.slackin.slapster.source

import com.hierynomus.security.Cipher.CryptMode
import com.hierynomus.security.SecurityException
import com.hierynomus.security.SecurityProvider
import com.hierynomus.security.bc.BCSecurityProvider
import javax.crypto.spec.GCMParameterSpec
import kotlin.random.Random
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

@OptIn(ExperimentalStdlibApi::class)
class NativeCryptoTest {
    /** The examples from RFC 4493, section 4. */
    @Test
    fun `CMAC matches the standard`() {
        val key = "2b7e151628aed2a6abf7158809cf4f3c".hexToByteArray()
        val message = (
            "6bc1bee22e409f96e93d7e117393172aae2d8a571e03ac9c9eb76fac45af8e51" +
                "30c81c46a35ce411e5fbc1191a0a52eff69f2445df4f9b17ad2b417be66c3710"
            ).hexToByteArray()
        val expected = mapOf(
            0 to "bb1d6929e95937287fa37d129b756746",
            16 to "070a16b46b4d4144f79bdd9dd04a287c",
            40 to "dfa66747de9ae63030ca32611497c827",
            64 to "51f0bebf7e3b9d92fc49741779363cfe",
        )
        val mac = AesCmac().apply { init(key) }
        for ((length, result) in expected) {
            mac.update(message, 0, length)
            assertEquals(result, mac.doFinal().toHexString())
        }
    }

    @Test
    fun `signatures match smbj's own, however the data is split`() {
        val random = Random(1)
        for (name in listOf("AesCmac", "HmacSHA256")) {
            repeat(300) {
                val key = random.nextBytes(16)
                val message = random.nextBytes(random.nextInt(if (it < 290) 200 else 300_000))
                val ours = NativeCrypto().getMac(name).apply { init(key) }
                val theirs = BCSecurityProvider().getMac(name).apply { init(key) }
                var from = 0
                while (from < message.size) {
                    val count = random.nextInt(1, message.size - from + 1)
                    if (count == 1) ours.update(message[from]) else ours.update(message, from, count)
                    from += count
                }
                theirs.update(message)
                assertArrayEquals(theirs.doFinal(), ours.doFinal())
            }
        }
    }

    /** Packet vector 1 from RFC 3610, but its 8-byte signature is longer in SMB. */
    @Test
    fun `CCM encrypts like the standard`() {
        val cipher = AesCcm()
        val readable = "0001020304050607".hexToByteArray()
        val nonce = "00000003020100a0a1a2a3a4a5".hexToByteArray()
        cipher.init(CryptMode.ENCRYPT, "c0c1c2c3c4c5c6c7c8c9cacbcccdcecf".hexToByteArray(), GCMParameterSpec(128, nonce))
        cipher.updateAAD(readable, 0, readable.size)
        val message = "08090a0b0c0d0e0f101112131415161718191a1b1c1d1e".hexToByteArray()
        val result = cipher.doFinal(message, 0, message.size)
        assertEquals("588c979a61c663d2f066d0c2c0f989806d5f6b61dac384", result.copyOf(message.size).toHexString())
    }

    @Test
    fun `encryption matches smbj's own, and notices changes`() {
        val random = Random(2)
        for ((name, nonceSize) in listOf("AES/CCM/NoPadding" to 11, "AES/GCM/NoPadding" to 12)) {
            repeat(200) {
                val key = random.nextBytes(16)
                val parameters = GCMParameterSpec(128, random.nextBytes(nonceSize))
                val readable = random.nextBytes(32)
                val message = random.nextBytes(random.nextInt(if (it < 190) 100 else 300_000))
                fun cipher(provider: SecurityProvider, mode: CryptMode) = provider.getAEADBlockCipher(name).apply {
                    init(mode, key, parameters)
                    updateAAD(readable, 0, readable.size)
                }
                val encrypted = cipher(NativeCrypto(), CryptMode.ENCRYPT).doFinal(message, 0, message.size)
                assertArrayEquals(cipher(BCSecurityProvider(), CryptMode.ENCRYPT).doFinal(message, 0, message.size), encrypted)

                // smbj hands over the message first, and then its signature.
                fun decrypt(data: ByteArray): ByteArray {
                    val cipher = cipher(NativeCrypto(), CryptMode.DECRYPT)
                    val start = cipher.update(data, 0, message.size) ?: ByteArray(0)
                    return start + cipher.doFinal(data, message.size, data.size - message.size)
                }
                assertArrayEquals(message, decrypt(encrypted))
                encrypted[random.nextInt(encrypted.size)]++
                assertThrows(SecurityException::class.java) { decrypt(encrypted) }
            }
        }
    }
}
