package io.github.slackin.slapster.ui

import androidx.annotation.StringRes
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SecondaryScrollableTabRow
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.SaveableStateHolder
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.slackin.slapster.LibraryState
import io.github.slackin.slapster.MusicPage
import io.github.slackin.slapster.PlayerViewModel
import io.github.slackin.slapster.PlaylistDialog
import io.github.slackin.slapster.R
import io.github.slackin.slapster.art.art
import io.github.slackin.slapster.art.artOf
import io.github.slackin.slapster.player.Album
import io.github.slackin.slapster.player.AlbumArtist
import io.github.slackin.slapster.player.MusicLibrary
import io.github.slackin.slapster.player.Playlist
import io.github.slackin.slapster.player.Song

/** Big enough to look sharp in a list, on any screen. */
private const val THUMBNAIL_PX = 160

private enum class LibraryTab(@param:StringRes val label: Int) {
    ARTISTS(R.string.artists),
    ALBUMS(R.string.albums),
    SONGS(R.string.songs),
    PLAYLISTS(R.string.playlists),
    FOLDERS(R.string.folders),
}

@Composable
fun MusicScreen(
    library: LibraryState,
    currentSong: Long?,
    model: PlayerViewModel,
    pageStates: SaveableStateHolder,
    modifier: Modifier = Modifier,
) {
    Column(modifier) {
        val music = library.music
        if (music == null) {
            Header(stringResource(R.string.music))
            LinearProgressIndicator(Modifier.fillMaxWidth())
            return@Column
        }
        val songs = SongActions(currentSong, music, model)
        val page = library.pages.last()
        // Remembers how far each page was scrolled.
        pageStates.SaveableStateProvider(page.toString()) {
            when (page) {
                MusicPage.Home -> Home(music, library.playlists, songs)
                MusicPage.Search -> Search(music, songs)
                is MusicPage.ArtistPage -> ArtistPage(music, page.artist, songs)
                is MusicPage.AlbumPage -> AlbumPage(music, page.id, songs)
                is MusicPage.FolderPage -> FolderPage(music, page.path, songs)
                MusicPage.Covers -> CoversPage(music, model)
                MusicPage.About -> AboutPage(model::openPage, model::closePage)
                is MusicPage.LicensePage -> LicensePage(page.file, model::closePage)
                is MusicPage.PlaylistPage -> PlaylistPage(library.playlists.firstOrNull { it.id == page.id }, songs)
            }
        }
    }
}

/** What the lists on every page need. */
private class SongActions(val current: Long?, val music: MusicLibrary, val model: PlayerViewModel) {
    fun open(page: MusicPage) = model.openPage(page)
}

@Composable
private fun Home(music: MusicLibrary, playlists: List<Playlist>, actions: SongActions) {
    var tab by rememberSaveable { mutableIntStateOf(0) }
    Header(stringResource(R.string.music)) {
        ActionIcon(R.drawable.ic_search, R.string.search) { actions.open(MusicPage.Search) }
        Menu(
            R.string.album_covers to { actions.open(MusicPage.Covers) },
            R.string.about to { actions.open(MusicPage.About) },
        )
    }
    SecondaryScrollableTabRow(tab, edgePadding = 0.dp, minTabWidth = 72.dp) {
        LibraryTab.entries.forEachIndexed { index, entry ->
            Tab(
                selected = tab == index,
                onClick = { tab = index },
                text = { Text(stringResource(entry.label), maxLines = 1, softWrap = false) },
            )
        }
    }
    // Playlists can be left when all music is gone.
    if (music.songs.isEmpty() && (LibraryTab.entries[tab] != LibraryTab.PLAYLISTS || playlists.isEmpty())) {
        Message(stringResource(R.string.no_music))
        return
    }
    when (LibraryTab.entries[tab]) {
        LibraryTab.ARTISTS -> LazyColumn {
            items(music.artists, key = { it.artist.toString() }) { artist ->
                ListItem(
                    headlineContent = { OneLine(artist.artist.label()) },
                    supportingContent = { Text(albumsAndSongs(artist.albums.size, artist.songs.size)) },
                    leadingContent = { Cover(artist.albums.first()) },
                    modifier = Modifier.clickable { actions.open(MusicPage.ArtistPage(artist.artist)) },
                )
            }
        }
        LibraryTab.ALBUMS -> LazyColumn {
            items(music.albums, key = { it.id }) { AlbumRow(it, actions, supporting = it.artist.label()) }
        }
        LibraryTab.SONGS -> LazyColumn {
            item(key = "play") { PlayButtons(music.songs, actions) }
            itemsIndexed(music.songs, key = { _, song -> song.id }) { index, song ->
                SongRow(song, actions) { actions.model.play(music.songs, index) }
            }
        }
        LibraryTab.PLAYLISTS -> PlaylistList(playlists, actions)
        LibraryTab.FOLDERS -> LazyColumn {
            items(music.folders, key = { it.path }) { folder ->
                ListItem(
                    headlineContent = { Text(folder.name.ifEmpty { stringResource(R.string.main_folder) }) },
                    supportingContent = { Text(songCount(folder.songs.size)) },
                    overlineContent = folder.path.substringBeforeLast('/', "").takeIf { it.isNotEmpty() }
                        ?.let { { OneLine(it.replace("/", " / ")) } },
                    leadingContent = {
                        Art(music.artOf(folder.songs.first()), THUMBNAIL_PX, R.drawable.ic_folder, Modifier.size(48.dp))
                    },
                    modifier = Modifier.clickable { actions.open(MusicPage.FolderPage(folder.path)) },
                )
            }
        }
    }
}

@Composable
private fun ArtistPage(music: MusicLibrary, artist: AlbumArtist, actions: SongActions) {
    // Its files may have been deleted while it was open.
    val albums = music.artists.firstOrNull { it.artist == artist }?.albums.orEmpty()
    Header(artist.label(), onBack = actions.model::closePage)
    LazyColumn {
        item(key = "play") { PlayButtons(albums.flatMap { it.songs }, actions) }
        items(albums, key = { it.id }) { AlbumRow(it, actions, supporting = songCount(it.songs.size)) }
    }
}

@Composable
private fun AlbumPage(music: MusicLibrary, id: String, actions: SongActions) {
    val album = music.albums.firstOrNull { it.id == id }
    val songs = album?.songs.orEmpty()
    Header(album.label(), album?.artist?.label(), onBack = actions.model::closePage)
    LazyColumn {
        item(key = "play") {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Art(
                    album?.art,
                    size = THUMBNAIL_PX * 2,
                    R.drawable.ic_music,
                    Modifier.padding(start = 16.dp).size(96.dp),
                )
                PlayButtons(songs, actions)
            }
        }
        itemsIndexed(songs, key = { _, song -> song.id }) { index, song ->
            // On a compilation, who sings each song matters.
            val artist = song.artist.takeIf { album?.artist != it?.let(AlbumArtist::Named) }
            SongRow(song, actions, supporting = artist, number = song.trackNumber) { actions.model.play(songs, index) }
        }
    }
}

@Composable
private fun FolderPage(music: MusicLibrary, path: String, actions: SongActions) {
    val songs = music.folders.firstOrNull { it.path == path }?.songs.orEmpty()
    Header(
        path.substringAfterLast('/').ifEmpty { stringResource(R.string.main_folder) },
        path.substringBeforeLast('/', "").replace("/", " / "),
        onBack = actions.model::closePage,
    )
    LazyColumn {
        item(key = "play") { PlayButtons(songs, actions) }
        itemsIndexed(songs, key = { _, song -> song.id }) { index, song ->
            SongRow(song, actions) { actions.model.play(songs, index) }
        }
    }
}

@Composable
private fun PlaylistList(playlists: List<Playlist>, actions: SongActions) {
    val (own, found) = playlists.partition { it.isOwn }
    LazyColumn {
        item(key = "new") {
            ListItem(
                headlineContent = { Text(stringResource(R.string.new_playlist)) },
                leadingContent = { Icon(painterResource(R.drawable.ic_add), null) },
                modifier = Modifier.clickable { actions.model.createPlaylist() },
            )
        }
        items(own, key = { it.id }) { PlaylistRow(it, actions) }
        if (found.isNotEmpty()) {
            item(key = "found") {
                Text(
                    stringResource(R.string.found_playlists),
                    Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
        }
        items(found, key = { it.id }) { PlaylistRow(it, actions) }
    }
}

@Composable
private fun PlaylistRow(playlist: Playlist, actions: SongActions) {
    ListItem(
        headlineContent = { Text(playlist.name, maxLines = 2, overflow = TextOverflow.Ellipsis) },
        supportingContent = { Text(songCount(playlist.songs.size)) },
        leadingContent = { Icon(painterResource(R.drawable.ic_queue), null) },
        trailingContent = {
            AddMenu(
                playlist.songs,
                actions,
                R.string.delete_playlist to { actions.model.ask(PlaylistDialog.Delete(playlist)) },
            )
        },
        modifier = Modifier.clickable { actions.open(MusicPage.PlaylistPage(playlist.id)) },
    )
}

@Composable
private fun PlaylistPage(playlist: Playlist?, actions: SongActions) {
    Header(playlist?.name.orEmpty(), onBack = actions.model::closePage) {
        if (playlist == null) return@Header
        ActionIcon(R.drawable.ic_delete, R.string.delete_playlist) { actions.model.ask(PlaylistDialog.Delete(playlist)) }
        if (playlist.isOwn) Menu(R.string.rename to { actions.model.ask(PlaylistDialog.Rename(playlist)) })
    }
    if (playlist == null) return
    LazyColumn {
        item(key = "play") {
            PlayButtons(playlist.songs, actions)
            if (playlist.missing > 0) {
                Message(pluralStringResource(R.plurals.songs_missing, playlist.missing, playlist.missing))
            }
        }
        // The same song can be in a playlist twice, so only its position is unique.
        itemsIndexed(playlist.entries) { position, entry ->
            val song = entry.song ?: return@itemsIndexed
            val changes = if (playlist.isOwn) {
                arrayOf(
                    R.string.move_up to { actions.model.moveInPlaylist(playlist, position, by = -1) },
                    R.string.move_down to { actions.model.moveInPlaylist(playlist, position, by = 1) },
                    R.string.remove_from_playlist to { actions.model.removeFromPlaylist(playlist, position) },
                )
            } else {
                emptyArray()
            }
            SongRow(song, actions, menu = changes) {
                val before = playlist.entries.take(position).count { it.song != null }
                actions.model.play(playlist.songs, before)
            }
        }
    }
}

@Composable
private fun Search(music: MusicLibrary, actions: SongActions) {
    var text by rememberSaveable { mutableStateOf("") }
    val found = remember(music, text) { music.search(text) }
    val focus = remember { FocusRequester() }
    Row(Modifier.padding(start = 4.dp, end = 16.dp, top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        ActionIcon(R.drawable.ic_back, R.string.back, actions.model::closePage)
        OutlinedTextField(
            value = text,
            onValueChange = { text = it },
            placeholder = { OneLine(stringResource(R.string.search_hint)) },
            singleLine = true,
            modifier = Modifier.fillMaxWidth().focusRequester(focus),
        )
    }
    // Not when coming back to results.
    LaunchedEffect(Unit) { if (text.isEmpty()) focus.requestFocus() }
    if (found.isEmpty() && text.isNotBlank()) Message(stringResource(R.string.nothing_found))
    LazyColumn {
        itemsIndexed(found, key = { _, song -> song.id }) { index, song ->
            SongRow(song, actions) { actions.model.play(found, index) }
        }
    }
}

@Composable
private fun PlayButtons(songs: List<Song>, actions: SongActions) {
    Row(Modifier.padding(16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Button({ actions.model.playInOrder(songs) }, enabled = songs.isNotEmpty()) {
            Text(stringResource(R.string.play), maxLines = 1)
        }
        FilledTonalButton({ actions.model.shuffle(songs) }, enabled = songs.isNotEmpty()) {
            Text(stringResource(R.string.shuffle), maxLines = 1)
        }
    }
}

@Composable
private fun AlbumRow(album: Album, actions: SongActions, supporting: String) {
    ListItem(
        headlineContent = { Text(album.label(), maxLines = 2, overflow = TextOverflow.Ellipsis) },
        supportingContent = { OneLine(supporting) },
        leadingContent = { Cover(album) },
        trailingContent = { AddMenu(album.songs, actions) },
        modifier = Modifier.clickable { actions.open(MusicPage.AlbumPage(album.id)) },
    )
}

@Composable
private fun SongRow(
    song: Song,
    actions: SongActions,
    supporting: String? = listOfNotNull(song.artist, song.album).joinToString(" · "),
    number: Int? = null,
    menu: Array<Pair<Int, () -> Unit>> = emptyArray(),
    onClick: () -> Unit,
) {
    val color = if (song.id == actions.current) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface
    ListItem(
        headlineContent = { Text(song.title, color = color, maxLines = 2, overflow = TextOverflow.Ellipsis) },
        supportingContent = supporting?.takeIf { it.isNotEmpty() }?.let { { OneLine(it) } },
        leadingContent = number?.let { { Text("$it", Modifier.widthIn(min = 24.dp), color = color) } },
        trailingContent = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(formatTime(song.durationMs))
                AddMenu(listOf(song), actions, *menu)
            }
        },
        modifier = Modifier.clickable(onClick = onClick),
    )
}

@Composable
private fun AddMenu(songs: List<Song>, actions: SongActions, vararg more: Pair<Int, () -> Unit>) = Menu(
    R.string.play_next to { actions.model.playNext(songs) },
    R.string.add_to_queue to { actions.model.addToQueue(songs) },
    R.string.add_to_playlist to { actions.model.addToPlaylist(songs) },
    *more,
)

@Composable
private fun Cover(album: Album) =
    Art(album.art, THUMBNAIL_PX, R.drawable.ic_music, Modifier.size(48.dp))

@Composable
internal fun OneLine(text: String) = Text(text, maxLines = 1, overflow = TextOverflow.Ellipsis)

@Composable
private fun Album?.label(): String = this?.name ?: stringResource(R.string.unknown_album)

@Composable
internal fun AlbumArtist.label(): String = when (this) {
    is AlbumArtist.Named -> name
    AlbumArtist.Various -> stringResource(R.string.various_artists)
    AlbumArtist.Unknown -> stringResource(R.string.unknown_artist)
}

@Composable
private fun songCount(count: Int) = pluralStringResource(R.plurals.song_count, count, count)

@Composable
private fun albumsAndSongs(albums: Int, songs: Int) =
    pluralStringResource(R.plurals.album_count, albums, albums) + " · " + songCount(songs)

/** "3:07", or "1:02:03" for an hour or more. */
internal fun formatTime(ms: Long): String {
    val seconds = ms / 1000
    val rest = "%02d".format(seconds % 60)
    return if (seconds < 3600) "${seconds / 60}:$rest" else "${seconds / 3600}:%02d:$rest".format(seconds / 60 % 60)
}
