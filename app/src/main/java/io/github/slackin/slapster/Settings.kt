package io.github.slackin.slapster

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.content.edit
import androidx.core.net.toUri
import io.github.slackin.slapster.source.Protocol
import io.github.slackin.slapster.source.Server
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

data class Folder(val id: String, val name: String)

/** Where the app opens. [folders] is the path from the server's top level, share first. */
data class DefaultFolder(val server: Server, val folders: List<Folder>)

private const val DEFAULT_FOLDER = "default-folder"
private const val DOWNLOAD_FOLDER = "download-folder"
private const val LAST_TAB = "last-tab"
private const val READ_WRITE =
    Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION

class Settings(context: Context) {
    private val preferences = context.getSharedPreferences("settings", Context.MODE_PRIVATE)
    private val resolver = context.contentResolver

    /** The tab to open the app on. */
    var lastTab: Int
        get() = preferences.getInt(LAST_TAB, 0)
        set(value) = preferences.edit { putInt(LAST_TAB, value) }

    var defaultFolder: DefaultFolder?
        get() = preferences.getString(DEFAULT_FOLDER, null)?.let(::parseDefaultFolder)
        set(value) = preferences.edit { putString(DEFAULT_FOLDER, value?.toJson()) }

    /** Null until the user picks one, or if Android no longer lets the app use it. */
    val downloadFolder: Uri?
        get() {
            val saved = preferences.getString(DOWNLOAD_FOLDER, null)?.toUri() ?: return null
            return saved.takeIf { uri ->
                resolver.persistedUriPermissions.any { it.uri == uri && it.isWritePermission }
            }
        }

    fun setDownloadFolder(uri: Uri) {
        resolver.takePersistableUriPermission(uri, READ_WRITE)
        resolver.persistedUriPermissions
            .filter { it.uri != uri }
            .forEach { resolver.releasePersistableUriPermission(it.uri, READ_WRITE) }
        preferences.edit { putString(DOWNLOAD_FOLDER, uri.toString()) }
    }
}

private fun DefaultFolder.toJson(): String = JSONObject()
    .put("protocol", server.protocol.name)
    .put("address", server.address)
    .putOpt("name", server.name)
    .put("folders", JSONArray(folders.map { JSONObject().put("id", it.id).put("name", it.name) }))
    .toString()

private fun parseDefaultFolder(text: String): DefaultFolder? = try {
    val json = JSONObject(text)
    val folders = json.getJSONArray("folders")
    DefaultFolder(
        Server(
            Protocol.valueOf(json.getString("protocol")),
            json.getString("address"),
            if (json.has("name")) json.getString("name") else null,
        ),
        (0 until folders.length()).map(folders::getJSONObject).map {
            Folder(it.getString("id"), it.getString("name"))
        },
    )
} catch (_: JSONException) {
    null
} catch (_: IllegalArgumentException) {
    null
}
