package io.github.slackin.slapster.player

import android.Manifest
import android.content.ContentResolver
import android.content.ContentUris
import android.content.Context
import android.content.IntentSender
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
import androidx.annotation.RequiresApi
import java.io.IOException
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow

private const val STORAGE_TRIES = 20
private const val STORAGE_WAIT_MS = 500L

enum class MediaKind { MUSIC, VIDEO }

/** An .m3u or .m3u8 file. */
class PlaylistFile(val path: String, val mediaId: Long, val content: ByteArray)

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
            MediaColumns.SIZE,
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
                path = row.getString(7).orEmpty(),
                albumArtist = if (albumArtist == null) null else row.tag(9),
                sizeBytes = row.getLong(8),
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
                path = row.getString(5).orEmpty(),
            )
        }.sortedBy { it.title.lowercase() }
    }

    /** The .m3u and .m3u8 files on the device. */
    fun playlistFiles(): List<PlaylistFile> {
        val files = MediaStore.Files.getContentUri("external")
        val where = "${MediaColumns.DATA} LIKE '%.m3u' OR ${MediaColumns.DATA} LIKE '%.m3u8'"
        return query(files, listOf(MediaColumns._ID, MediaColumns.DATA), where) { row ->
            row.getString(1).orEmpty() to row.getLong(0)
        }.mapNotNull { (path, id) ->
            try {
                resolver.openInputStream(ContentUris.withAppendedId(files, id))
                    ?.use { PlaylistFile(path, id, it.readBytes()) }
            } catch (_: IOException) {
                null
            } catch (_: SecurityException) {
                null
            }
        }
    }

    /** How to have Android ask the user, and then delete the file itself. */
    @RequiresApi(Build.VERSION_CODES.R)
    fun requestToDeletePlaylist(mediaId: Long): IntentSender {
        // Android only takes this for media, so not with the address for any kind of file.
        @Suppress("DEPRECATION") // That's about making playlists.
        val playlists = Audio.Playlists.getContentUri("external")
        return MediaStore.createDeleteRequest(resolver, listOf(ContentUris.withAppendedId(playlists, mediaId))).intentSender
    }

    private fun <T> query(kind: MediaKind, columns: List<String>, where: String?, read: (Cursor) -> T): List<T> =
        query(collectionFor(kind), columns, where, read)

    private fun <T> query(collection: Uri, columns: List<String>, where: String?, read: (Cursor) -> T): List<T> {
        val cursor = open(collection, columns, where)
        return cursor?.use { generateSequence { if (it.moveToNext()) read(it) else null }.toList() }.orEmpty()
    }

    /** Right after the device has started, its storage isn't there yet, while a car may already want music. */
    private fun open(collection: Uri, columns: List<String>, where: String?): Cursor? {
        repeat(STORAGE_TRIES) {
            try {
                return resolver.query(collection, columns.toTypedArray(), where, null, null)
            } catch (_: IllegalArgumentException) {
                Thread.sleep(STORAGE_WAIT_MS)
            }
        }
        return null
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
