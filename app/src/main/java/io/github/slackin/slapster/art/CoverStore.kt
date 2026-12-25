package io.github.slackin.slapster.art

import java.io.File
import java.security.MessageDigest

private const val USED = ".jpg"
private const val UNUSED = ".off"

/** Covers that were found online. The music files themselves aren't changed. */
class CoverStore(private val folder: File) {
    /** Null if there is none, or if the user turned it off. */
    fun file(key: String): File? = path(key, USED).takeIf { it.exists() }

    /** Also true for covers that are turned off, so that they aren't looked for again. */
    fun has(key: String): Boolean = path(key, USED).exists() || path(key, UNUSED).exists()

    fun save(key: String, picture: ByteArray) {
        folder.mkdirs()
        val part = path(key, ".part")
        part.writeBytes(picture)
        part.renameTo(path(key, USED))
    }

    fun setUsed(key: String, isUsed: Boolean) {
        path(key, if (isUsed) UNUSED else USED).renameTo(path(key, if (isUsed) USED else UNUSED))
    }

    /** Names of albums can have any character in them, and be too long. */
    private fun path(key: String, ending: String): File {
        val hash = MessageDigest.getInstance("SHA-256").digest(key.toByteArray())
        return File(folder, hash.take(16).joinToString("") { "%02x".format(it) } + ending)
    }
}
