package ru.rainedev.sirinmusic.ui

import ru.rainedev.sirinmusic.trackCount
import ru.rainedev.sirinmusic.R
import ru.rainedev.sirinmusic.strings
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material3.*
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import ru.rainedev.sirinmusic.AppState
import ru.rainedev.sirinmusic.data.albumsOnDevice
import ru.rainedev.sirinmusic.data.artistsOnDevice
import ru.rainedev.sirinmusic.data.artistPhotoKey
import ru.rainedev.sirinmusic.data.filterLibrary
import ru.rainedev.sirinmusic.data.trackMatches
import ru.rainedev.sirinmusic.data.tracksOnDevice
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/** null означает, что результат именно этого запроса ещё не готов. */
@Composable
private fun <T> searchRows(
    active: Boolean, rows: List<T>, query: String, matches: (T, String) -> Boolean,
): List<T>? {
    if (!active) return emptyList()
    if (query.isEmpty()) return rows
    var result by remember(rows, query) { mutableStateOf<List<T>?>(null) }
    LaunchedEffect(rows, query) {
        delay(200)
        result = withContext(Dispatchers.Default) { filterLibrary(rows, query, matches) }
    }
    return result
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LibraryScreen(state: AppState, ratings: Map<Long, String>, ratingPending: Set<Long>, hasSession: Boolean, artworkUrl: (String?, Int) -> String?,
    onTrack: (Long) -> Unit, onArtist: (String) -> Unit, onAlbum: (String, String) -> Unit,
    onFavorite: (Long) -> Unit, onArtistFavorite: (String) -> Unit, onAlbumFavorite: (String, String) -> Unit,
    onRate: (Long, String) -> Unit, onAddToPlaylist: (Long) -> Unit, contentPadding: PaddingValues,
    favoritesOnly: Boolean = false, selectionMode: Boolean = false, onFavoriteTrack: (Long) -> Unit = onTrack,
    onRefresh: () -> Unit) {
    var tab by rememberSaveable { mutableIntStateOf(0) }
    var query by rememberSaveable { mutableStateOf("") }
    var favoritesFilter by rememberSaveable { mutableStateOf(favoritesOnly) }
    val source = if (favoritesFilter) state.favorites else state.tracks
    val tracks = remember(source, state.cachedTrackIds, state.offline) {
        tracksOnDevice(source, state.cachedTrackIds, state.offline)
    }
    val artists = if (state.offline && tab == 1) remember(tracks) { artistsOnDevice(tracks) }
        else if (favoritesFilter) state.favoriteArtistRows else state.artists
    val albums = if (state.offline && tab == 2) remember(tracks) { albumsOnDevice(tracks) }
        else if (favoritesFilter) state.favoriteAlbumRows else state.albums
    val favoriteIds = remember(state.favorites) { state.favorites.map { it.key }.toSet() }
    val needle = query.trim()
    val trackRows = searchRows(tab == 0, tracks, needle, ::trackMatches)
    val artistRows = searchRows(tab == 1, artists, needle) { item, q -> item.artist.contains(q, ignoreCase = true) }
    val albumRows = searchRows(tab == 2, albums, needle) { item, q ->
        item.album.contains(q, ignoreCase = true) || item.artist.contains(q, ignoreCase = true)
    }
    val searchPending = trackRows == null || artistRows == null || albumRows == null
    val shownTracks = trackRows.orEmpty()
    val shownArtists = artistRows.orEmpty()
    val shownAlbums = albumRows.orEmpty()
    PullToRefreshBox(isRefreshing = state.libraryLoading, onRefresh = onRefresh,
        modifier = Modifier.fillMaxSize().padding(top = contentPadding.calculateTopPadding())) {
    Column(Modifier.fillMaxSize()) {
        OutlinedTextField(value = query, onValueChange = { query = it }, label = { Text(strings(R.string.library_screen_1)) },
            singleLine = true, modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp))
        if (!favoritesOnly) FilterChip(selected = favoritesFilter, onClick = { favoritesFilter = !favoritesFilter },
            label = { Text(strings(R.string.main_activity_8)) }, modifier = Modifier.padding(horizontal = 16.dp))
        if (selectionMode) Text(strings(R.string.library_screen_2), modifier = Modifier.padding(16.dp))
        PrimaryTabRow(selectedTabIndex = tab) {
            (if (selectionMode) listOf(strings(R.string.library_screen_3)) else listOf(strings(R.string.library_screen_3), strings(R.string.library_screen_4), strings(R.string.library_screen_5))).forEachIndexed { index, title ->
                Tab(selected = tab == index, onClick = { tab = index }, text = { Text(title) })
            }
        }
        if (state.libraryLoading) LinearProgressIndicator(Modifier.fillMaxWidth())
        LazyVerticalGrid(columns = GridCells.Adaptive(360.dp), modifier = Modifier.weight(1f), contentPadding = PaddingValues(bottom = contentPadding.calculateBottomPadding())) {
            val empty = when(tab) { 0 -> shownTracks.isEmpty(); 1 -> shownArtists.isEmpty(); else -> shownAlbums.isEmpty() }
            if (searchPending) item(span = { GridItemSpan(maxLineSpan) }) { LinearProgressIndicator(Modifier.fillMaxWidth()) }
            if (empty && !state.libraryLoading && !searchPending) item(span = { GridItemSpan(maxLineSpan) }) {
                EmptyState(
                    when {
                        state.offline && needle.isEmpty() -> strings(R.string.offline_library_empty)
                        favoritesFilter -> strings(R.string.library_screen_6)
                        else -> strings(R.string.library_screen_7)
                    },
                    if (state.offline && needle.isEmpty()) strings(R.string.offline_library_empty_hint) else strings(R.string.library_screen_8),
                )
            }
            when (tab) {
                0 -> items(shownTracks, key = { it.key }, span = { GridItemSpan(maxLineSpan) }) { t ->
                    TrackRow(t, artworkUrl, t.key in favoriteIds, ratings[t.key], "favorite:${t.key}" in state.busy,
                        hasSession && t.key !in ratingPending,
                        { if (favoritesFilter && !selectionMode) onFavoriteTrack(t.key) else onTrack(t.key) },
                        { onFavorite(t.key) }, { onRate(t.key, it) }, { onAddToPlaylist(t.key) })
                }
                1 -> items(shownArtists, key = { it.artist }) { a ->
                    val cover = artworkUrl(a.artwork ?: a.coverTrackId?.let { "/api/artwork/$it" }, 96)
                    val photo = artworkUrl(state.artistPhotos[artistPhotoKey(a.artist)], 96)
                    RowCard(photo ?: cover, a.artist, trackCount(a.tracks), fallbackArtworkUrl = cover,
                        trailing = { FavoriteButton(a.artist in state.favoriteArtists, "artist:${a.artist}" !in state.busy) { onArtistFavorite(a.artist) } },
                        onClick = { onArtist(a.artist) })
                }
                else -> items(shownAlbums, key = { "${it.artist.length}:${it.artist}${it.album}" }) { a ->
                    RowCard(artworkUrl(a.artwork ?: a.coverTrackId?.let { "/api/artwork/$it" }, 96), a.album, strings(R.string.library_screen_9, a.artist, trackCount(a.tracks)),
                        trailing = { FavoriteButton((a.artist to a.album) in state.favoriteAlbums, "album:${a.artist}/${a.album}" !in state.busy) { onAlbumFavorite(a.artist, a.album) } },
                        onClick = { onAlbum(a.artist, a.album) })
                }
            }
        }
    }
    }
}

@Composable
fun EmptyState(title: String, description: String) {
    Column(Modifier.fillMaxWidth().padding(24.dp)) {
        Text(title, style = MaterialTheme.typography.titleMedium)
        Text(description, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 8.dp))
    }
}
