package io.github.slackin.slapster.ui

import android.content.ContentUris
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.util.LruCache
import android.util.Size
import androidx.annotation.DrawableRes
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import io.github.slackin.slapster.SlapsterApplication
import io.github.slackin.slapster.player.MediaIndex
import io.github.slackin.slapster.player.MediaKind
import io.github.slackin.slapster.player.Song
import io.github.slackin.slapster.player.Video
import io.github.slackin.slapster.player.albumArt
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private const val LOADS_AT_ONCE = 3

/** A picture for a song's album or a video. Albums share one, whichever song it comes from. */
data class ArtSource(val kind: MediaKind, val id: Long, val albumId: Long? = null) {
    val key get() = albumId?.let { "album/$it" } ?: "$kind/$id"
}

val Song.art get() = ArtSource(MediaKind.MUSIC, id, albumId)
val Video.art get() = ArtSource(MediaKind.VIDEO, id)

/** Loads cover art and video stills, which Android finds and keeps small copies of. */
class ArtLoader(context: Context) {
    private val resolver = context.contentResolver
    private val dispatcher = Dispatchers.IO.limitedParallelism(LOADS_AT_ONCE)
    private val missing: MutableSet<String> = ConcurrentHashMap.newKeySet()
    private val loaded = object : LruCache<String, Bitmap>((Runtime.getRuntime().maxMemory() / 8).toInt()) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount
    }

    fun cached(art: ArtSource, size: Int): Bitmap? = loaded[key(art, size)]

    suspend fun load(art: ArtSource, size: Int): Bitmap? {
        cached(art, size)?.let { return it }
        if (art.key in missing) return null
        val bitmap = withContext(dispatcher) {
            try {
                read(art, size)
            } catch (_: IOException) {
                null
            } catch (_: SecurityException) {
                null
            }
        }
        if (bitmap == null) missing += art.key else loaded.put(key(art, size), bitmap)
        return bitmap
    }

    private fun read(art: ArtSource, size: Int): Bitmap? {
        val file: Uri = ContentUris.withAppendedId(MediaIndex.collectionFor(art.kind), art.id)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) return resolver.loadThumbnail(file, Size(size, size), null)
        if (art.albumId != null) {
            return resolver.openInputStream(albumArt(art.albumId))?.use(BitmapFactory::decodeStream)
        }
        @Suppress("DEPRECATION")
        return MediaStore.Video.Thumbnails.getThumbnail(resolver, art.id, MediaStore.Video.Thumbnails.MINI_KIND, null)
    }

    private fun key(art: ArtSource, size: Int) = "${art.key}/$size"
}

/** Shows [placeholder] until there is a picture, or if there is none. [size] is in pixels. */
@Composable
fun Art(art: ArtSource?, size: Int, @DrawableRes placeholder: Int, modifier: Modifier = Modifier) {
    val loader = (LocalContext.current.applicationContext as SlapsterApplication).art
    val bitmap by produceState(art?.let { loader.cached(it, size) }, art, size) {
        value = art?.let { loader.load(it, size) }
    }
    Box(
        modifier
            .clip(RoundedCornerShape(6.dp))
            .background(MaterialTheme.colorScheme.surfaceContainerHighest),
        contentAlignment = Alignment.Center,
    ) {
        val shown = bitmap
        if (shown == null) {
            Icon(painterResource(placeholder), null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        } else {
            Image(shown.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        }
    }
}
