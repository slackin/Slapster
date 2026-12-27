package io.github.slackin.slapster.art

import android.content.Context
import io.github.slackin.slapster.discovery.LocalNetwork
import io.github.slackin.slapster.player.Album
import io.github.slackin.slapster.player.AlbumArtist
import io.github.slackin.slapster.player.MediaKind
import io.github.slackin.slapster.player.MusicLibrary
import io.github.slackin.slapster.player.Song
import io.github.slackin.slapster.transfer.DownloadService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** Any size will do to see if there is a picture. This one is what the lists use. */
private const val CHECK_PX = 160
private const val SEPARATOR = " · "

/** After this many failures in a row, it's the connection and not a single album. */
private const val MAX_FAILURES = 3

enum class SearchStatus { RUNNING, DONE, CANCELLED, OFFLINE, BUSY }

data class CoverSearch(
    /** Null if there was no search since the app was started. */
    val status: SearchStatus? = SearchStatus.RUNNING,
    /** Includes the ones that earlier searches checked. */
    val albumsChecked: Int = 0,
    /** 0 until that's known. */
    val albums: Int = 0,
    val found: Int = 0,
    /** Names of albums and songs that have no picture anywhere. */
    val notFound: List<String> = emptyList(),
)

/** Goes through the library and gets the covers that are missing from the internet, when the user asks for it. */
class CoverFinder(
    private val context: Context,
    private val art: ArtLoader,
    private val covers: CoverStore,
    private val network: LocalNetwork,
    private val background: CoroutineScope,
    private val userAgent: String,
) {
    private val _state = MutableStateFlow<CoverSearch?>(null)
    val state = _state.asStateFlow()
    private var running: Job? = null

    @Synchronized
    fun start(music: MusicLibrary) {
        if (running?.isActive == true) return
        _state.value = CoverSearch()
        val online = OnlineCovers { url -> download(url, userAgent) }
        val job = background.launch {
            network.use() // Wi-Fi rather than mobile data.
            val status = try {
                findCovers(music, covers, online, isInFiles = { art.isInFiles(it, CHECK_PX) }) { progress ->
                    if (progress.found != _state.value?.found) art.coverAdded()
                    _state.value = progress
                }
                SearchStatus.DONE
            } catch (e: OnlineException) {
                if (e.isBusy) SearchStatus.BUSY else SearchStatus.OFFLINE
            }
            _state.update { it?.copy(status = status) }
        }
        job.invokeOnCompletion { if (job.isCancelled) _state.update { it?.copy(status = SearchStatus.CANCELLED) } }
        running = job
        try {
            DownloadService.start(context)
        } catch (_: IllegalStateException) {
            // The app was left at once.
        }
    }

    /** Looks at everything once more, except for covers that were found. */
    fun startOver(music: MusicLibrary) {
        if (running?.isActive == true) return
        covers.forgetChecks()
        start(music)
    }

    /** How far earlier searches got, also before the app was closed. */
    fun progressIn(music: MusicLibrary): CoverSearch = covers.progressIn(music)

    fun cancel() {
        running?.cancel()
    }

    suspend fun waitUntilDone() {
        state.first { it?.status != SearchStatus.RUNNING }
    }

    fun setUsed(key: String, isUsed: Boolean) {
        covers.setUsed(key, isUsed)
        if (isUsed) art.coverAdded() else art.coverRemoved()
    }
}

/** How far earlier searches got. */
internal fun CoverStore.progressIn(music: MusicLibrary) = CoverSearch(
    status = null,
    albumsChecked = music.albums.count(::isDone),
    albums = music.albums.size,
    notFound = music.albums.flatMap(::missingFrom),
)

/** Whether everything about this album is known. */
private fun CoverStore.isDone(album: Album): Boolean = when {
    has(album.coverKey) -> true
    album.isLoose -> album.songs.all { has(it.coverKey) || isMissing(it.coverKey) || isInFiles(it.ownArt) }
    else -> album.name == null || isMissing(album.coverKey) || isInFiles(album.art)
}

/** What has no picture anywhere: the album itself, or the songs in it that don't belong together. */
private fun CoverStore.missingFrom(album: Album): List<String> = when {
    has(album.coverKey) -> emptyList()
    album.isLoose -> album.songs.filter { isMissing(it.coverKey) && !isInFiles(it.ownArt) }
        .map { nameOf(it.title, it.artist) }
    isMissing(album.coverKey) && !isInFiles(album.art) -> listOf(nameOf(album.name, (album.artist as? AlbumArtist.Named)?.name))
    else -> emptyList()
}

private val Song.ownArt get() = ArtSource(MediaKind.MUSIC, listOf(id))

private fun nameOf(title: String?, artist: String?) = listOfNotNull(title, artist).joinToString(SEPARATOR)

/**
 * Checks what earlier searches haven't. If something can't be looked up, it goes on
 * with the next, and only fails after [MAX_FAILURES] in a row, or in the end.
 *
 * [isInFiles] says if one of the files already has a picture.
 */
internal suspend fun findCovers(
    music: MusicLibrary,
    covers: CoverStore,
    online: OnlineCovers,
    isInFiles: suspend (ArtSource) -> Boolean,
    onProgress: (CoverSearch) -> Unit,
) {
    var progress = covers.progressIn(music).copy(status = SearchStatus.RUNNING)
    var failures = 0
    var lastFailure: OnlineException? = null

    suspend fun hasOwn(art: ArtSource): Boolean =
        covers.isInFiles(art) || isInFiles(art).also { if (it) covers.setInFiles(art) }

    /** Whether there is a cover, or null if that couldn't be found out this time. */
    suspend fun find(key: String, search: suspend () -> ByteArray?): Boolean? {
        if (covers.has(key)) return true
        if (covers.isMissing(key)) return false
        val picture = try {
            search()
        } catch (e: OnlineException) {
            lastFailure = e
            if (++failures == MAX_FAILURES) throw e
            return null
        }
        failures = 0
        if (picture == null) {
            covers.setMissing(key)
            return false
        }
        covers.save(key, picture)
        progress = progress.copy(found = progress.found + 1)
        onProgress(progress)
        return true
    }

    suspend fun findForSongs(songs: List<Song>) {
        for (song in songs) {
            currentCoroutineContext().ensureActive()
            if (!hasOwn(song.ownArt)) find(song.coverKey) { song.artist?.let { online.ofSong(song.title, it) } }
        }
    }

    onProgress(progress)
    for (album in music.albums.filterNot(covers::isDone)) {
        currentCoroutineContext().ensureActive()
        val name = album.name
        val artist = (album.artist as? AlbumArtist.Named)?.name
        val alreadyListed = covers.missingFrom(album).toSet()
        val hasPicture = hasOwn(album.art)
        if (!album.isLoose) {
            if (!hasPicture && name != null) find(album.coverKey) { if (album.artist == AlbumArtist.Unknown) null else online.ofAlbum(name, artist) }
        } else {
            // A folder can still be an album whose songs just don't say so. "Music" itself isn't one.
            val mayBeAlbum = !hasPicture && name != null && artist != null && '/' in album.songs.first().folder
            val isAlbum = if (mayBeAlbum) find(album.coverKey) { online.ofAlbum(name, artist) } else false
            if (isAlbum == false) findForSongs(album.songs)
        }
        progress = progress.copy(
            albumsChecked = progress.albumsChecked + if (covers.isDone(album)) 1 else 0,
            notFound = progress.notFound + (covers.missingFrom(album) - alreadyListed),
        )
        onProgress(progress)
    }
    lastFailure?.let { throw it }
}
