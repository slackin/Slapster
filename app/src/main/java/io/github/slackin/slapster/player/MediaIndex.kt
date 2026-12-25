package io.github.slackin.slapster.player

import android.Manifest
import android.content.ContentResolver
import android.content.Context
import android.content.pm.PackageManager
import android.database.ContentObserver
import android.database.Cursor
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.provider.MediaStore.Audio
import android.provider.MediaStore.MediaColumns
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow

enum class MediaKind { MUSIC, VIDEO }

/**
 * The songs and videos that Android has found on the device, wherever they came
 * from. Android reads their tags, and notices new downloads by itself.
 */
class MediaIndex(private val context: Context) {
    private val resolver: ContentResolver = context.contentResolver

    fun hasAccess(kind: MediaKind): Boolean =
        context.checkSelfPermission(permissionFor(kind)) == PackageManager.PERMISSION_GRANTED

    /** Emits when files were added, changed or removed. */
    fun changes(kind: MediaKind): Flow<Unit> = callbackFlow {
        val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) {
                trySend(Unit)
            }
        }
        resolver.registerContentObserver(collectionFor(kind), true, observer)
        awaitClose { resolver.unregisterContentObserver(observer) }
    }

    fun songs(): List<Song> {
        // Older versions have it too, but not as an official column.
        val albumArtist = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) Audio.Media.ALBUM_ARTIST else null
        val columns = listOfNotNull(
            MediaColumns._ID,
            MediaColumns.TITLE,
            Audio.Media.ARTIST,
            Audio.Media.ALBUM,
            Audio.Media.ALBUM_ID,
            Audio.Media.TRACK,
            Audio.Media.DURATION,
            MediaColumns.DATA,
            albumArtist,
        )
        return query(MediaKind.MUSIC, columns, "${Audio.Media.IS_MUSIC} != 0") { row ->
            Song(
                id = row.getLong(0),
                title = row.getString(1).orEmpty(),
                artist = row.tag(2),
                album = row.tag(3),
                albumId = row.getLong(4),
                track = row.getInt(5),
                durationMs = row.getLong(6),
                folder = folderOf(row.getString(7).orEmpty()),
                albumArtist = if (albumArtist == null) null else row.tag(8),
            )
        }
    }

    fun videos(): List<Video> {
        val columns = listOf(
            MediaColumns._ID,
            MediaColumns.TITLE,
            MediaStore.Video.Media.DURATION,
            MediaColumns.WIDTH,
            MediaColumns.HEIGHT,
            MediaColumns.DATA,
        )
        return query(MediaKind.VIDEO, columns, null) { row ->
            Video(
                id = row.getLong(0),
                title = row.getString(1).orEmpty(),
                durationMs = row.getLong(2),
                isLandscape = row.getInt(3) >= row.getInt(4),
                folder = folderOf(row.getString(5).orEmpty()),
            )
        }.sortedBy { it.title.lowercase() }
    }

    private fun <T> query(kind: MediaKind, columns: List<String>, where: String?, read: (Cursor) -> T): List<T> {
        val cursor = resolver.query(collectionFor(kind), columns.toTypedArray(), where, null, null)
        return cursor?.use { generateSequence { if (it.moveToNext()) read(it) else null }.toList() }.orEmpty()
    }

    private fun Cursor.tag(column: Int): String? =
        getString(column)?.takeUnless { it.isBlank() || it == MediaStore.UNKNOWN_STRING }

    companion object {
        fun permissionFor(kind: MediaKind): String = when {
            Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU -> Manifest.permission.READ_EXTERNAL_STORAGE
            kind == MediaKind.MUSIC -> Manifest.permission.READ_MEDIA_AUDIO
            else -> Manifest.permission.READ_MEDIA_VIDEO
        }

        fun collectionFor(kind: MediaKind): Uri = when (kind) {
            MediaKind.MUSIC -> Audio.Media.EXTERNAL_CONTENT_URI
            MediaKind.VIDEO -> MediaStore.Video.Media.EXTERNAL_CONTENT_URI
        }
    }
}

private val storageName = Regex("^/storage/(emulated/\\d+|[^/]+)/")

/** "/storage/ABCD-1234/Music/Album/1.mp3" is in "Music/Album". */
internal fun folderOf(path: String): String = path.substringBeforeLast('/', "").plus("/").replace(storageName, "").trim('/')
