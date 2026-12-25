package io.github.slackin.slapster.transfer

private val forbidden = Regex("""[\\/:*?"<>|\u0000-\u001F]""")
private const val MAX_LENGTH = 255
private const val MAX_EXTENSION_LENGTH = 10

/**
 * Makes one file or folder name safe for exFAT/FAT32 SD cards, which reject
 * characters that Linux servers allow. Not for whole paths: slashes are replaced.
 */
fun safeFileName(name: String): String {
    val cleaned = name.replace(forbidden, "_").trim().trimEnd('.', ' ')
    if (cleaned.isEmpty()) return "_"
    if (cleaned.length <= MAX_LENGTH) return cleaned

    val extension = cleaned.substringAfterLast('.', "")
        .takeIf { it.length in 1..MAX_EXTENSION_LENGTH }
        ?.let { ".$it" }
        .orEmpty()
    return cleaned.take(MAX_LENGTH - extension.length).trimEnd('.', ' ') + extension
}
