package ru.rainedev.sirinmusic.playback

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import ru.rainedev.sirinmusic.data.PlaybackState
import ru.rainedev.sirinmusic.data.ApiException
import ru.rainedev.sirinmusic.data.Track

class PlaybackOutboxTest {
    @get:Rule val folder = TemporaryFolder()

    @Test fun lostCloseResponseKeepsTheOriginalEventAcrossRestart() = runBlocking {
        val file = folder.root.resolve("retry.json")
        val pending = PendingPlaybackClose()
        val track = Track(id = 7, impressionId = "i")
        val event = pending.event("track_end", "s", track, 120.0, 120.0, 114.0, "completed")
        val retry = pending.event("skip", "s", track, 0.0, 120.0, 0.0, "skipped")
        val queue = PlaybackOutbox(file)
        queue.enqueue(event.toRecord())
        queue.enqueue(retry.toRecord())
        val replay = PlaybackOutbox(file).snapshot().events.single()
        assertEquals(PlaybackEventRecord("track_end", 7, "s", "i", 120.0, 120.0, 114.0, event.id, "completed"), replay)
    }

    @Test fun expiredSessionDoesNotBlockLaterTracksButServerFailurePreservesOrder() = runBlocking {
        val queue = PlaybackOutbox(folder.root.resolve("sessions.json"))
        for (id in 1L..4L) queue.enqueue(PlaybackEventRecord("skip", id, "s$id", eventId = "e$id"))
        val attempted = mutableListOf<Long>()
        queue.flushEvents {
            attempted += it.trackId
            if (it.trackId == 1L) throw ApiException(404, "expired", "session_not_found")
            if (it.trackId == 3L) throw ApiException(503, "retry later")
        }
        assertEquals(listOf(1L, 2L, 3L), attempted)
        assertEquals(listOf(3L, 4L), queue.snapshot().events.map { it.trackId })
        queue.flushEvents { throw ApiException(404, "proxy route missing") }
        assertEquals(listOf(3L, 4L), queue.snapshot().events.map { it.trackId })
    }

    @Test fun freshHeartbeatSupersedesSavedPositionButKeepsHistory() = runBlocking {
        val queue = PlaybackOutbox(folder.root.resolve("position.json"))
        queue.saveState(PlaybackState("s", 7, 3.0, 1.0, false, "client"))
        queue.enqueue(PlaybackEventRecord("track_start", 7, "s", eventId = "e1"))
        queue.discardSavedState()
        val state = queue.snapshot()
        assertNull(state.playback)
        assertEquals("e1", state.events.single().eventId)
    }

    @Test fun lateAcknowledgmentPreservesNewEventsAndState() = runBlocking {
        val outbox = PlaybackOutbox(folder.root.resolve("pending.json"))
        val state = PlaybackState("session", 7, 3.0, 1.0, false, "client")
        outbox.saveState(state)
        outbox.enqueue(PlaybackEventRecord("skip", 7, eventId = "one"))
        val pending = outbox.snapshot()
        outbox.saveState(state.copy(positionSec = 10.0))
        outbox.enqueue(PlaybackEventRecord("skip", 8, eventId = "two"))
        outbox.acknowledge(setOf("one"), pending.revision)
        assertEquals(10.0, outbox.snapshot().playback!!.positionSec, 0.0)
        assertEquals("two", outbox.snapshot().events.single().eventId)
        outbox.acknowledge(setOf("two"), null)
        assertNotNull(outbox.snapshot().playback)
    }

    @Test fun eventsAndStateSurviveUntilAcknowledged() = runBlocking {
        val outbox = PlaybackOutbox(folder.newFile("outbox.json").also { it.delete() })
        outbox.enqueue(PlaybackEventRecord("skip", 7, "session", eventId = "e1"))
        outbox.saveState(PlaybackState("session", 7, 3.0, 1.0, false, "client"))
        val snapshot = outbox.snapshot()
        assertEquals("e1", snapshot.events.single().eventId)
        assertEquals(7L, snapshot.playback!!.trackId)
        outbox.acknowledge(setOf("e1"), snapshot.revision)
        assertTrue(outbox.snapshot().events.isEmpty())
        assertNull(outbox.snapshot().playback)
    }
}
