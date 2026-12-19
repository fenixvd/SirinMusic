package ru.rainedev.sirinmusic.ui

import android.os.SystemClock
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.DragHandle
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import ru.rainedev.sirinmusic.R
import ru.rainedev.sirinmusic.strings

internal val QueueRowHeight = 68.dp

@Composable
fun QueueTrackRow(
    artworkUrl: String?,
    title: String,
    subtitle: String?,
    current: Boolean,
    reorderable: Boolean,
    dragging: Boolean,
    dragOffset: Float,
    onClick: () -> Unit,
    onDragStart: () -> Unit,
    onDrag: (Float) -> Unit,
    onDragEnd: () -> Unit,
    subtitleMaxLines: Int = 1,
    trailing: @Composable (() -> Unit)? = null,
) {
    val handle: @Composable (() -> Unit)? = if (!reorderable) null else ({
        Icon(
            Icons.Rounded.DragHandle,
            strings(R.string.queue_reorder),
            Modifier.size(24.dp),
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    })
    val rowTrailing: @Composable (() -> Unit)? = when {
        handle != null && trailing != null -> ({
            Row(verticalAlignment = Alignment.CenterVertically) {
                handle()
                trailing()
            }
        })
        else -> handle ?: trailing
    }
    var lastDragAt by remember { mutableLongStateOf(0L) }
    val dragStart = rememberUpdatedState(onDragStart)
    val dragMove = rememberUpdatedState(onDrag)
    val dragEnd = rememberUpdatedState(onDragEnd)
    val click = rememberUpdatedState(onClick)
    fun markDrag() {
        lastDragAt = SystemClock.uptimeMillis()
    }
    Box(
        Modifier
            .fillMaxWidth()
            .zIndex(if (dragging) 1f else 0f)
            .graphicsLayer { translationY = if (dragging) dragOffset else 0f }
            .then(
                if (!reorderable) Modifier else Modifier.pointerInput(reorderable) {
                    detectDragGesturesAfterLongPress(
                        onDragStart = {
                            markDrag()
                            dragStart.value()
                        },
                        onDrag = { change, amount ->
                            change.consume()
                            markDrag()
                            dragMove.value(amount.y)
                        },
                        onDragEnd = {
                            markDrag()
                            dragEnd.value()
                        },
                        onDragCancel = {
                            markDrag()
                            dragEnd.value()
                        },
                    )
                }
            ),
    ) {
        RowCard(
            artworkUrl = artworkUrl,
            title = title,
            subtitle = subtitle,
            subtitleMaxLines = subtitleMaxLines,
            selected = current,
            trailing = rowTrailing,
            onClick = {
                if (SystemClock.uptimeMillis() - lastDragAt > 400) click.value()
            },
        )
    }
}

@Composable
fun PinnedCurrentTrack(
    visible: Boolean,
    artworkUrl: String?,
    title: String,
    subtitle: String?,
    onClick: () -> Unit,
) {
    if (!visible) return
    Surface(tonalElevation = 3.dp, shadowElevation = 4.dp, modifier = Modifier.fillMaxWidth()) {
        RowCard(
            artworkUrl = artworkUrl,
            title = title,
            subtitle = subtitle,
            selected = true,
            onClick = onClick,
        )
    }
}

@Composable
fun rememberPinnedCurrent(listState: LazyListState, currentLazyIndex: Int): Boolean {
    val item = listState.layoutInfo.visibleItemsInfo.firstOrNull { it.index == currentLazyIndex }
    val fullyVisible = item != null && item.offset >= 0
    return shouldPinCurrentTrack(currentLazyIndex, listState.firstVisibleItemIndex, fullyVisible)
}

class QueueReorderState {
    var fromIndex by mutableIntStateOf(-1)
        private set
    var draggingIndex by mutableIntStateOf(-1)
        private set
    var dragOffset by mutableFloatStateOf(0f)
        private set
    var order by mutableStateOf<List<Int>>(emptyList())
        private set

    val dragging: Boolean get() = draggingIndex >= 0

    fun begin(index: Int, size: Int) {
        fromIndex = index
        draggingIndex = index
        dragOffset = 0f
        order = List(size) { it }
    }

    fun drag(delta: Float, rowHeightPx: Float) {
        if (draggingIndex < 0 || rowHeightPx <= 0f || order.isEmpty()) return
        dragOffset += delta
        val shift = (dragOffset / rowHeightPx).toInt()
        if (shift == 0) return
        val target = (draggingIndex + shift).coerceIn(0, order.lastIndex)
        if (target == draggingIndex) {
            dragOffset = dragOffset.coerceIn(-rowHeightPx, rowHeightPx)
            return
        }
        order = moveItem(order, draggingIndex, target)
        dragOffset -= (target - draggingIndex) * rowHeightPx
        draggingIndex = target
    }

    fun end(): Pair<Int, Int>? {
        val from = fromIndex
        val to = draggingIndex
        fromIndex = -1
        draggingIndex = -1
        dragOffset = 0f
        order = emptyList()
        return if (from >= 0 && to >= 0 && from != to) from to to else null
    }

    fun <T> shown(items: List<T>): List<T> =
        if (!dragging || order.size != items.size) items else order.map { items[it] }
}

@Composable
fun rememberQueueReorderState(): QueueReorderState = remember { QueueReorderState() }

@Composable
fun queueRowHeightPx(): Float = with(LocalDensity.current) { QueueRowHeight.toPx() }
