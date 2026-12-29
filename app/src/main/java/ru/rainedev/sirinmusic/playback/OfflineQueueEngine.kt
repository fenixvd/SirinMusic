package ru.rainedev.sirinmusic.playback

import ru.rainedev.sirinmusic.data.Track

/** Клиентская очередь без сервера: skip/previous/jump и поиск следующего закешированного трека. */
object OfflineQueueEngine {
    // Радио передаёт только будущие треки. В фиксированном списке важен
    // конкретный экземпляр трека, а не первое совпадение ID.
    fun currentIndex(queue: List<Track>, current: Track?, hint: Int = -1): Int {
        if (current == null) return -1
        if (queue.getOrNull(hint)?.key == current.key) return hint
        val exact = queue.indexOfFirst { it === current }
        return if (exact >= 0) exact else queue.indexOfFirst { it.key == current.key }
    }

    fun nextIndex(queue: List<Track>, current: Track?, repeatAll: Boolean, hint: Int = -1): Int? {
        if (queue.isEmpty()) return null
        val index = currentIndex(queue, current, hint)
        return when {
            index < queue.lastIndex -> index + 1
            repeatAll -> 0
            else -> null
        }
    }

    fun previousIndex(queue: List<Track>, current: Track?, repeatAll: Boolean, hint: Int = -1): Int? {
        if (queue.isEmpty()) return null
        val index = currentIndex(queue, current, hint)
        if (index < 0) return null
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
    ): Track? = nextPlayableIndex(queue, startIndex, playable, wrap)?.let(queue::get)

    fun previousPlayableIndex(queue: List<Track>, startIndex: Int, playable: (Track) -> Boolean, wrap: Boolean): Int? {
        if (startIndex !in queue.indices) return null
        for (offset in queue.indices) {
            if (!wrap && offset > startIndex) break
            val index = (startIndex - offset + queue.size) % queue.size
            val track = queue[index]
            if (track.ready && track.key > 0 && playable(track)) return index
        }
        return null
    }

    fun selectedIndex(queue: List<Track>, index: Int, trackId: Long?): Int? {
        if (trackId == null) return index.takeIf { it in queue.indices }
        if (queue.getOrNull(index)?.key == trackId) return index
        return queue.indexOfFirst { it.key == trackId }.takeIf { it >= 0 }
    }

    fun nextPlayableIndex(queue: List<Track>, startIndex: Int, playable: (Track) -> Boolean, wrap: Boolean): Int? {
        if (startIndex !in queue.indices) return null
        for (offset in queue.indices) {
            val index = (startIndex + offset) % queue.size
            if (!wrap && index < startIndex) break
            val track = queue[index]
            if (track.ready && track.key > 0 && playable(track)) return index
        }
        return null
    }
}
