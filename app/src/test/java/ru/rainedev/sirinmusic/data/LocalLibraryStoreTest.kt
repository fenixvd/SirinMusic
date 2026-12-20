package ru.rainedev.sirinmusic.data

import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class LocalLibraryStoreTest {
    @get:Rule val folder = TemporaryFolder()

    @Test fun catalogAndPlaybackRoundTripForBoundConnection() = runBlocking {
        val store = LocalLibraryStore(folder.newFolder("library"))
        store.bind(LocalLibraryStore.connectionKey("http://one", "token"))
        store.saveCatalog(CatalogRecord(tracks = listOf(Track(id = 7, title = "Song")), serverTracks = 1))
        store.saveLastPlayback(LastPlaybackRecord(sessionId = "s", current = Track(id = 7), queue = listOf(Track(id = 7)), fixed = true))
        assertEquals(7L, store.catalog()!!.tracks.single().key)
        assertEquals("s", store.lastPlayback()!!.sessionId)
        store.bind(LocalLibraryStore.connectionKey("http://two", "token"))
        assertNull(store.catalog())
        store.bind(LocalLibraryStore.connectionKey("http://one", "token"))
        assertEquals("Song", store.catalog()!!.tracks.single().title)
    }

    @Test fun playlistDetailUpdatesListSummary() = runBlocking {
        val store = LocalLibraryStore(folder.newFolder("library"))
        store.bind("conn")
        store.savePlaylist(Playlist(id = 3, name = "Road", trackCount = 1, tracks = listOf(PlaylistItem("a", 9))))
        assertEquals("Road", store.playlists()!!.single().name)
        assertEquals(9L, store.playlist(3)!!.tracks.single().trackId)
        assertTrue(File(folder.root, "library").exists())
    }

    @Test fun collectionSnapshotRoundTrip() = runBlocking {
        val store = LocalLibraryStore(folder.newFolder("library"))
        store.bind("conn")
        store.saveCollection(CachedCollection("mix:daily", "Daily", listOf(Track(id = 4, title = "Mix"))))
        store.saveCollection(CachedCollection("radio", "Radio", listOf(Track(id = 8, title = "Wave"))))
        assertEquals(4L, store.collection("mix:daily")!!.tracks.single().key)
        assertEquals(setOf("mix:daily", "radio"), store.savedCollections().map { it.key }.toSet())
    }
}
