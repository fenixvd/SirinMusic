package ru.rainedev.sirinmusic.playback

import org.junit.Assert.*
import org.junit.Test
import ru.rainedev.sirinmusic.data.Track

class OfflineQueueEngineTest {
    private val queue = listOf(Track(id = 1), Track(id = 2), Track(id = 3))

    @Test fun skipMovesForwardAndStopsAtEndWithoutRepeat() {
        assertEquals(1, OfflineQueueEngine.nextIndex(queue, queue[0], repeatAll = false))
        assertNull(OfflineQueueEngine.nextIndex(queue, queue[2], repeatAll = false))
        assertEquals(0, OfflineQueueEngine.nextIndex(queue, queue[2], repeatAll = true))
    }

    @Test fun previousWrapsOnlyWhenRepeatAll() {
        assertEquals(0, OfflineQueueEngine.previousIndex(queue, queue[0], repeatAll = false))
        assertEquals(2, OfflineQueueEngine.previousIndex(queue, queue[0], repeatAll = true))
    }

    @Test fun nextPlayableSkipsUncachedTracks() {
        val next = OfflineQueueEngine.nextPlayable(queue, 0, playable = { it.key == 3L })
        assertEquals(3L, next!!.key)
        assertTrue(canStartTrack(online = false, fullyCached = true, cacheEnabled = true))
        assertFalse(canStartTrack(online = false, fullyCached = false, cacheEnabled = true))
        assertTrue(canStartTrack(online = true, fullyCached = false, cacheEnabled = false))
    }
}
