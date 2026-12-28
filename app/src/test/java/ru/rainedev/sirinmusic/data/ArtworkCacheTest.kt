package ru.rainedev.sirinmusic.data

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ArtworkCacheTest {
    @Test fun sameArtworkPathOnTwoServersIsIsolated() {
        var profile = "A"
        val cache = ArtworkCache(folder.newFolder("scoped")) { profile }
        cache.store("/api/artwork/7", 96, byteArrayOf(1))
        profile = "B"
        assertNull(cache.localFile("/api/artwork/7", 96))
        cache.store("/api/artwork/7", 96, byteArrayOf(2))
        profile = "A"
        assertArrayEquals(byteArrayOf(1), cache.localFile("/api/artwork/7", 96)!!.readBytes())
    }
    @get:Rule val folder = TemporaryFolder()

    @Test fun fileNameSnapsWidthAndIgnoresQuery() {
        assertEquals("api_artwork_12_96.img", artworkCacheFileName("/api/artwork/12?w=80", 80))
        assertEquals("api_artwork_12_256.img", artworkCacheFileName("/api/artwork/12", 200))
        assertEquals("api_artwork_12_640.img", artworkCacheFileName("/api/artwork/12", 1024))
        assertEquals("api_artist-photos_5_96.img", artworkCacheFileName("/api/artist-photos/5", 96))
    }

    @Test fun offlineLookupFallsBackToAnySavedWidth() {
        val cache = ArtworkCache(folder.newFolder("artwork"))
        cache.store("/api/artwork/7", 96, byteArrayOf(1, 2, 3))
        assertTrue(cache.has("/api/artwork/7", 96))
        assertFalse(cache.has("/api/artwork/7", 640))
        assertNotNull(cache.localUrl("/api/artwork/7", 640, allowFallback = true))
        assertNull(cache.localUrl("/api/artwork/7", 640, allowFallback = false))
        assertTrue(cache.localFile("/api/artwork/7", 96)!!.name.endsWith("_96.img"))
    }

    @Test fun ignoresNonArtworkPaths() {
        val cache = ArtworkCache(folder.newFolder("artwork"))
        cache.store("/api/stream/7", 96, byteArrayOf(1, 2, 3))
        assertNull(cache.localUrl("/api/stream/7", 96))
        assertEquals(0, folder.root.walkTopDown().count { it.isFile && it.extension == "img" })
    }
}
