package io.github.slackin.slapster.transfer

import io.github.slackin.slapster.R
import io.github.slackin.slapster.source.toJson
import io.github.slackin.slapster.source.toObjects
import io.github.slackin.slapster.source.toServer
import io.github.slackin.slapster.source.toSourceEntry
import io.github.slackin.slapster.source.toStrings
import java.io.File
import java.io.IOException
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/** Keeps unfinished downloads in a file, so that they continue after the app was closed. */
class DownloadStore(private val file: File) {
    @Synchronized
    fun save(items: List<DownloadItem>) {
        val unfinished = items.filter { it.status.isActive || it.status is DownloadStatus.Failed }
        if (unfinished.isEmpty()) {
            file.delete()
            return
        }
        val json = JSONArray(unfinished.map { it.toJson() }).toString()
        try {
            // Renamed when complete, so that a crash can't leave half a file.
            val temporary = File(file.path + PART_SUFFIX)
            temporary.writeText(json)
            temporary.renameTo(file)
        } catch (_: IOException) {
            // Without space for this, there's none for downloads either.
        }
    }

    @Synchronized
    fun load(): List<DownloadItem> = try {
        if (file.exists()) JSONArray(file.readText()).toObjects().map { it.toItem() } else emptyList()
    } catch (_: IOException) {
        emptyList()
    } catch (_: JSONException) {
        emptyList()
    }
}

private fun DownloadItem.toJson(): JSONObject = JSONObject()
    .put("id", id)
    .put("server", request.server.toJson())
    .put("entry", request.entry.toJson())
    .put("destination", request.destination.toJson())
    .put("skipsCopies", request.skipsCopies)
    .put("active", status.isActive)
    .putOpt(
        "files",
        request.files?.let { files ->
            JSONArray(files.map { it.entry.toJson().put("destination", it.destination.toJson()) })
        },
    )

private fun JSONObject.toItem() = DownloadItem(
    getLong("id"),
    DownloadRequest(
        getJSONObject("server").toServer(),
        getJSONObject("entry").toSourceEntry(),
        getJSONArray("destination").toStrings(),
        optBoolean("skipsCopies"),
        if (has("files")) {
            getJSONArray("files").toObjects().map {
                FileToDownload(it.toSourceEntry(), it.getJSONArray("destination").toStrings())
            }
        } else {
            null
        },
    ),
    if (getBoolean("active")) DownloadStatus.Queued else DownloadStatus.Failed(R.string.error_interrupted),
)
