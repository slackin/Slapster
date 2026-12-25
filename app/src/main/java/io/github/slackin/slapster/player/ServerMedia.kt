@file:OptIn(UnstableApi::class)

package io.github.slackin.slapster.player

import android.content.Context
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSourceException
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.TransferListener
import io.github.slackin.slapster.source.Server
import io.github.slackin.slapster.source.ServerConnections
import io.github.slackin.slapster.source.SourceEntry
import io.github.slackin.slapster.source.isVideo
import io.github.slackin.slapster.source.toJson
import io.github.slackin.slapster.source.toServer
import io.github.slackin.slapster.source.toSourceEntry
import java.io.IOException
import java.io.InputStream
import org.json.JSONException
import org.json.JSONObject

private const val PREFIX = "server/"
private const val SCHEME = "slapster"

/** A file that is played without downloading it. */
data class ServerFile(val server: Server, val entry: SourceEntry) {
    val mediaId: String
        get() = PREFIX + JSONObject().put("server", server.toJson()).put("entry", entry.toJson())
}

fun ServerFile.toMediaItem(): MediaItem = MediaItem.Builder()
    .setMediaId(mediaId)
    .setMediaMetadata(
        MediaMetadata.Builder()
            // Not the title, which would hide the one in the file's tags.
            .setDisplayTitle(entry.name.substringBeforeLast('.'))
            .setMediaType(if (entry.isVideo) MediaMetadata.MEDIA_TYPE_VIDEO else MediaMetadata.MEDIA_TYPE_MUSIC)
            .setIsBrowsable(false)
            .setIsPlayable(true)
            .build(),
    )
    .build()

val MediaItem.serverFile: ServerFile? get() = serverFileOf(mediaId)

internal fun serverFileOf(mediaId: String): ServerFile? {
    if (!mediaId.startsWith(PREFIX)) return null
    return try {
        val json = JSONObject(mediaId.removePrefix(PREFIX))
        ServerFile(json.getJSONObject("server").toServer(), json.getJSONObject("entry").toSourceEntry())
    } catch (_: JSONException) {
        null
    }
}

internal val ServerFile.uri: Uri get() = Uri.fromParts(SCHEME, mediaId, null)

/** Reads files on servers through [connections], and everything else as usual. */
class MediaDataSource private constructor(
    private val local: DataSource,
    private val server: DataSource,
) : DataSource {
    private var used: DataSource? = null

    override fun open(dataSpec: DataSpec): Long {
        val source = if (dataSpec.uri.scheme == SCHEME) server else local
        used = source
        return source.open(dataSpec)
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int) = checkNotNull(used).read(buffer, offset, length)

    override fun getUri(): Uri? = used?.uri

    override fun addTransferListener(transferListener: TransferListener) {
        local.addTransferListener(transferListener)
        server.addTransferListener(transferListener)
    }

    override fun close() {
        used?.close()
        used = null
    }

    class Factory(context: Context, private val connections: ServerConnections) : DataSource.Factory {
        private val local = DefaultDataSource.Factory(context)

        override fun createDataSource() = MediaDataSource(local.createDataSource(), ServerDataSource(connections))
    }
}

private class ServerDataSource(private val connections: ServerConnections) : BaseDataSource(/* isNetwork = */ true) {
    private var uri: Uri? = null
    private var input: InputStream? = null
    private var remaining = 0L
    private var isStarted = false

    override fun open(dataSpec: DataSpec): Long {
        transferInitializing(dataSpec)
        uri = dataSpec.uri
        val file = serverFileOf(dataSpec.uri.schemeSpecificPart)
            ?: throw DataSourceException(PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND)
        val size = file.entry.sizeBytes
        if (size != null && dataSpec.position > size) {
            throw DataSourceException(PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE)
        }
        input = connections.to(file.server).open(file.entry.id, dataSpec.position)
        remaining = when {
            dataSpec.length != C.LENGTH_UNSET.toLong() -> dataSpec.length
            size != null -> size - dataSpec.position
            else -> C.LENGTH_UNSET.toLong()
        }
        isStarted = true
        transferStarted(dataSpec)
        return remaining
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (remaining == 0L) return C.RESULT_END_OF_INPUT
        val isEndKnown = remaining != C.LENGTH_UNSET.toLong()
        val count = checkNotNull(input).read(buffer, offset, if (isEndKnown) minOf(remaining, length.toLong()).toInt() else length)
        if (count < 0) return C.RESULT_END_OF_INPUT
        if (isEndKnown) remaining -= count
        bytesTransferred(count)
        return count
    }

    override fun getUri(): Uri? = uri

    override fun close() {
        uri = null
        try {
            input?.close()
        } catch (_: IOException) {
            // Only reading matters.
        }
        input = null
        if (isStarted) {
            isStarted = false
            transferEnded()
        }
    }
}
