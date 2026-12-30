package io.github.slackin.slapster.login

import android.content.ContentResolver
import android.net.Uri
import android.provider.OpenableColumns
import io.github.slackin.slapster.source.ssh.isPrivateKey
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Far more than any key needs, in case the user picks a song by mistake. */
private const val MAX_SIZE = 64 * 1024

/** A file with a private key for SSH, picked by the user. */
class KeyFile(val name: String, val key: String) {
    companion object {
        /** Null if it isn't a private key. */
        suspend fun read(resolver: ContentResolver, file: Uri): KeyFile? = withContext(Dispatchers.IO) {
            try {
                val bytes = resolver.openInputStream(file)?.use { input ->
                    val start = ByteArray(MAX_SIZE + 1)
                    var size = 0
                    while (size < start.size) {
                        val count = input.read(start, size, start.size - size)
                        if (count < 0) break
                        size += count
                    }
                    start.copyOf(size)
                }
                val key = bytes?.takeIf { it.size <= MAX_SIZE }?.decodeToString()
                if (key != null && isPrivateKey(key)) KeyFile(nameOf(resolver, file), key) else null
            } catch (_: IOException) {
                null
            } catch (_: SecurityException) {
                null
            }
        }

        private fun nameOf(resolver: ContentResolver, file: Uri): String =
            resolver.query(file, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { row ->
                if (row.moveToFirst()) row.getString(0) else null
            } ?: file.lastPathSegment.orEmpty()
    }
}
