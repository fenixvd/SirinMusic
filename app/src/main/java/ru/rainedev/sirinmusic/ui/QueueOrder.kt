package ru.rainedev.sirinmusic.ui

/** Move one item and keep the rest in order. Invalid indexes leave the list unchanged. */
fun <T> moveItem(items: List<T>, from: Int, to: Int): List<T> {
    if (from == to || from !in items.indices || to !in items.indices) return items
    val next = items.toMutableList()
    next.add(to, next.removeAt(from))
    return next
}

/**
 * Pin the current track as soon as it starts leaving above the viewport.
 * firstVisibleIndex and currentIndex are LazyColumn indexes, including headers.
 */
fun shouldPinCurrentTrack(currentIndex: Int, firstVisibleIndex: Int, currentVisible: Boolean): Boolean =
    currentIndex >= 0 && !currentVisible && firstVisibleIndex >= currentIndex

fun currentTrackIndex(trackIds: List<Long>, currentId: Long?): Int {
    if (currentId == null || currentId <= 0) return -1
    return trackIds.indexOfFirst { it == currentId }
}

/** 0 = title under the cover, 1 = title has become the pinned current-track bar. */
fun nowPlayingTitleCollapseProgress(headerVisible: Boolean, titleTopPx: Float, collapseStartPx: Float): Float {
    if (!headerVisible) return 1f
    if (!titleTopPx.isFinite() || collapseStartPx <= 0f) return 0f
    return ((collapseStartPx - titleTopPx) / collapseStartPx).coerceIn(0f, 1f)
}

fun morphStage(progress: Float, start: Float, end: Float): Float {
    if (!progress.isFinite()) return 0f
    if (end <= start) return if (progress >= end) 1f else 0f
    return ((progress - start) / (end - start)).coerceIn(0f, 1f)
}

fun smoothstep(value: Float): Float {
    val x = value.coerceIn(0f, 1f)
    return x * x * (3f - 2f * x)
}
