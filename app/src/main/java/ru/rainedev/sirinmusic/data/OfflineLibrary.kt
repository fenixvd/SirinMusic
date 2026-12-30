package ru.rainedev.sirinmusic.data

/** Без сети библиотека — это только треки, которые целиком лежат в кеше устройства. */
fun tracksOnDevice(tracks: List<Track>, cachedIds: Set<Long>, offline: Boolean): List<Track> =
    if (!offline) tracks else tracks.filter { it.key in cachedIds }

fun artistsOnDevice(tracks: List<Track>): List<ArtistRow> =
    tracks.filter { !it.artist.isNullOrBlank() }
        .groupBy { it.artist!! }
        .map { (artist, items) ->
            val cover = items.firstOrNull { it.ready } ?: items.first()
            ArtistRow(artist = artist, tracks = items.size, coverTrackId = cover.key, artwork = cover.artwork)
        }
        .sortedBy { it.artist.lowercase() }

fun albumsOnDevice(tracks: List<Track>): List<AlbumRow> =
    tracks.filter { !it.album.isNullOrBlank() && !it.artist.isNullOrBlank() }
        .groupBy { it.artist!! to it.album!! }
        .map { (key, items) ->
            val cover = items.first()
            AlbumRow(artist = key.first, album = key.second, tracks = items.size, coverTrackId = cover.key, artwork = cover.artwork)
        }
        .sortedWith(compareBy({ it.artist.lowercase() }, { it.album.lowercase() }))

fun mixTracksOnDevice(tracks: List<Track>, cachedIds: Set<Long>, offline: Boolean): List<Track> =
    tracksOnDevice(tracks.filter { it.ready && it.key > 0 }, cachedIds, offline)

fun playlistOnDevice(playlist: Playlist, cachedIds: Set<Long>, offline: Boolean): Playlist {
    if (!offline) return playlist
    val tracks = playlist.tracks.filter { it.trackId in cachedIds && !it.unresolved && it.trackId > 0 }
    return playlist.copy(tracks = tracks, trackCount = tracks.size)
}

fun cachedTrackIds(tracks: Iterable<Track>, streamUrl: (Track) -> String, fullyCached: (String) -> Boolean): Set<Long> =
    tracks.mapNotNull { track ->
        if (track.key <= 0 || !track.ready) return@mapNotNull null
        try {
            track.key.takeIf { fullyCached(streamUrl(track)) }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
    }.toSet()
