package ru.rainedev.sirinmusic.ui

import ru.rainedev.sirinmusic.trackCount
import ru.rainedev.sirinmusic.R
import ru.rainedev.sirinmusic.strings
import ru.rainedev.sirinmusic.userMessage
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.items as gridItems
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.PlaylistAdd
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import ru.rainedev.sirinmusic.PlaylistDraft
import ru.rainedev.sirinmusic.AppState
import ru.rainedev.sirinmusic.data.Playlist
import ru.rainedev.sirinmusic.data.MusikApi
import ru.rainedev.sirinmusic.data.playlistOnDevice
import ru.rainedev.sirinmusic.playback.PlayerUi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
fun PlaylistsScreen(state: AppState, artworkUrl: (String?, Int) -> String?, onOpen: (Long) -> Unit,
    onCreate: () -> Unit, onRefresh: () -> Unit, contentPadding: PaddingValues) {
    LazyVerticalGrid(columns = GridCells.Adaptive(360.dp), contentPadding = contentPadding) {
        item(span = { GridItemSpan(maxLineSpan) }) {
            Row(Modifier.fillMaxWidth().padding(16.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                Button(onClick = onCreate, enabled = "playlist-mutation" !in state.busy && !state.offline) {
                    Icon(Icons.Rounded.Add, null); Text(strings(R.string.playlists_screen_1), Modifier.padding(start = 8.dp))
                }
                IconButton(onClick = onRefresh, enabled = !state.playlistsLoading && !state.offline) { Icon(Icons.Rounded.Refresh, strings(R.string.playlists_screen_2)) }
            }
        }
        if (state.playlistsLoading) item(span = { GridItemSpan(maxLineSpan) }) { LinearProgressIndicator(Modifier.fillMaxWidth()) }
        if (state.playlists.isEmpty() && !state.playlistsLoading) item(span = { GridItemSpan(maxLineSpan) }) { EmptyState(strings(R.string.playlists_screen_3), strings(R.string.playlists_screen_4)) }
        gridItems(state.playlists, key = { it.id }) { p ->
            RowCard(artworkUrl(p.coverArtwork ?: p.coverTrackId?.let { "/api/artwork/$it" }, 96), p.name,
                strings(R.string.playlists_screen_8, trackCount(p.trackCount), when(p.type) { "smart" -> strings(R.string.playlists_screen_5); "generated" -> strings(R.string.playlists_screen_6); else -> strings(R.string.playlists_screen_7) }),
                onClick = { onOpen(p.id) })
        }
    }
}

@Composable
fun PlaylistDetailScreen(state: AppState, player: PlayerUi, artworkUrl: (String?, Int) -> String?, onPlay: (Long, Int) -> Unit,
    onEdit: (Playlist) -> Unit, onDelete: (Long) -> Unit, onRemove: (Long, String) -> Unit,
    onMove: (Playlist, Int, Int) -> Unit, onReorder: (Playlist, Int, Int) -> Unit, onAdd: () -> Unit, onRetry: () -> Unit, contentPadding: PaddingValues,
    onCache: (Long) -> Unit = {}, onCancelCache: () -> Unit = {}) {
    var deleting by rememberSaveable { mutableStateOf(false) }
    val p = state.playlist?.let { playlistOnDevice(it, state.cachedTrackIds, state.offline) }
    val busy = "playlist-mutation" in state.busy
    val cache = state.playlistCache?.takeIf { it.key == ru.rainedev.sirinmusic.playback.playlistCacheKey(state.playlist?.id ?: -1) }
    val playable = state.playlist?.tracks.orEmpty().filter { it.trackId > 0 && !it.unresolved }
    val fullyCached = playable.isNotEmpty() && playable.all { it.trackId in state.cachedTrackIds }
    val currentId = player.current?.key
    val currentIndex = p?.tracks?.indexOfFirst { currentId != null && it.trackId == currentId } ?: -1
    val listState = rememberLazyListState()
    val reorder = rememberQueueReorderState()
    val shown = p?.tracks?.let { reorder.shown(it) }.orEmpty()
    val rowHeight = queueRowHeightPx()
    val reorderable = p != null && p.type != "smart" && p.tracks.size > 1
    val headerCount = 1 + if (state.playlistLoading) 1 else 0
    val pinned = rememberPinnedCurrent(listState, if (currentIndex >= 0) currentIndex + headerCount else -1)
    val currentItem = p?.tracks?.getOrNull(currentIndex)
    val scope = rememberCoroutineScope()
    Box(Modifier.fillMaxSize()) {
    LazyColumn(state = listState, contentPadding = contentPadding) {
        if (state.playlistLoading) item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
        if (p == null && !state.playlistLoading) item {
            EmptyState(
                if (state.offline) strings(R.string.offline_playlist_missing) else strings(R.string.playlists_screen_9),
                if (state.offline) strings(R.string.offline_library_empty_hint) else strings(R.string.playlists_screen_10),
            )
            TextButton(onClick = onRetry, modifier = Modifier.padding(horizontal = 16.dp)) { Text(strings(R.string.lyrics_screen_8)) }
        }
        if (p != null) {
            item {
                Column(Modifier.padding(16.dp)) {
                    Text(p.name, style = MaterialTheme.typography.headlineSmall)
                    if (p.description.isNotBlank()) Text(p.description, Modifier.padding(top = 8.dp))
                    Text(trackCount(p.trackCount), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Row(Modifier.fillMaxWidth().padding(top = 12.dp)) {
                        Button(onClick = { onPlay(p.id, 0) }, enabled = p.tracks.any { it.trackId > 0 && !it.unresolved }) {
                            Icon(Icons.Rounded.PlayArrow, null); Text(strings(R.string.playlists_screen_11))
                        }
                        if (!state.offline) {
                            if (cache?.running == true) {
                                IconButton(onClick = onCancelCache) { Icon(Icons.Rounded.Close, strings(R.string.playlist_cache_cancel)) }
                            } else {
                                IconButton(onClick = { onCache(p.id) }, enabled = playable.isNotEmpty()) {
                                    Icon(if (fullyCached) Icons.Rounded.OfflinePin else Icons.Rounded.Download,
                                        if (fullyCached) strings(R.string.playlist_cache_saved) else strings(R.string.playlist_cache_save))
                                }
                            }
                        }
                        if (p.editable && !state.offline) IconButton(onClick = onAdd, enabled = !busy) { Icon(Icons.AutoMirrored.Rounded.PlaylistAdd, strings(R.string.main_activity_9)) }
                        if (p.type != "generated" && !state.offline) IconButton(onClick = { onEdit(state.playlist ?: p) }, enabled = !busy) { Icon(Icons.Rounded.Edit, strings(R.string.playlists_screen_12)) }
                        if (!state.offline) IconButton(onClick = { deleting = true }, enabled = !busy) { Icon(Icons.Rounded.DeleteOutline, strings(R.string.playlists_screen_13)) }
                    }
                    if (cache?.running == true) {
                        Text(strings(R.string.playlist_cache_progress, cache.done, cache.total),
                            style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 8.dp))
                        LinearProgressIndicator(progress = { if (cache.total == 0) 0f else cache.done / cache.total.toFloat() },
                            modifier = Modifier.fillMaxWidth().padding(top = 4.dp))
                    } else if (fullyCached) {
                        Text(strings(R.string.playlist_cache_saved), style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 8.dp))
                    }
                }
            }
            if (p.tracks.isEmpty()) item {
                EmptyState(
                    if (state.offline) strings(R.string.offline_playlist_empty) else strings(R.string.playlists_screen_14),
                    if (state.offline) strings(R.string.offline_library_empty_hint) else strings(R.string.playlists_screen_15),
                )
            }
            itemsIndexed(shown, key = { _, t -> t.itemId }) { index, item ->
                var menu by remember { mutableStateOf(false) }
                val t = item.asTrack()
                val sourceIndex = if (reorder.dragging) reorder.order.getOrElse(index) { index } else index
                QueueTrackRow(
                    artworkUrl = if (t.ready) artworkUrl(t.artworkPath, 96) else null,
                    title = t.title ?: strings(R.string.playlists_screen_16),
                    subtitle = listOfNotNull(t.artist, if (!t.ready) strings(R.string.playlists_screen_17) else null).joinToString(" · "),
                    current = currentId != null && t.key == currentId,
                    reorderable = reorderable && !busy,
                    dragging = reorder.draggingIndex == index,
                    dragOffset = reorder.dragOffset,
                    trailing = if (p.editable && !state.offline) ({
                        IconButton(onClick = { menu = true }, enabled = !busy) { Icon(Icons.Rounded.MoreVert, strings(R.string.playlists_screen_18)) }
                        DropdownMenu(menu, onDismissRequest = { menu = false }) {
                            DropdownMenuItem(text = { Text(strings(R.string.playlists_screen_19)) }, enabled = sourceIndex > 0, onClick = { menu = false; onMove(p, sourceIndex, -1) })
                            DropdownMenuItem(text = { Text(strings(R.string.playlists_screen_20)) }, enabled = sourceIndex < p.tracks.lastIndex, onClick = { menu = false; onMove(p, sourceIndex, 1) })
                            DropdownMenuItem(text = { Text(strings(R.string.playlists_screen_21)) }, onClick = { menu = false; onRemove(p.id, item.itemId) })
                        }
                    }) else null,
                    // Server indexes only resolved tracks. Imported unresolved rows cannot shift playback.
                    onClick = { if (t.ready) onPlay(p.id, p.tracks.take(sourceIndex).count { it.trackId > 0 }) },
                    onDragStart = { reorder.begin(index, p.tracks.size) },
                    onDrag = { reorder.drag(it, rowHeight) },
                    onDragEnd = { reorder.end()?.let { (from, to) -> onReorder(p, from, to) } },
                )
            }
        }
    }
    if (currentItem != null) {
        val t = currentItem.asTrack()
        Box(Modifier.padding(top = contentPadding.calculateTopPadding())) {
            PinnedCurrentTrack(
                visible = pinned && !reorder.dragging,
                artworkUrl = if (t.ready) artworkUrl(t.artworkPath, 96) else null,
                title = t.title ?: strings(R.string.queue_now_playing),
                subtitle = t.artist,
                onClick = { scope.launch { listState.animateScrollToItem(currentIndex + headerCount) } },
            )
        }
    }
    }
    if (deleting && p != null) AlertDialog(onDismissRequest = { deleting = false }, title = { Text(strings(R.string.playlists_screen_22, p.name)) },
        text = { Text(strings(R.string.playlists_screen_23)) },
        confirmButton = { TextButton(onClick = { deleting = false; onDelete(p.id) }) { Text(strings(R.string.playlists_screen_24)) } },
        dismissButton = { TextButton(onClick = { deleting = false }) { Text(strings(R.string.account_activity_71)) } })
}

@Composable
internal fun PlaylistEditor(draft: PlaylistDraft, saving: Boolean, api: MusikApi, onNameChange: (String) -> Unit,
    onDescriptionChange: (String) -> Unit, onSmartChange: (Boolean) -> Unit, onRuleChange: (String) -> Unit,
    onDismiss: () -> Unit, onSave: () -> Unit) {
    val scope = rememberCoroutineScope()
    var previewCount by remember(draft.ruleJson) { mutableStateOf<Int?>(null) }
    var previewError by remember(draft.ruleJson) { mutableStateOf<String?>(null) }
    var previewing by remember { mutableStateOf(false) }
    AlertDialog(onDismissRequest = { if (!saving) onDismiss() },
        title = { Text(strings(if (draft.original == null) R.string.playlists_screen_25 else R.string.playlists_screen_26)) },
        text = { Column(Modifier.heightIn(max = 480.dp).verticalScroll(rememberScrollState())) {
            OutlinedTextField(draft.name, onNameChange, enabled = !saving,
                label = { Text(strings(R.string.playlists_screen_27)) }, singleLine = true)
            OutlinedTextField(draft.description, onDescriptionChange, enabled = !saving,
                label = { Text(strings(R.string.playlists_screen_28)) }, maxLines = 4, modifier = Modifier.padding(top = 8.dp))
            if (draft.original == null) Row(Modifier.fillMaxWidth().padding(vertical = 8.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                Text(strings(R.string.smart_playlist_title))
                Switch(checked = draft.smart, onCheckedChange = onSmartChange, enabled = !saving)
            }
            if (draft.smart) {
                Text(strings(R.string.smart_playlist_help), style = MaterialTheme.typography.bodySmall)
                SmartRuleEditor(draft.ruleJson, onRuleChange, !saving)
                TextButton(enabled = !saving && !previewing, onClick = {
                    previewing = true; previewError = null
                    scope.launch {
                        try { previewCount = api.previewSmartPlaylist(draft.ruleJson).count }
                        catch (e: CancellationException) { throw e }
                        catch (e: Exception) { previewError = e.userMessage(R.string.smart_playlist_preview_failed) }
                        finally { previewing = false }
                    }
                }) { Text(strings(R.string.smart_playlist_preview)) }
                previewCount?.let { Text(strings(R.string.smart_playlist_preview_count, it)) }
                previewError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
            draft.error?.let { Text(it, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(top = 8.dp)) }
            if (saving) LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 8.dp))
        } }, confirmButton = { TextButton(onClick = onSave, enabled = !saving && draft.name.isNotBlank()) { Text(strings(R.string.account_activity_58)) } },
        dismissButton = { TextButton(onClick = onDismiss, enabled = !saving) { Text(strings(R.string.account_activity_71)) } })
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AddToPlaylistSheet(playlists: List<Playlist>, busy: Boolean, onSelect: (Long) -> Unit, onCreate: () -> Unit, onDismiss: () -> Unit) {
    ModalBottomSheet(onDismissRequest = onDismiss) {
        LazyColumn(Modifier.fillMaxWidth(), contentPadding = PaddingValues(bottom = 24.dp)) {
            item { SectionTitle(strings(R.string.playlists_screen_29)) }
            if (playlists.none { it.editable }) item { EmptyState(strings(R.string.playlists_screen_30), strings(R.string.playlists_screen_31)) }
            items(playlists.filter { it.editable }, key = { it.id }) { p ->
                ListItem(headlineContent = { Text(p.name) }, supportingContent = { Text(trackCount(p.trackCount)) },
                    trailingContent = { TextButton(onClick = { onSelect(p.id) }, enabled = !busy) { Text(strings(R.string.playlists_screen_32)) } })
            }
            item { TextButton(onClick = onCreate, enabled = !busy, modifier = Modifier.padding(horizontal = 16.dp)) { Text(strings(R.string.playlists_screen_33)) } }
        }
    }
}
