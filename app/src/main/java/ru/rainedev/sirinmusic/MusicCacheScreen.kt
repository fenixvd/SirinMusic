package ru.rainedev.sirinmusic

import android.net.Uri
import android.text.format.Formatter
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import ru.rainedev.sirinmusic.data.Track
import ru.rainedev.sirinmusic.playback.AudioCache

private data class CachedSong(val entry: AudioCache.Entry, val title: String, val artist: String?)

private suspend fun SirinApp.cachedSongs() = withContext(Dispatchers.IO) {
    val entries = audioCache.entries()
    if (entries.isEmpty()) return@withContext emptyList<CachedSong>()
    val keys = entries.mapTo(hashSetOf()) { it.key }
    val tracks = mutableMapOf<String, Track>()
    val connection = settings.snapshot()
    fun index(track: Track) {
        val key = try { api.url(track.streamPath, connection) } catch (_: IllegalArgumentException) { return }
        if (key in keys && !track.title.isNullOrBlank()) tracks[key] = track
    }
    with(libraryStore) {
        lastPlayback()?.let { it.current?.let(::index); it.queue.forEach(::index) }
        savedCollections().forEach { it.tracks.forEach(::index) }
        savedPlaylists().forEach { it.tracks.forEach { row -> index(row.asTrack()) } }
        favorites()?.tracks?.forEach { index(it.asTrack()) }
        catalog()?.tracks?.forEach(::index)
    }
    entries.mapIndexed { i, entry ->
        val track = tracks[entry.key]
        val id = Uri.parse(entry.key).lastPathSegment?.toLongOrNull() ?: (i + 1).toLong()
        CachedSong(entry, track?.title ?: strings(R.string.music_cache_unknown, id), track?.artist)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun MusicCacheScreen(app: SirinApp, onBack: () -> Unit) {
    var songs by remember { mutableStateOf(emptyList<CachedSong>()) }
    var query by rememberSaveable { mutableStateOf("") }
    var selected by remember { mutableStateOf(emptySet<String>()) }
    var confirm by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    val snack = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    fun size(bytes: Long) = Formatter.formatShortFileSize(app, bytes)
    suspend fun refresh(remove: Set<String> = emptySet()) {
        busy = true
        failed = false
        try {
            if (remove.isNotEmpty()) {
                val count = app.audioCache.remove(remove)
                selected = emptySet()
                scope.launch { snack.showSnackbar(strings(R.string.music_cache_removed, count, remove.size)) }
            }
            songs = app.cachedSongs()
            selected = selected.intersect(songs.filter { it.entry.removable }.map { it.entry.key }.toSet())
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            failed = true
        } finally {
            busy = false
        }
    }
    LaunchedEffect(Unit) { refresh() }
    val visible = remember(songs, query) {
        songs.filter { it.title.contains(query.trim(), true) || it.artist.orEmpty().contains(query.trim(), true) }
    }
    val selection = strings(R.string.music_cache_selection, selected.size,
        size(songs.sumOf { if (it.entry.key in selected) it.entry.bytes else 0L }))
    fun back() { if (selected.isNotEmpty()) selected = emptySet() else onBack() }
    BackHandler { back() }
    Scaffold(
        topBar = {
            TopAppBar(title = { Text(strings(R.string.music_cache_title)) }, navigationIcon = {
                IconButton(onClick = ::back) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, strings(R.string.about_activity_2)) }
            }, actions = {
                IconButton(enabled = !busy, onClick = { scope.launch { refresh() } }) {
                    Icon(Icons.Rounded.Refresh, strings(R.string.music_cache_refresh))
                }
            })
        },
        snackbarHost = { SnackbarHost(snack) },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding).imePadding(), horizontalAlignment = Alignment.CenterHorizontally) {
            Column(Modifier.widthIn(max = 720.dp).fillMaxHeight()) {
                Text(strings(R.string.music_cache_total, songs.size, size(songs.sumOf { it.entry.bytes })),
                    Modifier.padding(horizontal = 20.dp), style = MaterialTheme.typography.titleMedium)
                OutlinedTextField(query, { query = it }, singleLine = true,
                    leadingIcon = { Icon(Icons.Rounded.Search, null) },
                    placeholder = { Text(strings(R.string.music_cache_search)) },
                    modifier = Modifier.fillMaxWidth().padding(16.dp))
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                if (failed) Text(strings(R.string.music_cache_error), Modifier.padding(16.dp), color = MaterialTheme.colorScheme.error)
                if (!busy && !failed && visible.isEmpty()) {
                    Text(strings(if (songs.isEmpty()) R.string.music_cache_empty else R.string.music_cache_no_matches),
                        Modifier.padding(20.dp))
                }
                LazyColumn(Modifier.weight(1f).fillMaxWidth()) {
                    items(visible, key = { it.entry.key }) { song ->
                        val entry = song.entry
                        val checked = entry.key in selected
                        val status = when {
                            entry.playing -> R.string.music_cache_playing
                            entry.downloading -> R.string.music_cache_downloading
                            !entry.complete -> R.string.music_cache_partial
                            entry.pinned -> R.string.music_cache_pinned
                            else -> R.string.music_cache_complete
                        }
                        ListItem(
                            modifier = Modifier.toggleable(checked, enabled = !busy && entry.removable, role = Role.Checkbox) {
                                selected = if (it) selected + entry.key else selected - entry.key
                            },
                            leadingContent = { Checkbox(checked, null, enabled = !busy && entry.removable) },
                            headlineContent = { Text(song.title, maxLines = 2, overflow = TextOverflow.Ellipsis) },
                            supportingContent = {
                                Text(listOfNotNull(song.artist, strings(status)).joinToString(" · "),
                                    maxLines = 2, overflow = TextOverflow.Ellipsis)
                            },
                            trailingContent = { Text(size(entry.bytes)) },
                        )
                    }
                }
                if (selected.isNotEmpty()) {
                    HorizontalDivider()
                    Row(Modifier.fillMaxWidth().padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(selection, Modifier.weight(1f))
                        Button(onClick = { confirm = true }, enabled = !busy,
                            colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)) {
                            Text(strings(R.string.music_cache_delete))
                        }
                    }
                }
            }
        }
    }
    if (confirm) AlertDialog(
        onDismissRequest = { confirm = false },
        title = { Text(strings(R.string.music_cache_confirm)) },
        text = { Text("$selection\n\n${strings(R.string.music_cache_explanation)}") },
        dismissButton = { TextButton(onClick = { confirm = false }) { Text(strings(R.string.settings_caching_unlimited_cancel)) } },
        confirmButton = {
            TextButton(onClick = {
                confirm = false
                val keys = selected
                scope.launch { refresh(keys) }
            }) { Text(strings(R.string.music_cache_delete), color = MaterialTheme.colorScheme.error) }
        },
    )
}
