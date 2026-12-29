package ru.rainedev.sirinmusic.playback

import org.junit.Assert.*
import org.junit.Test
import ru.rainedev.sirinmusic.data.Track

class OfflineQueueEngineTest {
    @Test fun previousSkipsGapsAndWrapsOnlyWithRepeat() {
        val cached: (Track) -> Boolean = { it.key != 2L }
        assertEquals(0, OfflineQueueEngine.previousPlayableIndex(queue, 1, cached, false))
        val lastOnly: (Track) -> Boolean = { it.key == 3L }
        assertNull(OfflineQueueEngine.previousPlayableIndex(queue, 1, lastOnly, false))
        assertEquals(2, OfflineQueueEngine.previousPlayableIndex(queue, 1, lastOnly, true))
        assertNull(OfflineQueueEngine.previousPlayableIndex(queue, 1, { false }, true))
    }

    @Test fun selectionSurvivesCacheFilteringWithoutSubstitutingAnotherSong() {
        val items = listOf(queue[0], queue[1], queue[0])
        assertEquals(2, OfflineQueueEngine.selectedIndex(items, 2, 1L))
        assertEquals(1, OfflineQueueEngine.selectedIndex(items, 2, 2L))
        assertNull(OfflineQueueEngine.selectedIndex(items, 0, 3L))
        assertEquals(0, OfflineQueueEngine.nextIndex(items.take(1), items[0], true))
    }

    @Test fun radioStartsAtFirstUpcomingTrack() {
        assertEquals(0, OfflineQueueEngine.nextIndex(queue, Track(id = 42), false))
    }

    @Test fun duplicateTracksKeepTheirPositionEvenAfterRestore() {
        val items = listOf(1L, 2L, 1L, 3L).map { Track(id = it) }
        assertEquals(3, OfflineQueueEngine.nextIndex(items, items[2], false))
        assertEquals(3, OfflineQueueEngine.nextIndex(items, Track(id = 1), false, 2))
        assertEquals(1, OfflineQueueEngine.previousIndex(items, Track(id = 1), false, 2))
    }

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
