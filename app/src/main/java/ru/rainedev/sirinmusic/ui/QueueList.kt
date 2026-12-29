package ru.rainedev.sirinmusic.ui

import android.os.SystemClock
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.DragHandle
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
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
import androidx.compose.ui.graphics.lerp as lerpColor
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.lerp as lerpText
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.lerp as lerpDp
import androidx.compose.ui.util.lerp as lerpFloat
import androidx.compose.ui.zIndex
import kotlin.math.max
import kotlin.math.roundToInt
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
    val pinned by remember(listState, currentLazyIndex) {
        derivedStateOf {
            val item = listState.layoutInfo.visibleItemsInfo.firstOrNull { it.index == currentLazyIndex }
            shouldPinCurrentTrack(currentLazyIndex, listState.firstVisibleItemIndex, item != null && item.offset >= 0)
        }
    }
    return pinned
}

@Composable
fun MorphingNowPlayingTitle(
    progress: Float,
    titleTopPx: Float,
    artworkUrl: String?,
    title: String,
    subtitle: String?,
    onClick: () -> Unit,
) {
    if (progress <= 0.001f) return
    val stuck = progress >= 0.999f
    val y = if (stuck || !titleTopPx.isFinite()) 0 else titleTopPx.coerceAtLeast(0f).roundToInt()
    val slide = smoothstep(progress)
    val art = smoothstep(morphStage(progress, 0.16f, 1f))
    val bar = smoothstep(morphStage(progress, 0.28f, 0.94f))
    val artworkSize = lerpDp(0.dp, 52.dp, art)
    val horizontal = lerpDp(24.dp, 16.dp, slide)
    val titlePadTop = lerpDp(20.dp, 0.dp, slide)
    val titleStyle = lerpText(MaterialTheme.typography.headlineSmall, MaterialTheme.typography.bodyLarge, slide)
    val subtitleStyle = lerpText(MaterialTheme.typography.bodyMedium, MaterialTheme.typography.bodySmall, slide)
    val background = MaterialTheme.colorScheme.primaryContainer.copy(alpha = bar)
    val titleColor = lerpColor(
        MaterialTheme.colorScheme.onSurface,
        MaterialTheme.colorScheme.onPrimaryContainer,
        morphStage(progress, 0.5f, 1f),
    )
    val textAlign = if (slide > 0.55f) TextAlign.Start else TextAlign.Center
    val density = LocalDensity.current
    val gapPx = with(density) { lerpDp(0.dp, 12.dp, art).roundToPx() }
    Surface(
        onClick = onClick,
        enabled = stuck,
        color = background,
        tonalElevation = if (stuck) 3.dp else 0.dp,
        shadowElevation = if (stuck) 4.dp else 0.dp,
        modifier = Modifier
            .fillMaxWidth()
            .offset { IntOffset(0, y) }
            .zIndex(2f),
    ) {
        Layout(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = horizontal, vertical = lerpDp(0.dp, 8.dp, bar)),
            content = {
                Box(
                    Modifier
                        .width(artworkSize)
                        .graphicsLayer {
                            alpha = art
                            scaleX = lerpFloat(0.72f, 1f, art)
                            scaleY = lerpFloat(0.72f, 1f, art)
                        },
                    contentAlignment = Alignment.CenterStart,
                ) {
                    if (artworkSize > 1.dp) Artwork(artworkUrl, artworkSize)
                }
                Column(
                    Modifier
                        .wrapContentWidth()
                        .padding(top = titlePadTop),
                    horizontalAlignment = if (slide > 0.55f) Alignment.Start else Alignment.CenterHorizontally,
                ) {
                    Text(
                        title,
                        style = titleStyle,
                        color = titleColor,
                        textAlign = textAlign,
                        maxLines = if (stuck) 1 else 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (!subtitle.isNullOrBlank()) {
                        Text(
                            subtitle,
                            style = subtitleStyle,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = textAlign,
                            maxLines = if (stuck) 1 else 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            },
        ) { measurables, constraints ->
            val artPlaceable = measurables[0].measure(
                Constraints(
                    minWidth = 0,
                    maxWidth = constraints.maxWidth,
                    minHeight = 0,
                    maxHeight = constraints.maxHeight,
                ),
            )
            val reserved = ((artPlaceable.width + gapPx) * slide).roundToInt()
            val textMax = (constraints.maxWidth - reserved).coerceAtLeast(0)
            val wrapWidth = measurables[1]
                .maxIntrinsicWidth(constraints.maxHeight)
                .coerceAtMost(textMax)
                .coerceAtLeast(0)
            val textPlaceable = measurables[1].measure(
                Constraints(
                    minWidth = 0,
                    maxWidth = wrapWidth,
                    minHeight = 0,
                    maxHeight = constraints.maxHeight,
                ),
            )
            val height = max(artPlaceable.height, textPlaceable.height)
            val centerX = ((constraints.maxWidth - textPlaceable.width) / 2).coerceAtLeast(0)
            val textX = lerpFloat(centerX.toFloat(), (artPlaceable.width + gapPx).toFloat(), slide)
                .roundToInt()
                .coerceIn(0, (constraints.maxWidth - textPlaceable.width).coerceAtLeast(0))
            val textY = ((height - textPlaceable.height) / 2).coerceAtLeast(0)
            val artY = ((height - artPlaceable.height) / 2).coerceAtLeast(0)
            layout(constraints.maxWidth, height) {
                artPlaceable.placeRelative(0, artY)
                textPlaceable.placeRelative(textX, textY)
            }
        }
    }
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
