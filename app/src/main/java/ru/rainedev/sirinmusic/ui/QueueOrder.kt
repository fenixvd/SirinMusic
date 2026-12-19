package ru.rainedev.sirinmusic.ui

/** Move one item and keep the rest in order. Invalid indexes leave the list unchanged. */
fun <T> moveItem(items: List<T>, from: Int, to: Int): List<T> {
    if (from == to || from !in items.indices || to !in items.indices) return items
    val next = items.toMutableList()
    next.add(to, next.removeAt(from))
    return next
}

/**
 * Pin the current track at the top only after it has scrolled off above the viewport.
 * firstVisibleIndex and currentIndex are LazyColumn indexes, including headers.
 */
fun shouldPinCurrentTrack(currentIndex: Int, firstVisibleIndex: Int, currentVisible: Boolean): Boolean =
    currentIndex >= 0 && !currentVisible && firstVisibleIndex > currentIndex

fun currentTrackIndex(trackIds: List<Long>, currentId: Long?): Int {
    if (currentId == null || currentId <= 0) return -1
    return trackIds.indexOfFirst { it == currentId }
}
