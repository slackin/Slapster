package io.github.slackin.slapster.art

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.text.Normalizer
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

private const val SEARCH = "https://musicbrainz.org/ws/2"
private const val PICTURES = "https://coverartarchive.org/release-group"

/** MusicBrainz' ID for "Various Artists". */
private const val VARIOUS_ARTISTS = "89ad4ac3-39f7-470e-963a-56509c546377"

/** MusicBrainz allows one search per second, and blocks apps that send more. */
private const val SEARCH_INTERVAL_MS = 1_100L

/** When too busy it answers with an error, about half of the time, and says how long to wait. */
private const val RETRY_MS = 2_000L
private const val MAX_TRIES = 15

/** Longer than this isn't worth waiting for. */
private const val MAX_RETRY_MS = 60_000L

/** Some releases have no picture, but another one with the same name may. */
private const val RELEASES_TO_TRY = 3
private const val TIMEOUT_MS = 20_000
private const val MAX_BYTES = 8 * 1024 * 1024

/** [retryAfterMs] is how long a server that is too busy asks to wait, if it does. */
class HttpAnswer(val status: Int, val body: ByteArray, val retryAfterMs: Long = 0)

/** The internet can't be reached, or one of the two services [isBusy]. */
class OnlineException(cause: Throwable? = null, val isBusy: Boolean = false) :
    IOException("Covers can't be looked up", cause)

/**
 * Finds album covers with MusicBrainz, a free music database, and the Cover Art
 * Archive, which has the pictures. Only the names of albums or songs and their
 * artists are sent. Rather finds nothing than the cover of something else.
 */
class OnlineCovers(private val get: suspend (url: String) -> HttpAnswer) {
    private var hasSearched = false

    /** [artist] is null for albums by various artists. */
    suspend fun ofAlbum(title: String, artist: String?): ByteArray? {
        for (name in artist?.let(::searchNames) ?: listOf(null)) {
            val by = if (name == null) "arid:$VARIOUS_ARTISTS" else "artist:${quoted(name)}"
            val answer = search("release-group", "releasegroup:${quoted(searchTitle(title))} AND $by", limit = 25)
            val albums = answer.objects("release-groups").filter {
                plainTitle(it.optString("title")) == plainTitle(title) && (name == null || isBy(it, name))
            }
            // Singles often have the name of the album that they are from.
            val order = compareBy<JSONObject>(
                { plain(it.optString("title")) != plain(title) },
                { typeOrder(it) },
                { it.optJSONArray("secondary-types")?.length() ?: 0 },
            )
            firstPicture(albums.sortedWith(order).map { it.optString("id") })?.let { return it }
        }
        return null
    }

    /** For songs that don't say which album they are from: takes the one that they are on most. */
    suspend fun ofSong(title: String, artist: String): ByteArray? {
        for (name in searchNames(artist)) {
            val query = "recording:${quoted(searchTitle(title))} AND artist:${quoted(name)} AND status:official"
            val songs = search("recording", query, limit = 100).objects("recordings")
                .filter { plainTitle(it.optString("title")) == plainTitle(title) && isBy(it, name) }
            val albums = songs.flatMap { it.objects("releases") }
                .mapNotNull { it.optJSONObject("release-group") }
                // Not compilations, or live albums.
                .filter { (it.optJSONArray("secondary-types")?.length() ?: 0) == 0 }
                .groupBy { it.optString("id") }
                .values.sortedByDescending { it.size }
            firstPicture(albums.map { it.first().optString("id") })?.let { return it }
        }
        return null
    }

    private suspend fun firstPicture(releases: List<String>): ByteArray? {
        for (id in releases.filter { it.isNotEmpty() }.take(RELEASES_TO_TRY)) {
            val answer = getPatiently("$PICTURES/$id/front-500")
            if (answer.status != HttpURLConnection.HTTP_OK) continue
            // A Wi-Fi network's login page isn't a picture.
            if (!isPicture(answer.body)) throw OnlineException()
            return answer.body
        }
        return null
    }

    private suspend fun search(kind: String, query: String, limit: Int): JSONObject {
        if (hasSearched) delay(SEARCH_INTERVAL_MS)
        hasSearched = true
        val answer = getPatiently("$SEARCH/$kind?fmt=json&limit=$limit&query=" + URLEncoder.encode(query, "UTF-8"))
        // It can't make anything of the name, and trying again won't change that.
        if (answer.status == HttpURLConnection.HTTP_BAD_REQUEST) return JSONObject()
        if (answer.status != HttpURLConnection.HTTP_OK) throw OnlineException()
        return try {
            JSONObject(answer.body.decodeToString())
        } catch (e: JSONException) {
            throw OnlineException(e)
        }
    }

    /** MusicBrainz is often too busy for a moment, as everyone shares it. */
    private suspend fun getPatiently(url: String): HttpAnswer {
        repeat(MAX_TRIES) {
            val answer = get(url)
            if (answer.status < 500 && answer.status != 429) return answer
            if (answer.retryAfterMs > MAX_RETRY_MS) throw OnlineException(isBusy = true)
            delay(maxOf(RETRY_MS, answer.retryAfterMs))
        }
        throw OnlineException(isBusy = true)
    }
}

private fun typeOrder(album: JSONObject): Int = when (album.optString("primary-type")) {
    "Album" -> 0
    "EP" -> 1
    "Single" -> 2
    else -> 3
}

private fun JSONObject.objects(name: String): List<JSONObject> = optJSONArray(name).objects()

private fun JSONArray?.objects(): List<JSONObject> =
    if (this == null) emptyList() else (0 until length()).mapNotNull(::optJSONObject)

private fun isPicture(content: ByteArray): Boolean {
    val start = content.take(4).map { it.toInt() and 0xFF }
    return start.take(2) == listOf(0xFF, 0xD8) || start == listOf(0x89, 0x50, 0x4E, 0x47)
}

/** Whether an album or song is by [artist], going by every name it is known under. */
private fun isBy(entry: JSONObject, artist: String): Boolean {
    val credits = entry.objects("artist-credit")
    val together = credits.joinToString("") { it.optString("name") + it.optString("joinphrase") }
    val first = credits.firstOrNull() ?: return false
    val names = listOf(together, first.optString("name")) + listOfNotNull(first.optJSONObject("artist")).flatMap { person ->
        person.objects("aliases").map { it.optString("name") } + person.optString("name")
    }
    return names.any { plainArtist(it) == plainArtist(artist) }
}

private val guests = Regex("""\s+(?:feat\.?|ft\.?|featuring|with)\s.*|\s*[;/]\s.*|;.*""", RegexOption.IGNORE_CASE)

/** The artist as given, and without guests. */
private fun searchNames(artist: String): List<String> =
    listOf(artist, artist.replace(guests, "")).filter { it.isNotBlank() }.distinct()

private fun quoted(text: String): String = "\"" + text.replace("\\", "\\\\").replace("\"", "\\\"") + "\""

private val marks = Regex("""\p{M}+""")
private val apostrophes = Regex("""['’‘`´]""")
private val punctuation = Regex("""[^\p{L}\p{N}]+""")

/** For comparing names that are written a little differently. */
internal fun plain(name: String): String = Normalizer.normalize(name, Normalizer.Form.NFKD)
    .replace(marks, "")
    .replace(apostrophes, "")
    .replace("&", " and ")
    .replace(punctuation, " ")
    .trim()
    .lowercase()
    .replace("æ", "ae")
    .replace("ø", "o")
    .replace(Regex("""\bvolume\b"""), "vol")
    .replace(Regex("""\bpart\b"""), "pt")
    // Some names only have signs in them.
    .ifEmpty { name.trim().lowercase() }

private fun plainArtist(name: String): String = plain(name).removePrefix("the ")

/** What shops and players add to names. Words that could also be in a real name need "edition" after them. */
private val extras = Regex(
    " (?:" + listOf(
        "(?:super )?deluxe(?: edition| version)?",
        "(?:expanded|explicit)(?: edition| version)?",
        "(?:special|limited|anniversary|collectors|legacy|complete|international|bonus|bonus track|standard) (?:edition|version)",
        "bonus tracks?(?: edition| version)?",
        """\d+(?:st|nd|rd|th) anniversary(?: deluxe)?(?: edition| version)?""",
        """(?:\d{4} )?(?:digital(?:ly)? )?remaster(?:ed)?(?: \d{4})?(?: edition| version)?""",
        """(?:dis[ck]|cd) \d+""",
        "(?:the )?(?:original )?(?:motion picture |movie |film )?soundtrack",
        "(?:music|songs) from (?:and inspired by )?the (?:original )?motion picture",
        "ost",
        "ep",
        "single",
        "(?:feat|ft|featuring) .*",
    ).joinToString("|") + ")$",
)

/** [plain], without things like "(Deluxe Edition)" or "Disc 1". */
internal fun plainTitle(title: String): String =
    generateSequence(plain(title)) { name -> name.replace(extras, "").takeIf { it != name } }.last()

private val brackets = Regex("""\s*[(\[]([^()\[\]]*)[)\]]\s*$""")

/** Leaves out the same from [title], but otherwise keeps it as it is written if possible. */
internal fun searchTitle(title: String): String {
    val short = generateSequence(title) { name ->
        val inside = brackets.find(name) ?: return@generateSequence null
        name.take(inside.range.first).takeIf { it.isNotBlank() && plainTitle("x " + inside.groupValues[1]) == "x" }
    }.last()
    return if (plainTitle(short) == plain(short)) short else plainTitle(short)
}

/** Gets something from the internet, only over secure connections. */
suspend fun download(url: String, userAgent: String): HttpAnswer = withContext(Dispatchers.IO) {
    val connection = URL(url).openConnection() as HttpURLConnection
    connection.connectTimeout = TIMEOUT_MS
    connection.readTimeout = TIMEOUT_MS
    connection.setRequestProperty("User-Agent", userAgent)
    suspendCancellableCoroutine { continuation ->
        // Otherwise cancelling would wait for the server.
        continuation.invokeOnCancellation { connection.disconnect() }
        try {
            val status = connection.responseCode
            val body = if (status == HttpURLConnection.HTTP_OK) connection.inputStream.use(::readLimited) else ByteArray(0)
            val retryAfterMs = (connection.getHeaderField("Retry-After")?.toLongOrNull() ?: 0) * 1000
            continuation.resume(HttpAnswer(status, body, retryAfterMs))
        } catch (e: IOException) {
            continuation.resumeWithException(OnlineException(e))
        } finally {
            connection.disconnect()
        }
    }
}

private fun readLimited(input: InputStream): ByteArray {
    val output = ByteArrayOutputStream()
    val buffer = ByteArray(16 * 1024)
    while (true) {
        val count = input.read(buffer)
        if (count < 0) return output.toByteArray()
        output.write(buffer, 0, count)
        if (output.size() > MAX_BYTES) throw IOException("Too big")
    }
}
