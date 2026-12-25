package io.github.slackin.slapster.transfer

private val forbidden = Regex("""[\\/:*?"<>|\u0000-\u001F\u007F]""")
private const val MAX_EXTENSION_LENGTH = 10

/** Android allows 255 bytes; this leaves room for [PART_SUFFIX]. */
private const val MAX_BYTES = 250

/** Added to a file's name until it has been completely written. */
const val PART_SUFFIX = ".part"

/**
 * Makes one file or folder name safe for exFAT/FAT32 SD cards, which reject
 * characters that Linux servers allow. Not for whole paths: slashes are replaced.
 */
fun safeFileName(name: String): String {
    val cleaned = name.replace(forbidden, "_").trim().trimEnd('.', ' ')
    if (cleaned.isEmpty()) return "_"
    if (cleaned.toByteArray().size <= MAX_BYTES) return cleaned

    val extension = cleaned.substringAfterLast('.', "")
        .takeIf { it.length in 1..MAX_EXTENSION_LENGTH }
        ?.let { ".$it" }
        .orEmpty()
    var base = cleaned.removeSuffix(extension)
    while ((base + extension).toByteArray().size > MAX_BYTES) {
        // Characters outside the basic range, such as emoji, take up two places.
        base = base.dropLast(if (base.last().isLowSurrogate()) 2 else 1)
    }
    return base.trimEnd('.', ' ') + extension
}
