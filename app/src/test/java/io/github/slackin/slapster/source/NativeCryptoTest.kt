package io.github.slackin.slapster.source

import com.hierynomus.security.bc.BCSecurityProvider
import kotlin.random.Random
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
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
}
