package io.github.slackin.slapster.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.slackin.slapster.PlayerViewModel
import io.github.slackin.slapster.R
import io.github.slackin.slapster.SlapsterApplication
import io.github.slackin.slapster.art.ArtSource
import io.github.slackin.slapster.art.CoverSearch
import io.github.slackin.slapster.art.CoverStore
import io.github.slackin.slapster.art.SearchStatus
import io.github.slackin.slapster.art.coverKey
import io.github.slackin.slapster.player.AlbumArtist
import io.github.slackin.slapster.player.MediaKind
import io.github.slackin.slapster.player.MusicLibrary
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private const val THUMBNAIL_PX = 160
private const val CONTRIBUTE = "https://musicbrainz.org/doc/How_to_Contribute"

/** A cover from the internet, for an album or a loose song. */
private data class OnlineCover(val key: String, val name: String, val artist: String?, val isUsed: Boolean)

/** Finds missing covers on the internet, and lists the ones that were found. */
@Composable
fun CoversPage(music: MusicLibrary, model: PlayerViewModel) {
    val app = LocalContext.current.applicationContext as SlapsterApplication
    val search by model.coverSearch.collectAsStateWithLifecycle()
    val version by app.art.version.collectAsStateWithLifecycle()
    val found by produceState(emptyList<OnlineCover>(), music, version) {
        value = withContext(Dispatchers.IO) { app.covers.of(music) }
    }

    // While nothing is running, it's worked out again, because there can be new albums.
    val remembered by produceState<CoverSearch?>(null, music, search?.status) {
        value = withContext(Dispatchers.IO) { app.coverFinder.progressIn(music) }
    }
    val progress = search?.takeIf { it.status == SearchStatus.RUNNING } ?: remembered

    Header(stringResource(R.string.album_covers), onBack = model::closePage)
    LazyColumn {
        item(key = "search") {
            Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(stringResource(R.string.covers_text), style = MaterialTheme.typography.bodyMedium)
                if (search?.status == SearchStatus.RUNNING) {
                    Running(search ?: CoverSearch(), onCancel = model::cancelCovers)
                } else {
                    Result(search)
                    remembered?.let { Start(it, onStart = model::findCovers, onStartOver = model::findCoversAgain) }
                }
            }
        }
        if (found.isNotEmpty()) {
            item(key = "found") { Title(stringResource(R.string.covers_found_online)) }
            items(found, key = { it.key }) { cover ->
                ListItem(
                    headlineContent = { Text(cover.name) },
                    supportingContent = cover.artist?.let { { OneLine(it) } },
                    leadingContent = {
                        Art(
                            ArtSource(MediaKind.MUSIC, emptyList(), listOf(cover.key)),
                            THUMBNAIL_PX,
                            R.drawable.ic_music,
                            Modifier.size(56.dp),
                        )
                    },
                    trailingContent = { Switch(cover.isUsed, onCheckedChange = null) },
                    modifier = Modifier.toggleable(cover.isUsed, role = Role.Switch) { model.useCover(cover.key, it) },
                )
            }
        }
        val notFound = progress?.notFound.orEmpty()
        if (notFound.isNotEmpty()) {
            item(key = "not found") {
                Title(stringResource(R.string.covers_not_found))
                Text(
                    stringResource(R.string.covers_not_found_text),
                    Modifier.padding(horizontal = 16.dp).padding(bottom = 4.dp),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            items(notFound) { Text(it, Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) }
            item(key = "contribute") {
                val links = LocalUriHandler.current
                ListItem(
                    headlineContent = { Text(stringResource(R.string.add_covers)) },
                    supportingContent = { Text(stringResource(R.string.add_covers_text)) },
                    modifier = Modifier.clickable { links.openUri(CONTRIBUTE) },
                )
            }
        }
    }
}

@Composable
private fun Running(search: CoverSearch, onCancel: () -> Unit) {
    if (search.albums == 0) {
        LinearProgressIndicator(Modifier.fillMaxWidth())
        Text(stringResource(R.string.preparing))
    } else {
        LinearProgressIndicator({ search.albumsChecked.toFloat() / search.albums }, Modifier.fillMaxWidth())
        Text(albumsChecked(search) + " · " + foundCount(search.found))
    }
    OutlinedButton(onCancel) { Text(stringResource(R.string.cancel)) }
}

/** How the last search ended, if there was one since the app was started. */
@Composable
private fun Result(search: CoverSearch?) {
    when (search?.status) {
        SearchStatus.OFFLINE -> Text(stringResource(R.string.covers_offline), color = MaterialTheme.colorScheme.error)
        SearchStatus.BUSY -> Text(stringResource(R.string.covers_busy), color = MaterialTheme.colorScheme.error)
        SearchStatus.DONE -> Text(stringResource(R.string.covers_done) + " " + foundCount(search.found))
        else -> Unit
    }
}

/** Goes on where the last search stopped, unless everything has been checked. */
@Composable
private fun Start(progress: CoverSearch, onStart: () -> Unit, onStartOver: () -> Unit) {
    when (progress.albumsChecked) {
        0 -> Button(onStart) { Text(stringResource(R.string.find_covers)) }
        progress.albums -> {
            Text(stringResource(if (progress.notFound.isEmpty()) R.string.no_covers_missing else R.string.covers_all_checked))
            OutlinedButton(onStartOver) { Text(stringResource(R.string.covers_check_again)) }
        }
        else -> {
            Text(albumsChecked(progress))
            Button(onStart) { Text(stringResource(R.string.covers_continue)) }
        }
    }
}

@Composable
private fun albumsChecked(search: CoverSearch) = stringResource(R.string.albums_checked, search.albumsChecked, search.albums)

@Composable
private fun foundCount(count: Int) = pluralStringResource(R.plurals.covers_found, count, count)

@Composable
private fun Title(text: String) = Text(
    text,
    Modifier.padding(start = 16.dp, end = 16.dp, top = 20.dp, bottom = 4.dp),
    style = MaterialTheme.typography.titleSmall,
    color = MaterialTheme.colorScheme.primary,
)

private fun CoverStore.of(music: MusicLibrary): List<OnlineCover> = music.albums.flatMap { album ->
    val artist = (album.artist as? AlbumArtist.Named)?.name
    val songs = if (album.isLoose) album.songs.map { OnlineCover(it.coverKey, it.title, it.artist, false) } else emptyList()
    listOf(OnlineCover(album.coverKey, album.name.orEmpty(), artist, false)) + songs
}.distinctBy { it.key }.filter { has(it.key) }.map { it.copy(isUsed = file(it.key) != null) }
