package io.github.slackin.slapster.player

import android.content.Context
import android.net.Uri
import android.os.Environment
import android.provider.DocumentsContract
import io.github.slackin.slapster.Settings
import io.github.slackin.slapster.transfer.DEVICE_STORAGE
import io.github.slackin.slapster.transfer.INTERNAL_VOLUME
import io.github.slackin.slapster.transfer.PickedFolder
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
) {
    val songs: List<Song> get() = entries.mapNotNull { it.song }
    val missing: Int get() = entries.count { it.song == null }
}

/**
 * Playlists are .m3u8 files in a "Playlists" folder in the save folder, so that
 * they survive reinstalling the app and work in other players. Playlist files
 * elsewhere on the device can be played, but aren't changed.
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
            .filter { (path, _) -> folder == null || !path.startsWith("$folder/") }
            .map { (path, content) ->
                Playlist(
                    path,
                    path.substringAfterLast('/').substringBeforeLast('.').replace('_', ' '),
                    isOwn = false,
                    parseM3u(content, path.substringBeforeLast('/'), library),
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
        if (newName.equals(playlist.name, ignoreCase = true)) files.deleteFile(playlist.name + EXTENSION)
        files.write(newName + EXTENSION, content)
        if (!newName.equals(playlist.name, ignoreCase = true)) files.deleteFile(playlist.name + EXTENSION)
    }

    fun delete(playlist: Playlist) {
        ownFolder(create = false)?.deleteFile(playlist.name + EXTENSION)
    }

    /** [name], or "name (2)" and so on if there already is one. */
    private fun PickedFolder.freeName(name: String, except: String? = null): String = generateSequence(1) { it + 1 }
        .map { if (it == 1) safeFileName(name) else "${safeFileName(name)} ($it)" }
        .first { it.equals(except, ignoreCase = true) || find(it + EXTENSION) == null }

    private fun ownFolder(create: Boolean): PickedFolder? {
        val root = PickedFolder.open(context.contentResolver, settings.downloadFolder ?: return null)
        return if (create) root.folder(FOLDER) else root.existingFolder(FOLDER)
    }

    private fun folderPath(): String? = settings.downloadFolder?.let(::pathOf)?.let { "$it/$FOLDER" }
}

/** The path of a folder the user picked, if it is on the device's own storage. */
private fun pathOf(tree: Uri): String? {
    if (tree.authority != DEVICE_STORAGE) return null
    val id = DocumentsContract.getTreeDocumentId(tree)
    val volume = id.substringBefore(':')
    @Suppress("DEPRECATION") // Only used to write playlist paths, not to open files.
    val storage = if (volume == INTERNAL_VOLUME) Environment.getExternalStorageDirectory().path else "/storage/$volume"
    return "$storage/${id.substringAfter(':')}".trimEnd('/')
}
