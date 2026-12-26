package io.github.slackin.slapster.feedback

import android.os.Build
import androidx.annotation.StringRes
import io.github.slackin.slapster.R
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.Base64
import org.json.JSONObject

/** Emails what it gets to Slapster's makers. Its source is in site/feedback. */
private const val ADDRESS = "https://halcyon.tel/slapster/feedback/"
private const val TIMEOUT_MS = 30_000

/** What someone chose to send, and what the app adds, which it shows them first. */
class Feedback(
    val message: String,
    /** Empty if they don't want an answer. */
    val email: String,
    /** A JPEG, if they want to include one. */
    val screenshot: ByteArray?,
    val details: FeedbackDetails,
)

data class FeedbackDetails(val version: String, val android: String, val device: String, val screen: String) {
    override fun toString() = "Slapster $version, Android $android, $device, $screen"
}

/** The maker's name isn't always part of the model's. */
fun deviceName(): String =
    if (Build.MODEL.startsWith(Build.MANUFACTURER, ignoreCase = true)) Build.MODEL else "${Build.MANUFACTURER} ${Build.MODEL}"

internal fun Feedback.toJson(): JSONObject = JSONObject()
    .put("message", message)
    .put("email", email)
    .put("version", details.version)
    .put("android", details.android)
    .put("device", details.device)
    .put("screen", details.screen)
    .putOpt("screenshot", screenshot?.let { Base64.getEncoder().encodeToString(it) })

/** Returns null if it arrived, or a message for the user. */
@StringRes
fun Feedback.send(address: String = ADDRESS): Int? = try {
    val content = toJson().toString().toByteArray()
    val connection = URL(address).openConnection() as HttpURLConnection
    try {
        connection.requestMethod = "POST"
        connection.connectTimeout = TIMEOUT_MS
        connection.readTimeout = TIMEOUT_MS
        connection.doOutput = true
        connection.instanceFollowRedirects = false
        connection.setFixedLengthStreamingMode(content.size)
        connection.setRequestProperty("Content-Type", "application/json")
        connection.outputStream.use { it.write(content) }
        when (connection.responseCode) {
            HttpURLConnection.HTTP_CREATED -> null
            429 -> R.string.feedback_too_many
            422 -> R.string.feedback_bad_email
            else -> R.string.feedback_failed
        }
    } finally {
        connection.disconnect()
    }
} catch (_: IOException) {
    R.string.feedback_offline
}
