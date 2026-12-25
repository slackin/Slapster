package io.github.slackin.slapster.art

import android.content.ContentUris
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.util.LruCache
import android.util.Size
import androidx.core.net.toUri
import io.github.slackin.slapster.player.MediaIndex
import io.github.slackin.slapster.player.MediaKind
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext

private const val LOADS_AT_ONCE = 3

/**
 * Loads cover art and video stills. Android finds the ones in and next to files,
 * and keeps small copies of them. The others come from [CoverStore].
 */
class ArtLoader(private val context: Context, private val covers: CoverStore) {
    private val resolver = context.contentResolver
    private val dispatcher = Dispatchers.IO.limitedParallelism(LOADS_AT_ONCE)

    /** What has no picture in its files, as looking for one means opening all of them. */
    private val withoutPicture: MutableSet<Pair<MediaKind, List<Long>>> = ConcurrentHashMap.newKeySet()
    private val loaded = object : LruCache<Pair<ArtSource, Int>, Bitmap>((Runtime.getRuntime().maxMemory() / 8).toInt()) {
        override fun sizeOf(key: Pair<ArtSource, Int>, value: Bitmap) = value.byteCount
    }

    private val _version = MutableStateFlow(0)

    /** Changes when pictures should be loaded again. */
    val version = _version.asStateFlow()

    fun cached(art: ArtSource, size: Int): Bitmap? = loaded[art to size]

    /** [size] is in pixels, and only approximate. */
    suspend fun load(art: ArtSource, size: Int): Bitmap? = cached(art, size) ?: withContext(dispatcher) {
        val bitmap = fromFiles(art, size) ?: art.covers.firstNotNullOfOrNull { fromStore(it, size) }
        if (bitmap != null) loaded.put(art to size, bitmap)
        bitmap
    }

    /** Whether the files have a picture of their own. */
    suspend fun isInFiles(art: ArtSource, size: Int): Boolean =
        withContext(dispatcher) { fromFiles(art, size) != null }

    fun coverAdded() = _version.update { it + 1 }

    fun coverRemoved() {
        loaded.evictAll()
        _version.update { it + 1 }
    }

    /** For when pictures may have been added to folders. */
    fun lookAgain() {
        if (withoutPicture.isEmpty()) return
        withoutPicture.clear()
        _version.update { it + 1 }
    }

    private suspend fun fromFiles(art: ArtSource, size: Int): Bitmap? {
        val key = art.kind to art.files
        if (key in withoutPicture) return null
        for (id in art.files) {
            currentCoroutineContext().ensureActive()
            try {
                fromFile(art.kind, id, size)?.let { return it }
            } catch (_: IOException) {
                // It has none, or was deleted.
            } catch (_: SecurityException) {
                // Android doesn't let the app see it.
            }
        }
        withoutPicture += key
        return null
    }

    private fun fromFile(kind: MediaKind, id: Long, size: Int): Bitmap? {
        val file: Uri = ContentUris.withAppendedId(MediaIndex.collectionFor(kind), id)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) return resolver.loadThumbnail(file, Size(size, size), null)
        if (kind == MediaKind.VIDEO) {
            @Suppress("DEPRECATION")
            return MediaStore.Video.Thumbnails.getThumbnail(resolver, id, MediaStore.Video.Thumbnails.MINI_KIND, null)
        }
        return pictureIn(file)?.let { decode(it, size) } ?: albumPicture(file)
    }

    private fun pictureIn(file: Uri): ByteArray? {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(context, file)
            retriever.embeddedPicture
        } catch (_: RuntimeException) {
            null // For anything it can't read.
        } finally {
            retriever.release()
        }
    }

    /** On older versions, this is how Android offers the pictures next to files. */
    private fun albumPicture(file: Uri): Bitmap? {
        val albumId = resolver.query(file, arrayOf(MediaStore.Audio.Media.ALBUM_ID), null, null, null)
            ?.use { if (it.moveToFirst()) it.getLong(0) else null } ?: return null
        val picture = ContentUris.withAppendedId("content://media/external/audio/albumart".toUri(), albumId)
        return resolver.openInputStream(picture)?.use(BitmapFactory::decodeStream)
    }

    private fun fromStore(key: String, size: Int): Bitmap? = try {
        covers.file(key)?.let { decode(it.readBytes(), size) }
    } catch (_: IOException) {
        null
    }

    private fun decode(picture: ByteArray, size: Int): Bitmap? {
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(picture, 0, picture.size, options)
        val smallerSide = minOf(options.outWidth, options.outHeight)
        val whole = BitmapFactory.Options().apply { inSampleSize = (smallerSide / size).coerceAtLeast(1) }
        return BitmapFactory.decodeByteArray(picture, 0, picture.size, whole)
    }
}
