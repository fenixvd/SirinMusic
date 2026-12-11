package ru.rainedev.sirinmusic.ui

import ru.rainedev.sirinmusic.R
import ru.rainedev.sirinmusic.strings
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Repeat
import androidx.compose.material.icons.rounded.RepeatOne
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material.icons.rounded.ThumbDown
import androidx.compose.material.icons.rounded.ThumbUp
import androidx.compose.material3.TextButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import ru.rainedev.sirinmusic.playback.PlayerUi

@Composable
fun NowPlayingScreen(
    ui: PlayerUi,
    artworkUrl: (String?, Int) -> String?,
    onToggle: () -> Unit,
    onSkip: () -> Unit,
    onDislike: () -> Unit,
    onFavorite: () -> Unit,
    onSeek: (Double) -> Unit,
    onJump: (Long, Int) -> Unit,
    contentPadding: PaddingValues,
    onLike: () -> Unit,
    onLyrics: () -> Unit,
    onAddToPlaylist: () -> Unit,
    onRadioFromTrack: () -> Unit,
    onToggleRepeat: () -> Unit,
    favoriteBusy: Boolean,
    onPrevious: () -> Unit,
) {
    val track = ui.current
    val seekKey = ui.sessionId to track
    val activeSeekKey by rememberUpdatedState(seekKey)
    val canSeek by rememberUpdatedState(track != null && !ui.busy && ui.durationSec > 0)
    var seekPosition by remember(seekKey) { mutableStateOf<Float?>(null) }
    val seekInteractions = remember(seekKey) { MutableInteractionSource() }
    LaunchedEffect(canSeek) { if (!canSeek) seekPosition = null }
    LaunchedEffect(seekInteractions) {
        seekInteractions.interactions.collect { interaction ->
            if (interaction is DragInteraction.Cancel) seekPosition = null
        }
    }
    val information: @Composable () -> Unit = {
        Column(
            Modifier.fillMaxWidth().padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            BoxWithConstraints {
                SwipeableArtwork(
                    url = artworkUrl(track?.artworkPath, 640),
                    size = maxWidth.coerceAtMost(320.dp),
                    trackKey = track?.key,
                    enabled = track != null && !ui.busy,
                    onNext = onSkip,
                    onPrevious = onPrevious,
                )
            }

            Text(
                track?.title ?: strings(R.string.lyrics_screen_2),
                style = MaterialTheme.typography.headlineSmall,
                textAlign = TextAlign.Center,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = 20.dp),
            )
            Text(
                listOfNotNull(track?.artist, track?.album).joinToString(" · "),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            trackWhyLabel(track)?.let { reason ->
                Text(reason, style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.padding(top = 8.dp))
            }

        }
    }
    // Measured outside the scrolling content, so metadata cannot displace playback actions.
    val controls: @Composable () -> Unit = {
        Column(Modifier.fillMaxWidth().padding(top = 4.dp)) {
            // Мягкая граница: линия с затуханием к краям вместо жёсткой черты.
            val edge = MaterialTheme.colorScheme.outline
            Box(
                Modifier.fillMaxWidth().padding(bottom = 8.dp).height(1.dp)
                    .background(Brush.horizontalGradient(listOf(Color.Transparent, edge, edge, Color.Transparent)))
            )
            Column(
                Modifier.fillMaxWidth().padding(start = 24.dp, end = 24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Slider(
                value = (seekPosition ?: ui.positionSec.toFloat()).coerceIn(0f, ui.durationSec.toFloat().coerceAtLeast(1f)),
                enabled = canSeek,
                interactionSource = seekInteractions,
                onValueChange = { seekPosition = it },
                onValueChangeFinished = {
                    val position = seekPosition
                    seekPosition = null
                    if (position != null && activeSeekKey == seekKey && canSeek) onSeek(position.toDouble())
                },
                valueRange = 0f..(if (ui.durationSec > 0) ui.durationSec.toFloat() else 1f),
            )
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(formatTime(seekPosition?.toDouble() ?: ui.positionSec), style = MaterialTheme.typography.bodySmall)
                Text(formatTime(ui.durationSec), style = MaterialTheme.typography.bodySmall)
            }

            Box(Modifier.fillMaxWidth().height(8.dp), contentAlignment = Alignment.Center) {
                if (ui.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            }
            Row(verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                IconButton(onClick = onPrevious, enabled = track != null && !ui.busy) { Icon(Icons.Rounded.SkipPrevious, strings(R.string.now_playing_screen_2)) }
                FilledIconButton(onClick = onToggle, enabled = track != null && (!ui.busy || ui.isPlaying), modifier = Modifier.size(72.dp)) {
                    Icon(if (ui.isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                        contentDescription = if (ui.isPlaying) strings(R.string.mini_player_1) else strings(R.string.mini_player_2))
                }
                IconButton(onClick = onSkip, enabled = track != null && !ui.busy) { Icon(Icons.Rounded.SkipNext, strings(R.string.mini_player_3)) }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                val pending = track?.key in ui.ratingPending
                IconButton(onClick = onLike, enabled = track != null && !pending && ui.ratings[track.key] != "like") {
                    Icon(Icons.Rounded.ThumbUp, strings(R.string.playback_service_2), tint = if (ui.ratings[track?.key] == "like") MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
                }
                IconButton(onClick = onDislike, enabled = track != null && !pending && ui.ratings[track.key] != "dislike") {
                    Icon(Icons.Rounded.ThumbDown, strings(R.string.now_playing_screen_3), tint = if (ui.ratings[track?.key] == "dislike") MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
                }
                FavoriteButton(track != null && track.key in ui.favorites, track != null && !favoriteBusy, onFavorite)
                IconButton(onClick = onToggleRepeat, enabled = track != null) {
                    Icon(if (ui.repeatOne) Icons.Rounded.RepeatOne else Icons.Rounded.Repeat,
                        when { ui.repeatOne -> strings(R.string.repeat_one); ui.repeatAll -> strings(R.string.repeat_all); else -> strings(R.string.now_playing_screen_8) },
                        tint = if (ui.repeatOne || ui.repeatAll) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            Row {
                TextButton(onClick = onLyrics, enabled = track != null) { Text(strings(R.string.main_activity_7)) }
                TextButton(onClick = onAddToPlaylist, enabled = track != null) { Text(strings(R.string.now_playing_screen_4)) }
                // Радио от трека имеет смысл только вне радио: в radio-сессии кнопки нет.
                if (ui.fixed && track != null) {
                    TextButton(onClick = onRadioFromTrack) { Text(strings(R.string.now_playing_screen_9)) }
                }
            }
            }
        }
    }

    val queue: androidx.compose.foundation.lazy.LazyListScope.() -> Unit = {
        if (ui.queue.isNotEmpty()) {
            // Тонкая полоса отделяет зону плеера от списка очереди.
            item { HorizontalDivider(Modifier.padding(horizontal = 24.dp, vertical = 8.dp)) }
            item { SectionTitle(if (ui.fixed) strings(R.string.now_playing_screen_5) else strings(R.string.now_playing_screen_6)) }
            itemsIndexed(ui.queue, key = { index, t -> "$index:${t.key}" }) { index, t ->
                RowCard(
                    artworkUrl = artworkUrl(t.artworkPath, 96),
                    title = t.title ?: "—",
                    subtitle = listOfNotNull(t.artist, trackWhyLabel(t)).joinToString(" · "),
                    subtitleMaxLines = Int.MAX_VALUE,
                    onClick = { onJump(t.key, t.position ?: index) },
                )
            }
        }
        if (ui.queue.isEmpty()) item { Text(strings(R.string.now_playing_screen_7), Modifier.padding(24.dp)) }
    }
    BoxWithConstraints(Modifier.fillMaxSize().padding(contentPadding)) {
        if (maxWidth >= 840.dp) {
            Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(24.dp)) {
                Column(Modifier.weight(1f).fillMaxHeight()) {
                    LazyColumn(Modifier.weight(1f).fillMaxWidth()) {
                        item { information() }
                    }
                    controls()
                }
                LazyColumn(Modifier.weight(1f).fillMaxHeight(), contentPadding = PaddingValues(vertical = 24.dp), content = queue)
            }
        } else {
            Column(Modifier.fillMaxSize()) {
                LazyColumn(Modifier.weight(1f).fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                    item { information() }
                    queue()
                }
                controls()
            }
        }
    }
}
