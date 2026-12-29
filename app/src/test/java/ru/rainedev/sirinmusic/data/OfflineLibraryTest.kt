package ru.rainedev.sirinmusic.data

import org.junit.Assert.*
import org.junit.Test

class OfflineLibraryTest {
    private val cached = Track(id = 1, artist = "A", title = "One", album = "LP")
    private val remote = Track(id = 2, artist = "B", title = "Two", album = "Other")

    @Test fun offlineLibraryKeepsOnlyTracksOnDevice() {
        val tracks = listOf(cached, remote)
        assertEquals(listOf(cached, remote), tracksOnDevice(tracks, setOf(1), offline = false))
        assertEquals(listOf(cached), tracksOnDevice(tracks, setOf(1), offline = true))
        assertEquals(listOf("A"), artistsOnDevice(listOf(cached)).map { it.artist })
        assertEquals(listOf("LP"), albumsOnDevice(listOf(cached)).map { it.album })
    }

    @Test fun offlinePlaylistDropsUncachedAndUnresolvedRows() {
        val playlist = Playlist(id = 9, name = "Road", trackCount = 3, tracks = listOf(
            PlaylistItem("a", 1, title = "One"),
            PlaylistItem("b", 2, title = "Two"),
            PlaylistItem("c", 0, unresolved = true, unresolvedTitle = "Missing"),
        ))
        val shown = playlistOnDevice(playlist, setOf(1), offline = true)
        assertEquals(listOf(1L), shown.tracks.map { it.trackId })
        assertEquals(1, shown.trackCount)
        assertEquals(playlist, playlistOnDevice(playlist, setOf(1), offline = false))
    }

    @Test fun cachedIdsFollowFullyCachedStreams() {
        val ids = cachedTrackIds(listOf(cached, remote), { "/api/stream/${it.key}" }) { it.endsWith("/1") }
        assertEquals(setOf(1L), ids)
    }

    @Test fun radioSnapshotKeepsCurrentAndQueueOnce() {
        val start = RadioStart(current = cached, queue = listOf(cached, remote), tracks = listOf(remote))
        assertEquals(listOf(1L, 2L), tracksFromRadio(start).map { it.key })
    }

    @Test fun fixedMixPreservesDuplicatesAndDisappearsWhenCacheIsCleared() {
        val tracks = listOf(cached, remote, cached)
        val start = RadioStart(current = remote, index = 1, queue = listOf(cached), tracks = tracks, fixed = true)
        assertEquals(tracks, tracksFromRadio(start))
        val collections = listOf(CachedCollection("mix", tracks = tracks))
        assertEquals(setOf("mix"), availableCollections(collections, setOf(1L)))
        assertTrue(availableCollections(collections, emptySet()).isEmpty())
    }
}
