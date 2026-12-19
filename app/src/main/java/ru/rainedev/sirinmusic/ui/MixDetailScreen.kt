package ru.rainedev.sirinmusic.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.OfflinePin
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.launch
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import ru.rainedev.sirinmusic.AppState
import ru.rainedev.sirinmusic.R
import ru.rainedev.sirinmusic.data.mixTracksOnDevice
import ru.rainedev.sirinmusic.playback.PlayerUi
import ru.rainedev.sirinmusic.playback.mixCacheKey
import ru.rainedev.sirinmusic.strings
import ru.rainedev.sirinmusic.trackCount

@Composable
fun MixDetailScreen(
    state: AppState,
    player: PlayerUi,
    artworkUrl: (String?, Int) -> String?,
    onPlay: (Int) -> Unit,
    onReorder: (Int, Int) -> Unit,
    onRetry: () -> Unit,
    contentPadding: PaddingValues,
    onCache: (String) -> Unit = {},
    onCancelCache: () -> Unit = {},
) {
    val detail = state.mixDetail
    val tracks = mixTracksOnDevice(detail.tracks, state.cachedTrackIds, state.offline)
    val cache = state.playlistCache?.takeIf { it.key == mixCacheKey(detail.kind ?: "") }
    val fullyCached = tracks.isNotEmpty() && tracks.all { it.key in state.cachedTrackIds }
    val currentId = player.current?.key
    val currentIndex = currentTrackIndex(tracks.map { it.key }, currentId)
    val listState = rememberLazyListState()
    val reorder = rememberQueueReorderState()
    val shown = reorder.shown(tracks)
    val rowHeight = queueRowHeightPx()
    val headerCount = 1 + if (detail.loading) 1 else 0
    val pinned = rememberPinnedCurrent(listState, if (currentIndex >= 0) currentIndex + headerCount else -1)
    val currentTrack = tracks.getOrNull(currentIndex)
    val scope = rememberCoroutineScope()
    Box(Modifier.fillMaxSize()) {
        LazyColumn(state = listState, contentPadding = contentPadding) {
            if (detail.loading) item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
            item {
                Column(Modifier.padding(16.dp)) {
                    Text(detail.title.ifBlank { strings(R.string.mix_detail_title) }, style = MaterialTheme.typography.headlineSmall)
                    detail.mix?.subtitle?.let { Text(it, Modifier.padding(top = 8.dp), color = MaterialTheme.colorScheme.onSurfaceVariant) }
                    Text(trackCount(tracks.size), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Row(Modifier.fillMaxWidth().padding(top = 12.dp)) {
                        Button(onClick = { onPlay(0) }, enabled = tracks.any { it.ready && it.key > 0 }) {
                            Icon(Icons.Rounded.PlayArrow, null); Text(strings(R.string.playlists_screen_11))
                        }
                        if (!state.offline && detail.kind != null) {
                            if (cache?.running == true) {
                                IconButton(onClick = onCancelCache) { Icon(Icons.Rounded.Close, strings(R.string.playlist_cache_cancel)) }
                            } else {
                                IconButton(onClick = { onCache(detail.kind) }, enabled = tracks.isNotEmpty()) {
                                    Icon(if (fullyCached) Icons.Rounded.OfflinePin else Icons.Rounded.Download,
                                        if (fullyCached) strings(R.string.playlist_cache_saved) else strings(R.string.mix_cache_save))
                                }
                            }
                        }
                    }
                    if (cache?.running == true) {
                        Text(strings(R.string.playlist_cache_progress, cache.done, cache.total),
                            style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 8.dp))
                        LinearProgressIndicator(progress = { if (cache.total == 0) 0f else cache.done / cache.total.toFloat() },
                            modifier = Modifier.fillMaxWidth().padding(top = 4.dp))
                    }
                }
            }
            if (!detail.loading && tracks.isEmpty()) item {
                EmptyState(
                    if (state.offline) strings(R.string.offline_playlist_missing) else strings(R.string.mix_detail_missing),
                    if (state.offline) strings(R.string.offline_library_empty_hint) else strings(R.string.mix_detail_empty),
                )
                androidx.compose.material3.TextButton(onClick = onRetry, modifier = Modifier.padding(horizontal = 16.dp)) {
                    Text(strings(R.string.lyrics_screen_8))
                }
            }
            itemsIndexed(shown, key = { _, t -> t.key }) { index, track ->
                val sourceIndex = if (reorder.dragging) reorder.order.getOrElse(index) { index } else index
                QueueTrackRow(
                    artworkUrl = if (track.ready) artworkUrl(track.artworkPath, 96) else null,
                    title = track.title ?: strings(R.string.playlists_screen_16),
                    subtitle = track.artist,
                    current = track.key == currentId,
                    reorderable = tracks.size > 1,
                    dragging = reorder.draggingIndex == index,
                    dragOffset = reorder.dragOffset,
                    onClick = { if (track.ready) onPlay(sourceIndex) },
                    onDragStart = { reorder.begin(index, tracks.size) },
                    onDrag = { reorder.drag(it, rowHeight) },
                    onDragEnd = { reorder.end()?.let { (from, to) -> onReorder(from, to) } },
                )
            }
        }
        if (currentTrack != null) {
            Box(Modifier.padding(top = contentPadding.calculateTopPadding())) {
                PinnedCurrentTrack(
                    visible = pinned && !reorder.dragging,
                    artworkUrl = artworkUrl(currentTrack.artworkPath, 96),
                    title = currentTrack.title ?: strings(R.string.queue_now_playing),
                    subtitle = currentTrack.artist,
                    onClick = { scope.launch { listState.animateScrollToItem(currentIndex + headerCount) } },
                )
            }
        }
    }
}
