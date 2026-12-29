package ru.rainedev.sirinmusic.data

import kotlinx.serialization.Serializable

@Serializable
data class CachedCollection(
    val key: String = "",
    val title: String = "",
    val tracks: List<Track> = emptyList(),
)

@Serializable
data class LaterTrack(
    @kotlinx.serialization.SerialName("track_id") val trackId: Long = 0,
    val artist: String? = null,
    val title: String? = null,
    val duration: Double? = null,
) {
    fun asTrack() = Track(id = trackId, artist = artist, title = title, duration = duration, ready = trackId > 0)
}

@Serializable
data class LaterReply(val tracks: List<LaterTrack> = emptyList(), val count: Int = 0)

fun tracksFromRadio(start: RadioStart): List<Track> =
    if (start.fixed && start.tracks.isNotEmpty()) start.tracks.filter { it.ready && it.key > 0 }
    else (listOfNotNull(start.current) + start.queue + start.tracks)
        .filter { it.ready && it.key > 0 }
        .distinctBy { it.key }

internal fun availableCollections(collections: List<CachedCollection>, cached: Set<Long>): Set<String> =
    collections.filter { collection -> collection.tracks.any { it.ready && it.key in cached } }
        .mapTo(mutableSetOf()) { it.key }

fun collectionFileName(key: String) = "collection-${key.replace(Regex("[^A-Za-z0-9._-]"), "_")}.json"
