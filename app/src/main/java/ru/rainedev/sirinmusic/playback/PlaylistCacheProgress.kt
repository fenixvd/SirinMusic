package ru.rainedev.sirinmusic.playback

data class CollectionCacheProgress(
    val key: String,
    val done: Int,
    val total: Int,
    val running: Boolean = true,
) {
    val complete: Boolean get() = !running && total > 0 && done >= total
}

fun playlistCacheKey(id: Long) = "playlist:$id"
fun mixCacheKey(kind: String) = "mix:$kind"
const val QUEUE_CACHE_KEY = "queue"
