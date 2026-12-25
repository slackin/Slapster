package io.github.slackin.slapster.art

import android.content.Context
import io.github.slackin.slapster.discovery.LocalNetwork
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

enum class SearchStatus { RUNNING, DONE, CANCELLED, OFFLINE, BUSY }

data class CoverSearch(
    val status: SearchStatus = SearchStatus.RUNNING,
    val albumsChecked: Int = 0,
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
        _state.value = CoverSearch(albums = music.albums.size)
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

/** [isInFiles] says if one of the files already has a picture. */
internal suspend fun findCovers(
    music: MusicLibrary,
    covers: CoverStore,
    online: OnlineCovers,
    isInFiles: suspend (ArtSource) -> Boolean,
    onProgress: (CoverSearch) -> Unit,
) {
    var progress = CoverSearch(albums = music.albums.size)

    /** Returns false if there is none. Then [name] is listed as not found, if it is given. */
    suspend fun find(key: String, name: String?, search: suspend () -> ByteArray?): Boolean {
        if (covers.has(key)) return true
        val picture = search()
        if (picture != null) covers.save(key, picture)
        progress = if (picture != null) {
            progress.copy(found = progress.found + 1)
        } else {
            progress.copy(notFound = progress.notFound + listOfNotNull(name))
        }
        onProgress(progress)
        return picture != null
    }

    suspend fun findForSongs(songs: List<Song>) {
        for (song in songs) {
            currentCoroutineContext().ensureActive()
            if (isInFiles(ArtSource(MediaKind.MUSIC, listOf(song.id)))) continue
            val name = listOfNotNull(song.title, song.artist).joinToString(SEPARATOR)
            find(song.coverKey, name) { song.artist?.let { online.ofSong(song.title, it) } }
        }
    }

    for (album in music.albums) {
        currentCoroutineContext().ensureActive()
        val name = album.name
        val artist = (album.artist as? AlbumArtist.Named)?.name
        val hasPicture = isInFiles(album.art)
        if (!album.isLoose) {
            if (!hasPicture && name != null) {
                find(album.coverKey, listOfNotNull(name, artist).joinToString(SEPARATOR)) {
                    if (album.artist == AlbumArtist.Unknown) null else online.ofAlbum(name, artist)
                }
            }
        } else {
            // A folder can still be an album whose songs just don't say so. "Music" itself isn't one.
            val mayBeAlbum = !hasPicture && name != null && artist != null && '/' in album.songs.first().folder
            val isAlbum = mayBeAlbum && find(album.coverKey, name = null) { online.ofAlbum(name, artist) }
            if (!isAlbum) findForSongs(album.songs)
        }
        progress = progress.copy(albumsChecked = progress.albumsChecked + 1)
        onProgress(progress)
    }
}
