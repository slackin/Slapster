package io.github.slackin.slapster.transfer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FileNamesTest {
    @Test
    fun `ordinary names are unchanged`() {
        val name = "05 - O Holy Night (Live), Vol. 1 - Beyoncé.flac"
        assertEquals(name, safeFileName(name))
    }

    @Test
    fun `characters exFAT rejects are replaced`() {
        assertEquals("AC_DC_ Who_ _Me__.mp3", safeFileName("AC/DC: Who? \"Me\"*.mp3"))
    }

    @Test
    fun `trailing dots and spaces are removed`() {
        assertEquals("Greatest Hits", safeFileName(" Greatest Hits... "))
    }

    @Test
    fun `a name can never be empty or a parent folder`() {
        assertEquals("_", safeFileName(""))
        assertEquals("_", safeFileName(".."))
    }

    @Test
    fun `long names are shortened but keep their extension`() {
        val result = safeFileName("a".repeat(400) + ".flac")
        assertEquals(250, result.length)
        assertTrue(result.endsWith("a.flac"))
    }

    @Test
    fun `length is counted in bytes and characters are never split`() {
        for (character in listOf("é", "音", "🎵")) {
            val result = safeFileName("x" + character.repeat(300) + ".mp3")
            assertTrue(result.toByteArray().size in 245..250)
            assertEquals("x", result.removeSuffix(".mp3").replace(character, ""))
        }
    }
}
