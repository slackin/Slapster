package io.github.slackin.slapster.player

import android.content.Context
import android.content.IntentSender
import android.os.Build
import io.github.slackin.slapster.Settings
import io.github.slackin.slapster.transfer.PickedFolder
import io.github.slackin.slapster.transfer.devicePath
import io.github.slackin.slapster.transfer.safeFileName

private const val FOLDER = "Playlists"
private const val EXTENSION = ".m3u8"

data class Playlist(
    /** Unique, and stays the same when songs are added. */
    val id: String,
    val name: String,
    /** Only the ones made in this app can be changed. */
    val isOwn: Boolean,
    val entries: List<PlaylistEntry>,
    /** The file, for ones that weren't made in this app. */
    val file: PlaylistFile? = null,
) {
    val songs: List<Song> get() = entries.mapNotNull { it.song }
    val missing: Int get() = entries.count { it.song == null }
}

sealed interface DeleteResult {
    data object Deleted : DeleteResult

    /** Android wants to ask the user first. It then deletes the file by itself. */
    data class NeedsConsent(val request: IntentSender) : DeleteResult

    /** The user would have to pick the folder that it's in first. */
    data object NotAllowed : DeleteResult
}

/**
 * Playlists are .m3u8 files in a "Playlists" folder in the save folder, so that
 * they survive reinstalling the app and work in other players. Playlist files
 * elsewhere on the device can be played and deleted, but aren't changed.
 */
class Playlists(private val context: Context, private val settings: Settings, private val index: MediaIndex) {
    val canCreate: Boolean get() = settings.downloadFolder != null

    fun load(library: MusicLibrary): List<Playlist> {
        val folder = folderPath()
        val own = ownFolder(create = false)?.let { files ->
            files.entries()
                .filter { !it.isFolder && it.name.endsWith(EXTENSION, ignoreCase = true) }
                .mapNotNull { file ->
                    val content = files.read(file.name) ?: return@mapNotNull null
                    Playlist(
                        "own/${file.name}",
                        file.name.dropLast(EXTENSION.length),
                        isOwn = true,
                        parseM3u(content, folder.orEmpty(), library),
                    )
                }
        }.orEmpty()
        val found = index.playlistFiles()
            .filter { folder == null || !it.path.startsWith("$folder/") }
            .map {
                Playlist(
                    it.path,
                    it.path.substringAfterLast('/').substringBeforeLast('.').replace('_', ' '),
                    isOwn = false,
                    parseM3u(it.content, it.path.substringBeforeLast('/'), library),
                    it,
                )
            }
            .filter { it.songs.isNotEmpty() }
        return own.sortedBy { it.name.lowercase() } + found.sortedBy { it.name.lowercase() }
    }

    /** Returns the name it got, which differs from [name] if that isn't possible or already taken. */
    fun create(name: String, songs: List<Song>): String {
        val files = checkNotNull(ownFolder(create = true))
        val freeName = files.freeName(name)
        files.write(freeName + EXTENSION, writeM3u(songs.map { PlaylistEntry("", it) }, folderPath()))
        return freeName
    }

    fun change(playlist: Playlist, entries: List<PlaylistEntry>) {
        ownFolder(create = true)?.write(playlist.name + EXTENSION, writeM3u(entries, folderPath()))
    }

    fun rename(playlist: Playlist, name: String) {
        val files = ownFolder(create = false) ?: return
        val content = files.read(playlist.name + EXTENSION) ?: return
        if (safeFileName(name) == playlist.name) return
        val newName = files.freeName(name, except = playlist.name)
        // On storage that ignores case, the old name can be the same file.
        if (newName.equals(playlist.name, ignoreCase = true)) files.delete(playlist.name + EXTENSION)
        files.write(newName + EXTENSION, content)
        if (!newName.equals(playlist.name, ignoreCase = true)) files.delete(playlist.name + EXTENSION)
    }

    /** Deletes the playlist's file. The songs in it stay. */
    fun delete(playlist: Playlist): DeleteResult {
        val file = playlist.file
        return when {
            file == null -> {
                ownFolder(create = false)?.delete(playlist.name + EXTENSION)
                DeleteResult.Deleted
            }
            deleteInPickedFolder(file.path) -> DeleteResult.Deleted
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.R ->
                DeleteResult.NeedsConsent(index.requestToDeletePlaylist(file.mediaId))
            else -> DeleteResult.NotAllowed
        }
    }

    /** Returns false if the file isn't in a folder that the user picked. */
    private fun deleteInPickedFolder(path: String): Boolean {
        for (location in settings.locations) {
            val root = devicePath(location) ?: continue
            if (!path.startsWith("$root/", ignoreCase = true)) continue
            val names = path.drop(root.length + 1).split('/')
            val folder = names.dropLast(1)
                .fold(PickedFolder.open(context.contentResolver, location) as PickedFolder?) { folder, name ->
                    folder?.existingFolder(name)
                }
            if (folder?.find(names.last())?.isFolder != false) continue
            folder.delete(names.last())
            return true
        }
        return false
    }

    /** [name], or "name (2)" and so on if there already is one. */
    private fun PickedFolder.freeName(name: String, except: String? = null): String = generateSequence(1) { it + 1 }
        .map { if (it == 1) safeFileName(name) else "${safeFileName(name)} ($it)" }
        .first { it.equals(except, ignoreCase = true) || find(it + EXTENSION) == null }

    private fun ownFolder(create: Boolean): PickedFolder? {
        val root = PickedFolder.open(context.contentResolver, settings.downloadFolder ?: return null)
        return if (create) root.folder(FOLDER) else root.existingFolder(FOLDER)
    }

    private fun folderPath(): String? = settings.downloadFolder?.let(::devicePath)?.let { "$it/$FOLDER" }
}
