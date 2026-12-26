package io.github.slackin.slapster.feedback

import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.view.PixelCopy
import android.view.Window
import java.io.ByteArrayOutputStream
import kotlin.coroutines.resume
import kotlinx.coroutines.suspendCancellableCoroutine

/** Sharp enough to read, and small enough to email. */
private const val MAX_EDGE_PX = 1600
private const val JPEG_QUALITY = 80

/** What the window shows now, without dialogs on top of it. Null if that isn't possible. */
suspend fun Window.screenshot(): Bitmap? {
    val view = decorView
    if (view.width == 0 || view.height == 0) return null
    val picture = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
    return suspendCancellableCoroutine { waiting ->
        try {
            PixelCopy.request(
                this,
                picture,
                { result -> waiting.resume(picture.takeIf { result == PixelCopy.SUCCESS }) },
                Handler(Looper.getMainLooper()),
            )
        } catch (_: IllegalArgumentException) {
            waiting.resume(null) // The window is just opening or closing.
        }
    }
}

fun Bitmap.toJpeg(): ByteArray {
    val scale = minOf(1f, MAX_EDGE_PX.toFloat() / maxOf(width, height))
    val picture = if (scale < 1) Bitmap.createScaledBitmap(this, (width * scale).toInt(), (height * scale).toInt(), true) else this
    return ByteArrayOutputStream().also { picture.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, it) }.toByteArray()
}
