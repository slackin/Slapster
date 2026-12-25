package io.github.slackin.slapster.source

import io.github.slackin.slapster.source.SourceException.Reason
import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.Proxy
import java.net.URI
import java.net.URISyntaxException
import java.util.concurrent.ConcurrentHashMap
import javax.xml.parsers.DocumentBuilderFactory
import javax.xml.parsers.ParserConfigurationException
import org.w3c.dom.Document
import org.w3c.dom.Element
import org.w3c.dom.Node
import org.xml.sax.SAXException

private const val CONNECT_TIMEOUT_MS = 5_000
private const val READ_TIMEOUT_MS = 15_000
private const val PAGE_SIZE = 500
private const val CONTENT_DIRECTORY = "urn:schemas-upnp-org:service:ContentDirectory:"

/** The error that a media server gives for an ID that doesn't exist (any more). */
private const val NO_SUCH_OBJECT = "<errorCode>701</errorCode>"

private val extensions = mapOf(
    "audio/mpeg" to "mp3", "audio/flac" to "flac", "audio/x-flac" to "flac", "audio/mp4" to "m4a",
    "audio/x-m4a" to "m4a", "audio/aac" to "aac", "audio/ogg" to "ogg", "application/ogg" to "ogg",
    "audio/opus" to "opus", "audio/wav" to "wav", "audio/x-wav" to "wav", "audio/x-ms-wma" to "wma",
    "video/mp4" to "mp4", "video/x-matroska" to "mkv", "video/x-mkv" to "mkv", "video/webm" to "webm",
    "video/avi" to "avi", "video/x-msvideo" to "avi", "video/mpeg" to "mpg", "video/quicktime" to "mov",
    "image/jpeg" to "jpg", "image/png" to "png",
)

/**
 * A DLNA media server. It has no files or folders, only objects with IDs and
 * titles, so file names are made up from the tags that the server sends.
 */
class DlnaSource(
    private val address: String,
    private val location: String,
    private val beforeConnect: () -> Unit = {},
) : MusicSource {
    private class Item(val entry: SourceEntry, val url: String?)

    private val urls = ConcurrentHashMap<String, String>()

    @Volatile
    private var control: Pair<String, String>? = null

    override fun list(folderId: String?): List<SourceEntry> = onServer {
        val items = mutableListOf<Item>()
        do {
            val page = browse(folderId ?: "0", "BrowseDirectChildren", start = items.size)
            items += page.first
        } while (page.first.isNotEmpty() && items.size < page.second)
        withDifferentNames(items.map { it.entry })
            .sortedWith(compareBy({ !it.isFolder }, { it.name.lowercase() }))
    }

    override fun open(fileId: String, offset: Long): InputStream = onServer {
        val url = urls[fileId]
            ?: browse(fileId, "BrowseMetadata", start = 0).first.firstOrNull()?.url
            ?: throw SourceException(Reason.NOT_FOUND)
        val connection = connect(url)
        if (offset > 0) connection.setRequestProperty("Range", "bytes=$offset-")
        val code = connection.responseCode
        val content = when (code) {
            HttpURLConnection.HTTP_OK, HttpURLConnection.HTTP_PARTIAL -> connection.inputStream
            else -> throw failure(code)
        }
        // Not every server can start in the middle of a file.
        if (offset > 0 && code == HttpURLConnection.HTTP_OK) content.skipFully(offset)
        Content(content, connection)
    }

    override fun close() = Unit

    /** Reports a lost connection the way every [MusicSource] does. */
    private class Content(private val input: InputStream, private val connection: HttpURLConnection) : InputStream() {
        override fun read(): Int = onServer { input.read() }
        override fun read(buffer: ByteArray, start: Int, length: Int): Int = onServer { input.read(buffer, start, length) }
        override fun close() = connection.disconnect()
    }

    /** Returns a part of the results, and how many there are in all. */
    private fun browse(id: String, flag: String, start: Int): Pair<List<Item>, Int> {
        val (controlUrl, service) = control ?: findControl().also { control = it }
        val request = """<?xml version="1.0" encoding="utf-8"?>
            <s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/"
             s:encodingStyle="http://schemas.xmlsoap.org/soap/encoding/"><s:Body>
            <u:Browse xmlns:u="$service"><ObjectID>${escape(id)}</ObjectID><BrowseFlag>$flag</BrowseFlag>
            <Filter>*</Filter><StartingIndex>$start</StartingIndex><RequestedCount>$PAGE_SIZE</RequestedCount>
            <SortCriteria></SortCriteria></u:Browse></s:Body></s:Envelope>"""
        val connection = connect(controlUrl)
        connection.requestMethod = "POST"
        connection.doOutput = true
        connection.setRequestProperty("Content-Type", "text/xml; charset=\"utf-8\"")
        connection.setRequestProperty("SOAPACTION", "\"$service#Browse\"")
        connection.outputStream.use { it.write(request.toByteArray()) }
        val code = connection.responseCode
        if (code != HttpURLConnection.HTTP_OK) {
            val error = connection.errorStream?.use { it.readBytes().decodeToString() }.orEmpty()
            throw if (NO_SUCH_OBJECT in error) SourceException(Reason.NOT_FOUND) else failure(code)
        }
        val reply = connection.inputStream.use { parseXml(it.readBytes()) }
        val result = reply.all("Result").firstOrNull()?.textContent ?: throw SourceException(Reason.SERVER_ERROR)
        val total = reply.all("TotalMatches").firstOrNull()?.textContent?.trim()?.toIntOrNull() ?: 0
        val items = parseXml(result.toByteArray()).documentElement.children().mapNotNull(::toItem)
        for (item in items) if (item.url != null) urls[item.entry.id] = item.url
        return items to total
    }

    private fun toItem(element: Element): Item? {
        val id = element.getAttribute("id").ifEmpty { return null }
        val title = element.child("title")?.textContent?.trim().orEmpty().ifEmpty { id }
        if (element.localName == "container") return Item(SourceEntry(id, title, isFolder = true), null)

        val files = element.children().filter {
            it.localName == "res" && it.getAttribute("protocolInfo").startsWith("http-get:")
        }
        // Servers can also offer converted versions. The original is better.
        val file = files.firstOrNull { "DLNA.ORG_CI=1" !in it.getAttribute("protocolInfo") } ?: files.firstOrNull()
        val url = file?.textContent?.trim() ?: return null
        val type = file.getAttribute("protocolInfo").split(':').getOrElse(2) { "" }.lowercase()
        val track = element.child("originalTrackNumber")?.textContent?.trim()?.toIntOrNull()
        return Item(
            SourceEntry(id, fileName(title, track, type, url), isFolder = false, file.getAttribute("size").toLongOrNull()),
            url,
        )
    }

    /** The address for requests, and which version of the service it is for. */
    private fun findControl(): Pair<String, String> {
        beforeConnect()
        val connection = connect(location)
        if (connection.responseCode != HttpURLConnection.HTTP_OK) throw failure(connection.responseCode)
        val description = connection.inputStream.use { parseXml(it.readBytes()) }
        val base = description.all("URLBase").firstOrNull()?.textContent?.trim()?.ifEmpty { null } ?: location
        val service = description.all("service").firstOrNull {
            it.child("serviceType")?.textContent.orEmpty().trim().startsWith(CONTENT_DIRECTORY)
        } ?: throw SourceException(Reason.SERVER_ERROR)
        val path = service.child("controlURL")?.textContent?.trim().orEmpty()
        return URI(base).resolve(path).toString() to service.child("serviceType")!!.textContent.trim()
    }

    /**
     * Always goes to the server's known address. Servers with several addresses
     * can send another one of theirs, and nothing should lead to other machines.
     */
    private fun connect(url: String): HttpURLConnection {
        val uri = URI(url)
        if (uri.scheme != "http" || uri.rawAuthority == null) throw SourceException(Reason.SERVER_ERROR)
        val port = if (uri.port < 0) "" else ":${uri.port}"
        val safeUrl = URI("http://$address$port${uri.rawPath}${uri.rawQuery?.let { "?$it" }.orEmpty()}").toURL()
        return (safeUrl.openConnection(Proxy.NO_PROXY) as HttpURLConnection).apply {
            connectTimeout = CONNECT_TIMEOUT_MS
            readTimeout = READ_TIMEOUT_MS
            instanceFollowRedirects = false
        }
    }

    private fun failure(code: Int) = SourceException(
        when (code) {
            HttpURLConnection.HTTP_UNAUTHORIZED, HttpURLConnection.HTTP_FORBIDDEN -> Reason.ACCESS_DENIED
            HttpURLConnection.HTTP_NOT_FOUND, HttpURLConnection.HTTP_GONE -> Reason.NOT_FOUND
            else -> Reason.SERVER_ERROR
        },
    )
}

private fun <T> onServer(action: () -> T): T = try {
    action()
} catch (e: SourceException) {
    throw e
} catch (e: IOException) {
    throw SourceException(Reason.UNREACHABLE, e)
} catch (e: SAXException) {
    throw SourceException(Reason.SERVER_ERROR, e)
} catch (e: ParserConfigurationException) {
    throw SourceException(Reason.SERVER_ERROR, e)
} catch (e: URISyntaxException) {
    throw SourceException(Reason.SERVER_ERROR, e)
}

private fun InputStream.skipFully(count: Long) {
    var left = count
    val buffer = ByteArray(64 * 1024)
    while (left > 0) {
        val read = read(buffer, 0, minOf(left, buffer.size.toLong()).toInt())
        if (read < 0) return
        left -= read
    }
}

/** "03 - Title.flac", with whatever of that is known. */
internal fun fileName(title: String, track: Int?, type: String, url: String): String {
    val inUrl = url.substringBefore('?').substringAfterLast('/').substringAfterLast('.', "")
    val extension = extensions[type] ?: inUrl.takeIf { it.length in 2..5 && it.all(Char::isLetterOrDigit) }?.lowercase()
    val number = if (track != null && track > 0 && type.startsWith("audio/")) "%02d - ".format(track) else ""
    return when {
        extension == null -> number + title
        title.endsWith(".$extension", ignoreCase = true) -> number + title
        else -> "$number$title.$extension"
    }
}

/** Titles can be the same, but file names can't. */
internal fun withDifferentNames(entries: List<SourceEntry>): List<SourceEntry> {
    val used = mutableMapOf<String, Int>()
    return entries.map { entry ->
        val count = used.merge(entry.name.lowercase(), 1, Int::plus)!!
        if (count == 1) return@map entry
        val extension = if (entry.isFolder) "" else entry.name.substringAfterLast('.', "").let { if (it.isEmpty()) "" else ".$it" }
        entry.copy(name = "${entry.name.removeSuffix(extension)} ($count)$extension")
    }
}

private fun parseXml(content: ByteArray): Document {
    // Never needed here, and the way to trick a parser into opening other files.
    if ("<!DOCTYPE" in content.decodeToString()) throw SAXException("DOCTYPE not allowed")
    val factory = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }
    return factory.newDocumentBuilder().parse(ByteArrayInputStream(content))
}

private fun Document.all(name: String): List<Element> =
    getElementsByTagNameNS("*", name).let { nodes -> (0 until nodes.length).map { nodes.item(it) as Element } }

private fun Element.children(): List<Element> =
    generateSequence<Node>(firstChild) { it.nextSibling }.filterIsInstance<Element>().toList()

private fun Element.child(name: String): Element? = children().firstOrNull { it.localName == name }

private fun escape(text: String) = text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
