package io.github.slackin.slapster

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.content.edit
import androidx.core.net.toUri
import io.github.slackin.slapster.discovery.VpnLink
import io.github.slackin.slapster.source.Server
import io.github.slackin.slapster.source.toJson
import io.github.slackin.slapster.source.toServer
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

data class Folder(val id: String, val name: String)

/** Where the app opens. [folders] is the path from the server's top level, share first. */
data class DefaultFolder(val server: Server, val folders: List<Folder>)

private const val DEFAULT_FOLDER = "default-folder"
private const val DOWNLOAD_FOLDER = "download-folder"
private const val LAST_TAB = "last-tab-name"
private const val SET_UP = "set-up"
private const val SHAKING = "shake-for-feedback"
private const val VPN = "search-vpn/"
private const val READ_WRITE =
    Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION

class Settings(context: Context) {
    private val preferences = context.getSharedPreferences("settings", Context.MODE_PRIVATE)
    private val resolver = context.contentResolver

    /** The name of the tab to open the app on. */
    var lastTab: String?
        get() = preferences.getString(LAST_TAB, null)
        set(value) = preferences.edit { putString(LAST_TAB, value) }

    /** Whether to ask for folders first. People who chose one in an earlier version don't need that. */
    val needsSetup: Boolean get() = !preferences.getBoolean(SET_UP, false) && downloadFolder == null

    /** Also when the user skipped it. */
    fun setupDone() = preferences.edit { putBoolean(SET_UP, true) }

    /** Whether shaking the device opens the feedback dialog. */
    var isShakingOn: Boolean
        get() = preferences.getBoolean(SHAKING, true)
        set(value) = preferences.edit { putBoolean(SHAKING, value) }

    /**
     * The addresses that the user added for a VPN, see [VpnLink.name]. Null if servers aren't
     * looked for there, which is only done when the user turns it on: it could be the network
     * of an employer, who'd take that for an attack.
     */
    fun vpnSearch(name: String): Set<String>? = preferences.getStringSet(VPN + name, null)?.toSet()

    fun setVpnSearch(name: String, addresses: Set<String>?) = preferences.edit { putStringSet(VPN + name, addresses) }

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
        addLocation(uri)
        preferences.edit { putString(DOWNLOAD_FOLDER, uri.toString()) }
    }

    /** The folders that the user lets the app manage, with the download folder first. */
    val locations: List<Uri>
        get() = resolver.persistedUriPermissions
            .filter { it.isWritePermission }
            .sortedWith(compareBy({ it.uri != downloadFolder }, { it.persistedTime }))
            .map { it.uri }

    fun addLocation(uri: Uri) = resolver.takePersistableUriPermission(uri, READ_WRITE)

    fun removeLocation(uri: Uri) = resolver.releasePersistableUriPermission(uri, READ_WRITE)
}

private fun DefaultFolder.toJson(): String = server.toJson()
    .put("folders", JSONArray(folders.map { JSONObject().put("id", it.id).put("name", it.name) }))
    .toString()

private fun parseDefaultFolder(text: String): DefaultFolder? = try {
    val json = JSONObject(text)
    val folders = json.getJSONArray("folders")
    DefaultFolder(
        json.toServer(),
        (0 until folders.length()).map(folders::getJSONObject).map {
            Folder(it.getString("id"), it.getString("name"))
        },
    )
} catch (_: JSONException) {
    null
}
