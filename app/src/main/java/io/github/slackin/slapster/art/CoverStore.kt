package io.github.slackin.slapster.art

import java.io.File
import java.security.MessageDigest

private const val USED = ".jpg"
private const val UNUSED = ".off"

private const val CHECKS = "checked"
private const val MISSING = "missing"
private const val IN_FILES = "in files"

/**
 * Covers that were found online. The music files themselves aren't changed. Also
 * remembers what else was checked, so that a search continues where the last one stopped.
 */
class CoverStore(private val folder: File) {
    private val checksFile = File(folder, CHECKS)

    /** A line for everything that needn't be checked again: why, and what it is about. */
    private val checks: MutableSet<String> by lazy {
        val lines = if (checksFile.exists()) checksFile.readLines() else emptyList()
        lines.filter { it.isNotEmpty() }.toMutableSet()
    }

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

    /** Whether there was no cover online. */
    fun isMissing(key: String): Boolean = isChecked("$MISSING ${hashOf(key)}")

    fun setMissing(key: String) = check("$MISSING ${hashOf(key)}")

    /** Whether one of exactly these files had a picture of its own. */
    fun isInFiles(art: ArtSource): Boolean = isChecked("$IN_FILES ${hashOf(art.files.joinToString())}")

    fun setInFiles(art: ArtSource) = check("$IN_FILES ${hashOf(art.files.joinToString())}")

    /** Has everything checked again, except for covers that were found. */
    @Synchronized
    fun forgetChecks() {
        checks.clear()
        checksFile.delete()
    }

    @Synchronized
    private fun isChecked(line: String) = line in checks

    @Synchronized
    private fun check(line: String) {
        if (!checks.add(line)) return
        folder.mkdirs()
        // Starts with a line break in case the last one was only written halfway.
        checksFile.appendText("\n$line")
    }

    private fun path(key: String, ending: String) = File(folder, hashOf(key) + ending)

    /** Names of albums can have any character in them, and be too long. */
    private fun hashOf(key: String): String = MessageDigest.getInstance("SHA-256").digest(key.toByteArray())
        .take(16).joinToString("") { "%02x".format(it) }
}
