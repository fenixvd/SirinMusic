package ru.rainedev.sirinmusic.playback

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import ru.rainedev.sirinmusic.data.PlaybackState

class PlaybackOutboxTest {
    @get:Rule val folder = TemporaryFolder()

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
