package ru.rainedev.sirinmusic.playback

import ru.rainedev.sirinmusic.data.Track

/** Клиентская очередь без сервера: skip/previous/jump и поиск следующего закешированного трека. */
object OfflineQueueEngine {
    fun currentIndex(queue: List<Track>, current: Track?): Int =
        queue.indexOfFirst { it.key == current?.key }.takeIf { it >= 0 } ?: 0

    fun nextIndex(queue: List<Track>, current: Track?, repeatAll: Boolean): Int? {
        if (queue.isEmpty()) return null
        val index = currentIndex(queue, current)
        return when {
            index < queue.lastIndex -> index + 1
            repeatAll && queue.size > 1 -> 0
            else -> null
        }
    }

    fun previousIndex(queue: List<Track>, current: Track?, repeatAll: Boolean): Int? {
        if (queue.isEmpty()) return null
        val index = currentIndex(queue, current)
        return when {
            index > 0 -> index - 1
            repeatAll && queue.size > 1 -> queue.lastIndex
            else -> 0
        }
    }

    fun nextPlayable(
        queue: List<Track>,
        startIndex: Int,
        playable: (Track) -> Boolean,
        wrap: Boolean = false,
    ): Track? {
        if (queue.isEmpty() || startIndex !in queue.indices && !wrap) return null
        val order = if (wrap) (startIndex until queue.size) + (0 until startIndex) else startIndex until queue.size
        return order.map { queue[it] }.firstOrNull { it.ready && it.key > 0 && playable(it) }
    }
}
