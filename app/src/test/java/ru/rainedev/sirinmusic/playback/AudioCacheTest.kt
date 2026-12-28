package ru.rainedev.sirinmusic.playback

import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.cache.CacheSpan
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Test

@androidx.annotation.OptIn(UnstableApi::class)
class AudioCacheTest {
    @Test fun trimDuringFirstWriteSkipsEmptyResourceAndKeepsProtectedTracks() {
        fun span(key: String, time: Long) = CacheSpan(key, 0, 100, time, File(key))
        val order = AudioCache.evictionOrder(
            linkedSetOf("playing", "new", "writing", "saved", "old"),
            keep = setOf("playing"),
            pinned = setOf("saved"),
        ) { key ->
            when (key) {
                "writing" -> emptyList()
                "old" -> listOf(span(key, 10))
                "new" -> listOf(span(key, 20))
                else -> listOf(span(key, 1))
            }
        }
        assertEquals(listOf("old", "new"), order)
    }
}
