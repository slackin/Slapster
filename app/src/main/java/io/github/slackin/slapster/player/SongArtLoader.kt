@file:OptIn(UnstableApi::class)

package io.github.slackin.slapster.player

import android.content.ContentUris
import android.graphics.Bitmap
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.util.BitmapLoader
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSourceBitmapLoader
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.SettableFuture
import io.github.slackin.slapster.SlapsterApplication
import io.github.slackin.slapster.art.ArtSource
import io.github.slackin.slapster.art.artOf
import java.io.IOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/** Big enough for the lock screen. */
private const val SIZE_PX = 500

/** Shows the same covers in the notification, on the lock screen and on Bluetooth devices as in the app. */
class SongArtLoader(private val app: SlapsterApplication, private val scope: CoroutineScope) : BitmapLoader {
    private val others = DataSourceBitmapLoader.Builder(app).build()

    override fun supportsMimeType(mimeType: String) = others.supportsMimeType(mimeType)

    override fun decodeBitmap(data: ByteArray): ListenableFuture<Bitmap> = others.decodeBitmap(data)

    override fun loadBitmap(uri: Uri): ListenableFuture<Bitmap> {
        if (!uri.toString().startsWith(MediaIndex.collectionFor(MediaKind.MUSIC).toString() + "/")) {
            return others.loadBitmap(uri)
        }
        val id = ContentUris.parseId(uri)
        val music = app.music
        val art = music?.song(id)?.let(music::artOf) ?: ArtSource(MediaKind.MUSIC, listOf(id))
        val result = SettableFuture.create<Bitmap>()
        scope.launch {
            val picture = app.art.load(art, SIZE_PX)
            if (picture != null) result.set(picture) else result.setException(IOException("No cover"))
        }
        return result
    }
}
